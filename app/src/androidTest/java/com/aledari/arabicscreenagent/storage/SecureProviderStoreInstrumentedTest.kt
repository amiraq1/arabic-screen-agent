package com.aledari.arabicscreenagent.storage

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SecureProviderStoreInstrumentedTest {

    @Test
    fun apiKeyRoundTripsThroughAndroidKeyStoreWithoutPlaintextOrConsentGrant() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedPrefsPrefix = "instrumented_${UUID.randomUUID()}"
        val isolatedContext = object : ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                targetContext.getSharedPreferences("${isolatedPrefsPrefix}_$name", mode)
        }
        val previousSessionConsent = SessionConsentStore.isApproved()
        val store = SecureProviderStore(isolatedContext)
        val apiKey = "instrumented-test-key-not-for-network"
        val baseUrl = "https://provider.invalid/v1"

        try {
            SessionConsentStore.setApproved(false)
            store.save(
                ProviderConfig(
                    kind = ProviderKind.OPENAI_COMPATIBLE,
                    baseUrl = baseUrl,
                    modelId = "instrumented-model",
                    apiKey = apiKey,
                    externalScreenSharingApproved = false,
                    authorizedBaseUrlForKey = baseUrl
                )
            )

            val loaded = SecureProviderStore(isolatedContext).load()
            assertEquals(apiKey, loaded.apiKey)
            assertEquals(ProviderKind.OPENAI_COMPATIBLE, loaded.kind)
            assertEquals("https://provider.invalid/v1", loaded.baseUrl)
            assertEquals("instrumented-model", loaded.modelId)
            assertFalse("External screen-sharing consent must remain disabled", loaded.externalScreenSharingApproved)

            val prefs = isolatedContext.getSharedPreferences("provider_secure_prefs", Context.MODE_PRIVATE)
            val storedCiphertext = prefs.getString("api_key_enc", null)
            assertTrue("Encrypted API key should be persisted", !storedCiphertext.isNullOrBlank())
            assertNotEquals("API key must not be stored as plaintext", apiKey, storedCiphertext)
            assertFalse(
                "No preference value may contain the API key in plaintext",
                prefs.all.values.toString().contains(apiKey)
            )

            val androidKeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertTrue(
                "SecureProviderStore should create/use its AndroidKeyStore AES key",
                androidKeyStore.containsAlias("arabic_screen_agent_api_key_v1")
            )
        } finally {
            isolatedContext.getSharedPreferences("provider_secure_prefs", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            SessionConsentStore.setApproved(previousSessionConsent)
        }
    }
}
