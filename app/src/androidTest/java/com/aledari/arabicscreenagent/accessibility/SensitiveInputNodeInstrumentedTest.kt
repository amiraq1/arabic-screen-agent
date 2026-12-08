package com.aledari.arabicscreenagent.accessibility

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aledari.arabicscreenagent.R
import com.aledari.arabicscreenagent.ui.SettingsActivity
import com.google.android.material.textfield.TextInputEditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensitiveInputNodeInstrumentedTest {

    @Test
    fun apiKeyFieldAccessibilityNodeIsMarkedSensitiveAndItsStringsAreRedacted() {
        val syntheticSecret = "synthetic-instrumented-secret-do-not-send"
        val scenario = ActivityScenario.launch(SettingsActivity::class.java)
        try {
            scenario.onActivity { activity ->
                // Reveal the existing provider form in the UI; no setting is saved and no request is sent.
                assertTrue(activity.findViewById<android.view.View>(R.id.cardProviderOpenAi).performClick())
                val keyField = activity.findViewById<TextInputEditText>(R.id.etApiKey)
                keyField.setText(syntheticSecret)

                val node: AccessibilityNodeInfo = keyField.createAccessibilityNodeInfo()
                val inputType = node.inputType.takeIf { it != 0 } ?: keyField.inputType
                val sensitiveFlag = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
                val isSensitive = AccessibilityFieldSafety.isSensitiveNode(
                    isPassword = node.isPassword,
                    isAccessibilityDataSensitive = sensitiveFlag,
                    inputType = inputType
                )
                assertTrue("The real Android accessibility node should expose a password/sensitive signal", isSensitive)

                val safeStrings = AccessibilityFieldSafety.redactSensitiveStrings(
                    text = node.text?.toString() ?: syntheticSecret,
                    contentDescription = node.contentDescription?.toString() ?: syntheticSecret,
                    hintText = node.hintText?.toString() ?: syntheticSecret,
                    isPassword = node.isPassword,
                    isAccessibilityDataSensitive = sensitiveFlag,
                    inputType = inputType
                )
                assertEquals("", safeStrings.text)
                assertEquals("", safeStrings.contentDescription)
                assertEquals("", safeStrings.hintText)
                assertFalse(safeStrings.toString().contains(syntheticSecret))
            }
        } finally {
            scenario.close()
        }
    }
}
