package com.aledari.arabicscreenagent.accessibility

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityFieldSafetyTest {

    @Test
    fun `only visible editable fields in the approved package qualify`() {
        assertTrue(
            AccessibilityFieldSafety.isSafeEditableField(
                expectedPackage = "com.google.android.apps.maps",
                actualPackage = "com.google.android.apps.maps",
                isEditable = true,
                isVisible = true,
                isPassword = false,
                isAccessibilityDataSensitive = false,
                inputType = InputType.TYPE_CLASS_TEXT
            )
        )
        assertFalse(fieldIsSafe(actualPackage = "com.example.other"))
        assertFalse(fieldIsSafe(actualPackage = ""))
        assertFalse(fieldIsSafe(isEditable = false))
        assertFalse(fieldIsSafe(isVisible = false))
    }

    @Test
    fun `password flag accessibility sensitive flag and password input types are rejected`() {
        assertFalse(fieldIsSafe(isPassword = true))
        assertFalse(fieldIsSafe(isAccessibilityDataSensitive = true))
        assertFalse(fieldIsSafe(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(fieldIsSafe(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertFalse(fieldIsSafe(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertFalse(fieldIsSafe(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))

        assertTrue(fieldIsSafe(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL))
        assertTrue(fieldIsSafe(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL))
    }

    @Test
    fun `candidate must be the approved node or its descendant not a focused unrelated field`() {
        assertTrue(
            AccessibilityFieldSafety.isSameOrDescendantOfApprovedNode(
                approvedNode = "search-control",
                candidateNode = "search-control",
                candidateAncestors = emptyList()
            )
        )
        assertTrue(
            AccessibilityFieldSafety.isSameOrDescendantOfApprovedNode(
                approvedNode = "search-control",
                candidateNode = "opened-edit-text",
                candidateAncestors = listOf("search-control", "root")
            )
        )
        assertFalse(
            AccessibilityFieldSafety.isSameOrDescendantOfApprovedNode(
                approvedNode = "search-control",
                candidateNode = "account-password",
                candidateAncestors = listOf("form", "root")
            )
        )
    }

    @Test
    fun `sensitive node strings are removed from snapshots for every sensitivity signal`() {
        val redactionCases = listOf(
            Triple(true, false, InputType.TYPE_CLASS_TEXT),
            Triple(false, true, InputType.TYPE_CLASS_TEXT),
            Triple(false, false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        )

        redactionCases.forEach { (isPassword, isSensitiveFlag, inputType) ->
            val strings = AccessibilityFieldSafety.redactSensitiveStrings(
                text = "private value",
                contentDescription = "private description",
                hintText = "private hint",
                isPassword = isPassword,
                isAccessibilityDataSensitive = isSensitiveFlag,
                inputType = inputType
            )
            assertEquals("", strings.text)
            assertEquals("", strings.contentDescription)
            assertEquals("", strings.hintText)
        }
    }

    @Test
    fun `non sensitive snapshot strings remain available`() {
        val strings = AccessibilityFieldSafety.redactSensitiveStrings(
            text = "Search",
            contentDescription = "Search places",
            hintText = "Where to?",
            isPassword = false,
            isAccessibilityDataSensitive = false,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        )

        assertEquals("Search", strings.text)
        assertEquals("Search places", strings.contentDescription)
        assertEquals("Where to?", strings.hintText)
    }

    private fun fieldIsSafe(
        actualPackage: String = "com.google.android.apps.maps",
        isEditable: Boolean = true,
        isVisible: Boolean = true,
        isPassword: Boolean = false,
        isAccessibilityDataSensitive: Boolean = false,
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): Boolean = AccessibilityFieldSafety.isSafeEditableField(
        expectedPackage = "com.google.android.apps.maps",
        actualPackage = actualPackage,
        isEditable = isEditable,
        isVisible = isVisible,
        isPassword = isPassword,
        isAccessibilityDataSensitive = isAccessibilityDataSensitive,
        inputType = inputType
    )
}
