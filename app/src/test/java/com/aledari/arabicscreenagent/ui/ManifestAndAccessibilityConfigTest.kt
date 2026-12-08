package com.aledari.arabicscreenagent.ui

import com.aledari.arabicscreenagent.overlay.AgentOverlayController
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ManifestAndAccessibilityConfigTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromRoot = File("app/$relativePath")
        require(fromRoot.exists()) { "Could not locate app file: $relativePath (cwd=${File(".").absolutePath})" }
        return fromRoot
    }

    private fun resolveProjectRoot(): File {
        val directApp = File("src/main")
        return if (directApp.exists()) File("..").canonicalFile else File(".").canonicalFile
    }

    @Test
    fun `accessibility config limits packages to own app and Maps, keeps screenshots disabled, and manifest declares minimal permissions`() {
        val accessibilityXml = resolveAppFile("src/main/res/xml/agent_accessibility_config.xml").readText()
        assertTrue(accessibilityXml.contains("""android:canTakeScreenshot="false""""))
        assertFalse(accessibilityXml.contains("""android:canTakeScreenshot="true""""))
        assertTrue(accessibilityXml.contains("""android:canPerformGestures="true""""))
        assertTrue(
            accessibilityXml.contains(
                """android:packageNames="com.aledari.arabicscreenagent,com.google.android.apps.maps"""
            )
        )
        assertFalse(accessibilityXml.contains("com.whatsapp"))
        assertFalse(accessibilityXml.contains("com.google.android.packageinstaller"))
        assertFalse(accessibilityXml.contains("flagIncludeNotImportantViews"))

        val manifestXml = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifestXml.contains("""android:allowBackup="false""""))
        assertTrue(manifestXml.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertTrue(manifestXml.contains("""android:name=".ui.PermissionsActivity""""))
        assertTrue(
            Regex("""<activity[^>]*android:name="\.ui\.SettingsActivity"[^>]*android:exported="false"""")
                .containsMatchIn(manifestXml)
        )
        assertTrue(manifestXml.contains("""com.google.android.apps.maps"""))
        assertTrue(manifestXml.contains("""android.speech.RecognitionService"""))
        assertFalse(manifestXml.contains("com.android.settings"))
        assertFalse(manifestXml.contains("com.android.deskclock"))
        assertFalse(manifestXml.contains("com.miui.calculator"))

        val approvedOptional = listOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
        )
        approvedOptional.forEach { perm ->
            assertTrue("Expected optional manifest permission $perm", manifestXml.contains(perm))
        }

        val forbiddenPermissions = listOf(
            "ACCESS_COARSE_LOCATION",
            "ACCESS_FINE_LOCATION",
            "CAMERA",
            "SYSTEM_ALERT_WINDOW",
            "QUERY_ALL_PACKAGES",
            "WRITE_SETTINGS",
            "SEND_SMS",
            "CALL_PHONE",
            "READ_CONTACTS",
            "ACCESS_BACKGROUND_LOCATION",
            "MANAGE_EXTERNAL_STORAGE",
            "WRITE_SECURE_SETTINGS",
            "INJECT_EVENTS",
            "CAPTURE_VIDEO_OUTPUT",
            "FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "FOREGROUND_SERVICE_CAMERA",
            "FOREGROUND_SERVICE_MICROPHONE",
            "FOREGROUND_SERVICE_LOCATION"
        )
        forbiddenPermissions.forEach { forbidden ->
            assertFalse("Manifest must not declare $forbidden", manifestXml.contains(forbidden))
        }
    }

    @Test
    fun `no production code records raw audio saves voice files or activates camera location or screenshot APIs`() {
        val root = resolveProjectRoot()
        val mainSourceRoots = listOf(
            File(root, "app/src/main/java"),
            File(root, "core/src/main/kotlin")
        )
        val forbiddenApiPatterns = listOf(
            "MediaRecorder",
            "AudioRecord",
            "CameraManager",
            "CameraDevice",
            "LocationManager",
            "FusedLocationProviderClient",
            "MediaProjectionManager",
            "takeScreenshot("
        )

        mainSourceRoots.forEach { dir ->
            assertTrue("Expected source dir: ${dir.path}", dir.exists())
            dir.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .forEach { src ->
                    val content = src.readText()
                    forbiddenApiPatterns.forEach { api ->
                        assertFalse(
                            "Forbidden API '$api' found in ${src.name}",
                            content.contains(api)
                        )
                    }
                }
        }
    }

    @Test
    fun `main activity requests mic only from explicit button tap and never auto executes extra_task`() {
        val mainActivity = resolveAppFile("src/main/java/com/aledari/arabicscreenagent/ui/MainActivity.kt").readText()
        assertFalse(mainActivity.contains("requestNotificationPermissionIfNeeded"))
        assertTrue(mainActivity.contains("PermissionsActivity"))
        assertTrue(mainActivity.contains("btnVoiceCommand"))
        val incomingHandler = mainActivity.substringAfter("handleIncomingTaskIntent(").substringBefore("\n    }")
        assertFalse("handleIncomingTaskIntent must never auto-execute tasks", incomingHandler.contains("submitTaskText"))

        val settingsActivity = resolveAppFile("src/main/java/com/aledari/arabicscreenagent/ui/SettingsActivity.kt").readText()
        assertTrue(settingsActivity.contains("FLAG_SECURE"))

        val settingsLayout = resolveAppFile("src/main/res/layout/activity_settings.xml").readText()
        val apiKeyBlock = settingsLayout.substringAfter("""android:id="@+id/etApiKey"""").substringBefore("/>")
        assertTrue(apiKeyBlock.contains("""android:importantForAutofill="no""""))
    }

    @Test
    fun `overlay window title marker is explicit for self-window identification`() {
        assertTrue(AgentOverlayController.OVERLAY_WINDOW_TITLE.isNotBlank())
    }

    @Test
    fun `redesign uses XML views and exact dark and light palette tokens without Compose`() {
        val gradle = resolveAppFile("build.gradle.kts").readText()
        assertFalse(gradle.contains("compose"))

        val lightColors = resolveAppFile("src/main/res/values/colors.xml").readText()
        assertTrue(lightColors.contains("#F8FAFC"))
        assertTrue(lightColors.contains("#FFFFFF"))
        assertTrue(lightColors.contains("#E2E8F0"))
        assertTrue(lightColors.contains("#4F46E5"))

        val darkColors = resolveAppFile("src/main/res/values-night/colors.xml").readText()
        assertTrue(darkColors.contains("#09090B"))
        assertTrue(darkColors.contains("#141418"))
        assertTrue(darkColors.contains("#27272F"))
        assertTrue(darkColors.contains("#1A1A20"))
        assertTrue(darkColors.contains("#818CF8"))

        val themesXml = resolveAppFile("src/main/res/values/themes.xml").readText()
        assertTrue(themesXml.contains("20dp"))
        assertTrue(themesXml.contains("28dp"))
    }

    @Test
    fun `settings visual polish uses topbar background token, RTL card alignment, bidi isolates, and helper-only examples`() {
        val lightColors = resolveAppFile("src/main/res/values/colors.xml").readText()
        assertTrue(lightColors.contains("""<color name="settings_topbar_bg">#F8FAFC</color>"""))

        val darkColors = resolveAppFile("src/main/res/values-night/colors.xml").readText()
        assertTrue(darkColors.contains("""<color name="settings_topbar_bg">#09090B</color>"""))

        val stringsXml = resolveAppFile("src/main/res/values/strings.xml").readText()
        assertTrue(stringsXml.contains("""<string name="settings_provider_openrouter_desc">بوابة &#x2066;HTTPS&#x2069; متوافقة مع &#x2066;OpenAI&#x2069;</string>"""))
        assertTrue(stringsXml.contains("""<string name="settings_provider_gemini_desc">اتصال مباشر عبر واجهة &#x2066;Gemini&#x2069;</string>"""))
        assertTrue(stringsXml.contains("""<string name="settings_model_id_helper">أدخل معرّف النموذج، مثل: &#x2066;openai/gpt-6-luna&#x2069;</string>"""))
        assertTrue(stringsXml.contains("""<string name="settings_base_url_hint">عنوان الخادم (&#x2066;Base URL&#x2069;)</string>"""))
        assertTrue(stringsXml.contains("""<string name="settings_base_url_helper_openai">مثال: &#x2066;https://api.openai.com/v1&#x2069;</string>"""))

        val settingsLayout = resolveAppFile("src/main/res/layout/activity_settings.xml").readText()
        assertTrue(settingsLayout.contains("""@color/settings_topbar_bg"""))
        assertTrue(settingsLayout.contains("""app:liftOnScroll="false""""))

        // All four provider cards keep explicit RTL container/text direction and start alignment
        val expectedCards = listOf(
            "cardProviderLocal" to listOf("@string/settings_provider_local_title", "@string/settings_provider_local_desc"),
            "cardProviderOpenRouter" to listOf("@string/settings_provider_openrouter_title", "@string/settings_provider_openrouter_desc"),
            "cardProviderOpenAi" to listOf("@string/settings_provider_openai_title", "@string/settings_provider_openai_desc"),
            "cardProviderGemini" to listOf("@string/settings_provider_gemini_title", "@string/settings_provider_gemini_desc")
        )
        expectedCards.forEach { (cardId, refs) ->
            val marker = """android:id="@+id/$cardId""""
            assertTrue("Expected card $cardId", settingsLayout.contains(marker))
            val cardBlock = settingsLayout
                .substringAfter(marker)
                .substringBefore("</com.google.android.material.card.MaterialCardView>")
            assertTrue("$cardId must keep layoutDirection=rtl", cardBlock.contains("""android:layoutDirection="rtl""""))
            assertTrue("$cardId must keep gravity=start", cardBlock.contains("""android:gravity="start""""))
            assertTrue("$cardId must keep textDirection=rtl", cardBlock.contains("""android:textDirection="rtl""""))
            assertTrue("$cardId must keep textAlignment=viewStart", cardBlock.contains("""android:textAlignment="viewStart""""))
            refs.forEach { ref ->
                assertTrue("$cardId must bind $ref", cardBlock.contains(ref))
            }
        }

        // Illustrative examples must stay helper-only, never prefilled text
        assertTrue(settingsLayout.contains("""app:helperText="@string/settings_model_id_helper""""))
        assertTrue(settingsLayout.contains("""app:helperText="@string/settings_base_url_helper_openai""""))
        assertFalse(settingsLayout.contains("openai/gpt-6-luna"))
        assertFalse(settingsLayout.contains("https://api.openai.com/v1"))
        assertFalse(settingsLayout.contains("""android:text="@string/settings_model_id_helper""""))
        assertFalse(settingsLayout.contains("""android:text="@string/settings_base_url_helper_openai""""))

        // Input EditTexts preserve LTR direction and viewStart alignment
        listOf("etModelId", "etBaseUrl", "etApiKey").forEach { editId ->
            val marker = """android:id="@+id/$editId""""
            assertTrue("Expected $editId block", settingsLayout.contains(marker))
            val editBlock = settingsLayout.substringAfter(marker).substringBefore("/>")
            assertTrue("$editId must keep layoutDirection=ltr", editBlock.contains("""android:layoutDirection="ltr""""))
            assertTrue("$editId must keep textDirection=ltr", editBlock.contains("""android:textDirection="ltr""""))
            assertTrue("$editId must keep textAlignment=viewStart", editBlock.contains("""android:textAlignment="viewStart""""))
        }

        val settingsActivity = resolveAppFile("src/main/java/com/aledari/arabicscreenagent/ui/SettingsActivity.kt").readText()
        assertFalse(settingsActivity.contains("gpt-6-luna"))
        assertFalse(settingsActivity.contains("https://api.openai.com/v1"))

        // Test Connection UI & explicit-tap-only wiring
        assertTrue(settingsLayout.contains("""android:id="@+id/btnTestConnection""""))
        assertTrue(settingsLayout.contains("""@string/settings_test_connection_button"""))
        assertTrue(settingsLayout.contains("""@string/settings_test_connection_disclosure"""))
        assertTrue(settingsLayout.contains("""android:id="@+id/cardTestConnectionResult""""))
        assertTrue(settingsActivity.contains("btnTestConnection.setOnClickListener"))
        // Should only launch connection tests from explicit button click flow
        val launchOccurrences = Regex("""launchConnectionTest\(""").findAll(settingsActivity).count()
        assertTrue(launchOccurrences == 3) // declaration + NeedsUrlConfirmation + Ready inside handleTestConnectionClick
    }

    @Test
    fun `audit settings show only timestamp action and outcome with confirmed clearing and no export`() {
        val settingsLayout = resolveAppFile("src/main/res/layout/activity_settings.xml").readText()
        val settingsActivity = resolveAppFile("src/main/java/com/aledari/arabicscreenagent/ui/SettingsActivity.kt").readText()
        val stringsXml = resolveAppFile("src/main/res/values/strings.xml").readText()

        assertTrue(settingsLayout.contains("""android:id="@+id/cardActionAudit""""))
        assertTrue(settingsLayout.contains("""android:id="@+id/tvActionAuditRecords""""))
        assertTrue(settingsLayout.contains("""android:id="@+id/btnClearActionAudit""""))
        assertTrue(settingsActivity.contains("actionAuditLog.readRecords()"))
        assertTrue(settingsActivity.contains("record.timestampEpochMs"))
        assertTrue(settingsActivity.contains("actionLabelResource(record.actionType)"))
        assertTrue(settingsActivity.contains("outcomeLabelResource(record.outcome)"))
        assertTrue(settingsActivity.contains("actionAuditLog.clear()"))
        assertTrue(settingsActivity.contains("setPositiveButton(R.string.action_audit_confirm_clear)"))
        assertFalse(settingsActivity.contains("Intent.ACTION_SEND"))
        assertFalse(settingsActivity.contains("Intent.ACTION_CREATE_DOCUMENT"))
        assertTrue(stringsXml.contains("لا يتضمن نص المهمة أو الشاشة أو محتوى الإدخال"))
    }
}
