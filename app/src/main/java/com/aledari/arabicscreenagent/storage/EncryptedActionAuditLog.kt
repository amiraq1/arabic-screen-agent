package com.aledari.arabicscreenagent.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class AuditActionType {
    OPEN_APP,
    TAP,
    TYPE_TEXT,
    SCROLL,
    NAVIGATE_BACK,
    ASK_USER,
    DONE,
    FAIL
}

internal enum class AuditOutcome {
    SUCCESS,
    FAILURE,
    NEEDS_USER,
    RETRYABLE_UI_CHANGE
}

internal data class ActionAuditRecord(
    val timestampEpochMs: Long,
    val actionType: AuditActionType,
    val outcome: AuditOutcome
)

/**
 * Stores only a timestamp, a fixed action category, and a fixed outcome category.
 * Each record is AES-GCM encrypted before it is written to private app preferences.
 */
internal class EncryptedActionAuditLog(
    context: Context,
    private val secretKeyProvider: (() -> SecretKey)? = null
) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun record(
        actionType: AuditActionType,
        outcome: AuditOutcome,
        timestampEpochMs: Long = System.currentTimeMillis()
    ): Boolean = runCatching {
        val encrypted = ActionAuditRecordCipher.encrypt(
            ActionAuditRecord(timestampEpochMs, actionType, outcome),
            secretKeyProvider?.invoke() ?: getOrCreateSecretKey()
        )
        val encoded = Base64.getEncoder().withoutPadding().encodeToString(encrypted)
        val previous = preferences.getString(KEY_RECORDS, "").orEmpty()
            .split('\n')
            .filter(String::isNotBlank)
        val boundedRecords = (previous + encoded).takeLast(MAX_RECORDS)
        preferences.edit().putString(KEY_RECORDS, boundedRecords.joinToString("\n")).commit()
    }.getOrDefault(false)

    @Synchronized
    fun readRecords(): List<ActionAuditRecord> = runCatching {
        val encodedRecords = preferences.getString(KEY_RECORDS, "").orEmpty()
            .split('\n')
            .filter(String::isNotBlank)
            .takeLast(MAX_RECORDS)
        if (encodedRecords.isEmpty()) {
            emptyList()
        } else {
            val key = secretKeyProvider?.invoke() ?: getOrCreateSecretKey()
            encodedRecords.mapNotNull { encoded ->
                runCatching {
                    val encrypted = Base64.getDecoder().decode(encoded)
                    ActionAuditRecordCipher.decrypt(encrypted, key)
                }.getOrNull()
            }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear(): Boolean = runCatching {
        preferences.edit().remove(KEY_RECORDS).commit()
    }.getOrDefault(false)

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val PREFERENCES_NAME = "encrypted_action_audit"
        const val KEY_RECORDS = "encrypted_records"
        const val MAX_RECORDS = 200
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "arabic_screen_agent_audit_v1"
    }
}

/** Pure-JCA codec so encryption and payload minimization can be tested on the JVM. */
internal object ActionAuditRecordCipher {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val FORMAT_VERSION = 1
    private const val IV_LENGTH_BYTES = 12
    private const val GCM_TAG_BITS = 128

    fun encrypt(record: ActionAuditRecord, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV_LENGTH_BYTES) { "Unexpected AES-GCM IV length" }
        val ciphertext = cipher.doFinal(serialize(record))
        return byteArrayOf(FORMAT_VERSION.toByte(), iv.size.toByte()) + iv + ciphertext
    }

    fun decrypt(encryptedRecord: ByteArray, key: SecretKey): ActionAuditRecord {
        require(encryptedRecord.size > 2) { "Encrypted audit record is truncated" }
        require(encryptedRecord[0].toInt() == FORMAT_VERSION) { "Unsupported audit record version" }
        val ivLength = encryptedRecord[1].toInt() and 0xFF
        require(ivLength == IV_LENGTH_BYTES && encryptedRecord.size > 2 + ivLength) {
            "Invalid audit record IV"
        }
        val iv = encryptedRecord.copyOfRange(2, 2 + ivLength)
        val ciphertext = encryptedRecord.copyOfRange(2 + ivLength, encryptedRecord.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return deserialize(cipher.doFinal(ciphertext))
    }

    private fun serialize(record: ActionAuditRecord): ByteArray =
        "v1|${record.timestampEpochMs}|${record.actionType.name}|${record.outcome.name}"
            .toByteArray(StandardCharsets.UTF_8)

    private fun deserialize(bytes: ByteArray): ActionAuditRecord {
        val fields = String(bytes, StandardCharsets.UTF_8).split('|')
        require(fields.size == 4 && fields[0] == "v1") { "Invalid audit record payload" }
        val timestamp = fields[1].toLong()
        require(timestamp >= 0L) { "Invalid audit timestamp" }
        return ActionAuditRecord(
            timestampEpochMs = timestamp,
            actionType = AuditActionType.valueOf(fields[2]),
            outcome = AuditOutcome.valueOf(fields[3])
        )
    }
}
