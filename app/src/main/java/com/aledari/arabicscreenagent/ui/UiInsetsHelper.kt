package com.aledari.arabicscreenagent.ui

import android.content.res.Configuration
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Shared Edge-to-Edge window inset helper for status bar, navigation bar, display cutouts,
 * and software keyboard (IME) across Android 11–16.
 */
object UiInsetsHelper {
    fun applyEdgeToEdge(
        activity: AppCompatActivity,
        appBar: View,
        scrollView: View,
        bottomBar: View? = null
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val isNight = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        val initialAppBarTop = appBar.paddingTop
        val initialAppBarLeft = appBar.paddingLeft
        val initialAppBarRight = appBar.paddingRight

        val initialScrollBottom = scrollView.paddingBottom
        val initialScrollLeft = scrollView.paddingLeft
        val initialScrollRight = scrollView.paddingRight

        val initialBottomBarBottom = bottomBar?.paddingBottom ?: 0
        val initialBottomBarLeft = bottomBar?.paddingLeft ?: 0
        val initialBottomBarRight = bottomBar?.paddingRight ?: 0

        ViewCompat.setOnApplyWindowInsetsListener(activity.window.decorView) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(bars.bottom, ime.bottom)

            appBar.setPadding(
                initialAppBarLeft + bars.left,
                initialAppBarTop + bars.top,
                initialAppBarRight + bars.right,
                appBar.paddingBottom
            )

            if (bottomBar != null) {
                scrollView.setPadding(
                    initialScrollLeft + bars.left,
                    scrollView.paddingTop,
                    initialScrollRight + bars.right,
                    initialScrollBottom
                )
                bottomBar.setPadding(
                    initialBottomBarLeft + bars.left,
                    bottomBar.paddingTop,
                    initialBottomBarRight + bars.right,
                    initialBottomBarBottom + bottomInset
                )
            } else {
                scrollView.setPadding(
                    initialScrollLeft + bars.left,
                    scrollView.paddingTop,
                    initialScrollRight + bars.right,
                    initialScrollBottom + bottomInset
                )
            }
            insets
        }
        ViewCompat.requestApplyInsets(activity.window.decorView)
    }
}
