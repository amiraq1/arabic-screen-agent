package com.aledari.arabicscreenagent.storage

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionConsentStoreTest {

    @Test
    fun `session consent starts disabled and can be granted and immediately revoked in memory`() {
        SessionConsentStore.resetForProcessStart()
        assertFalse(SessionConsentStore.isApproved())

        SessionConsentStore.setApproved(true)
        assertTrue(SessionConsentStore.isApproved())

        SessionConsentStore.revoke()
        assertFalse(SessionConsentStore.isApproved())
    }

    @Test
    fun `legacy persisted approval is discarded and not restored after process restart`() {
        val preferences = InMemoryPreferences(
            mapOf(
                "provider_kind" to ProviderKind.OPENROUTER.name,
                LEGACY_CONSENT_KEY to true
            )
        )
        SessionConsentStore.setApproved(true)
        SessionConsentStore.resetForProcessStart()

        val loaded = SecureProviderStore(TestContext(preferences)).load()

        assertFalse(loaded.externalScreenSharingApproved)
        assertFalse(preferences.contains(LEGACY_CONSENT_KEY))
    }

    @Test
    fun `new approval is kept for this process but not written for restoration`() {
        SessionConsentStore.resetForProcessStart()
        val preferences = InMemoryPreferences()
        val store = SecureProviderStore(TestContext(preferences))

        store.save(
            ProviderConfig(
                kind = ProviderKind.OPENROUTER,
                baseUrl = "https://openrouter.ai/api/v1",
                modelId = "test-model",
                externalScreenSharingApproved = true
            )
        )

        assertTrue(SessionConsentStore.isApproved())
        assertFalse(preferences.contains(LEGACY_CONSENT_KEY))

        SessionConsentStore.resetForProcessStart()
        assertFalse(store.load().externalScreenSharingApproved)
    }

    private class TestContext(private val preferences: SharedPreferences) : ContextWrapper(null) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
    }

    private class InMemoryPreferences(initialValues: Map<String, Any> = emptyMap()) : SharedPreferences {
        private val values = initialValues.toMutableMap()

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
            private var clearFirst = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = put(key, values?.toSet())
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = put(key, value)
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = put(key, value)
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = put(key, value)
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = put(key, value)
            override fun remove(key: String): SharedPreferences.Editor = put(key, REMOVED)
            override fun clear(): SharedPreferences.Editor = apply { clearFirst = true }

            override fun commit(): Boolean {
                applyChanges()
                return true
            }

            override fun apply() = applyChanges()

            private fun put(key: String, value: Any?): SharedPreferences.Editor = apply { updates[key] = value }

            private fun applyChanges() {
                if (clearFirst) values.clear()
                updates.forEach { (key, value) ->
                    if (value === REMOVED || value == null) values.remove(key) else values[key] = value
                }
            }
        }
    }

    private companion object {
        const val LEGACY_CONSENT_KEY = "external_consent"
        val REMOVED = Any()
    }
}
