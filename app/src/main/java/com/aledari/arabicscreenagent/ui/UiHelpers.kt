package com.aledari.arabicscreenagent.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import com.aledari.arabicscreenagent.R

/**
 * Shared UI helpers for consistent status pills, accessibility status cards, and system navigation.
 */
object UiHelpers {

    fun styleBadge(
        context: Context,
        badge: TextView,
        label: String,
        @ColorRes bgColorRes: Int,
        @ColorRes fgColorRes: Int
    ) {
        badge.text = label
        ViewCompat.setBackgroundTintList(
            badge,
            ColorStateList.valueOf(ContextCompat.getColor(context, bgColorRes))
        )
        badge.setTextColor(ContextCompat.getColor(context, fgColorRes))
    }

    fun bindAccessibilityStatus(
        context: Context,
        connected: Boolean,
        tvStatus: TextView,
        tvBadge: TextView,
        ivIcon: ImageView
    ) {
        if (connected) {
            tvStatus.text = "الخدمة مفعلة ومتصلة وجاهزة لقراءة العناصر النصية داخل خرائط Google"
            styleBadge(
                context = context,
                badge = tvBadge,
                label = "مفعلة",
                bgColorRes = R.color.status_success_container,
                fgColorRes = R.color.status_on_success_container
            )
            ImageViewCompat.setImageTintList(
                ivIcon,
                ColorStateList.valueOf(ContextCompat.getColor(context, R.color.status_success_accent))
            )
        } else {
            tvStatus.text =
                "غير مفعلة حالياً. افتح «إعدادات الوصول» لتشغيلها؛ وعلى HyperOS فعّل «السماح بالإعدادات المقيدة» من معلومات التطبيق إذا ظهر حظر"
            styleBadge(
                context = context,
                badge = tvBadge,
                label = "غير مفعلة",
                bgColorRes = R.color.status_warning_container,
                fgColorRes = R.color.status_on_warning_container
            )
            ImageViewCompat.setImageTintList(
                ivIcon,
                ColorStateList.valueOf(ContextCompat.getColor(context, R.color.status_warning_accent))
            )
        }
    }

    fun openAccessibilitySettings(context: Context) {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        context.startActivity(intent)
    }
}
