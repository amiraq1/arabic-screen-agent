package com.aledari.arabicscreenagent.storage

import android.content.ContextWrapper
import android.content.SharedPreferences
import java.util.Base64
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedActionAuditLogTest {

    @Test
    fun `persisted record is encrypted and contains only fixed action metadata`() {
        val preferences = InMemoryPreferences()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val auditLog = EncryptedActionAuditLog(TestContext(preferences)) { key }

        assertTrue(auditLog.record(AuditActionType.TYPE_TEXT, AuditOutcome.SUCCESS, 1_700_000_000_123L))

        val stored = preferences.getString("encrypted_records", "").orEmpty()
        assertTrue(stored.isNotBlank())
        listOf(
            "مهمة المستخدم السرية",
            "نص الشاشة الحساس",
            "نص الكتابة السري",
            "موجّه النموذج",
            "رد النموذج",
            "api-secret-value",
            "1700000000123",
            "TYPE_TEXT",
            "SUCCESS"
        ).forEach { marker -> assertFalse("Stored audit data leaked '$marker'", stored.contains(marker)) }

        val encryptedBytes = Base64.getDecoder().decode(stored)
        assertEquals(
            ActionAuditRecord(1_700_000_000_123L, AuditActionType.TYPE_TEXT, AuditOutcome.SUCCESS),
            ActionAuditRecordCipher.decrypt(encryptedBytes, key)
        )
        assertEquals(
            listOf(ActionAuditRecord(1_700_000_000_123L, AuditActionType.TYPE_TEXT, AuditOutcome.SUCCESS)),
            auditLog.readRecords()
        )
    }

    @Test
    fun `reading skips malformed and unauthenticated records without exposing their contents`() {
        val preferences = InMemoryPreferences()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val auditLog = EncryptedActionAuditLog(TestContext(preferences)) { key }
        val expected = ActionAuditRecord(123L, AuditActionType.TAP, AuditOutcome.NEEDS_USER)
        val valid = ActionAuditRecordCipher.encrypt(expected, key)
        val modified = ActionAuditRecordCipher.encrypt(
            ActionAuditRecord(456L, AuditActionType.TYPE_TEXT, AuditOutcome.SUCCESS),
            key
        ).also { bytes -> bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte() }
        preferences.edit().putString(
            "encrypted_records",
            listOf(
                Base64.getEncoder().withoutPadding().encodeToString(valid),
                Base64.getEncoder().withoutPadding().encodeToString(modified),
                "not-valid-base64"
            ).joinToString("\n")
        ).commit()

        assertEquals(listOf(expected), auditLog.readRecords())
    }

    @Test
    fun `clear removes stored records and subsequent reads return no entries`() {
        val preferences = InMemoryPreferences()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val auditLog = EncryptedActionAuditLog(TestContext(preferences)) { key }
        auditLog.record(AuditActionType.TAP, AuditOutcome.SUCCESS, 100L)
        auditLog.record(AuditActionType.TYPE_TEXT, AuditOutcome.FAILURE, 200L)
        assertEquals(2, auditLog.readRecords().size)

        assertTrue(auditLog.clear())

        assertFalse(preferences.contains("encrypted_records"))
        assertTrue(auditLog.readRecords().isEmpty())
    }

    @Test
    fun `AES GCM rejects a modified audit record`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encrypted = ActionAuditRecordCipher.encrypt(
            ActionAuditRecord(123L, AuditActionType.TAP, AuditOutcome.NEEDS_USER),
            key
        )
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()

        assertTrue(runCatching { ActionAuditRecordCipher.decrypt(encrypted, key) }.isFailure)
    }

    private class TestContext(private val preferences: SharedPreferences) : ContextWrapper(null) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
    }

    private class InMemoryPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any>()

        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<*>)?.filterIsInstance<String>()?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = MemoryEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

        private inner class MemoryEditor : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()

            override fun putString(key: String, value: String?): SharedPreferences.Editor = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = put(key, values?.toSet())
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = put(key, value)
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = put(key, value)
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = put(key, value)
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = put(key, value)
            override fun remove(key: String): SharedPreferences.Editor = put(key, null)
            override fun clear(): SharedPreferences.Editor = apply { values.clear() }

            override fun commit(): Boolean {
                applyChanges()
                return true
            }

            override fun apply() = applyChanges()

            private fun put(key: String, value: Any?): SharedPreferences.Editor = apply { updates[key] = value }

            private fun applyChanges() {
                updates.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
        }
    }
}
