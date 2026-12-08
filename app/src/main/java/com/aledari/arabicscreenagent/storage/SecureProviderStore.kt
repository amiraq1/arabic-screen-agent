package com.aledari.arabicscreenagent.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores provider settings locally and encrypts API keys via Android Keystore (AES-256-GCM).
 * No API key is ever written in plaintext to disk or placed in source code.
 */
class SecureProviderStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ProviderConfig {
        val kindName = prefs.getString(KEY_KIND, ProviderKind.LOCAL_DRY_RUN.name)
        val kind = runCatching { ProviderKind.valueOf(kindName ?: "") }
            .getOrDefault(ProviderKind.LOCAL_DRY_RUN)
        val baseUrl = ProviderDefaults.trimEdges(prefs.getString(KEY_BASE_URL, "").orEmpty())
        val modelId = ProviderDefaults.trimEdges(prefs.getString(KEY_MODEL_ID, "").orEmpty())
        // Remove legacy persisted grants; external sharing approval is session-only.
        prefs.edit().remove(KEY_CONSENT).apply()
        val consent = kind != ProviderKind.LOCAL_DRY_RUN && SessionConsentStore.isApproved()
        val encryptedKey = prefs.getString(KEY_API_KEY_ENC, "").orEmpty()
        val apiKey = if (encryptedKey.isNotBlank()) ProviderDefaults.trimEdges(decrypt(encryptedKey)) else ""
        val authorizedUrl = if (apiKey.isNotBlank()) {
            ProviderDefaults.trimEdges(prefs.getString(KEY_AUTHORIZED_BASE_URL, "").orEmpty())
        } else {
            ""
        }

        return ProviderConfig(
            kind = kind,
            baseUrl = baseUrl,
            modelId = modelId,
            apiKey = apiKey,
            externalScreenSharingApproved = consent,
            authorizedBaseUrlForKey = authorizedUrl
        )
    }

    fun save(config: ProviderConfig) {
        val trimmedKey = ProviderDefaults.trimEdges(config.apiKey)
        val trimmedBaseUrl = ProviderDefaults.normalizeBaseUrl(config.baseUrl)
        val trimmedModelId = ProviderDefaults.trimEdges(config.modelId)
        val encryptedKey = if (trimmedKey.isNotBlank()) encrypt(trimmedKey) else ""
        val boundUrl = if (trimmedKey.isNotBlank()) {
            ProviderDefaults.normalizeBaseUrl(config.authorizedBaseUrlForKey.ifBlank { trimmedBaseUrl })
        } else {
            ""
        }
        val approvedForSession = config.kind != ProviderKind.LOCAL_DRY_RUN && config.externalScreenSharingApproved
        SessionConsentStore.setApproved(approvedForSession)
        val editor = prefs.edit()
            .putString(KEY_KIND, config.kind.name)
            .putString(KEY_BASE_URL, trimmedBaseUrl)
            .putString(KEY_MODEL_ID, trimmedModelId)
            .remove(KEY_CONSENT)
            .putString(KEY_API_KEY_ENC, encryptedKey)
            .putString(KEY_AUTHORIZED_BASE_URL, boundUrl)
        editor.commit()
    }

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

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
    }.getOrDefault("")

    companion object {
        private const val PREFS_NAME = "provider_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "arabic_screen_agent_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_KIND = "provider_kind"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL_ID = "model_id"
        private const val KEY_CONSENT = "external_consent"
        private const val KEY_API_KEY_ENC = "api_key_enc"
        private const val KEY_AUTHORIZED_BASE_URL = "api_key_bound_base_url"
    }
}
