package com.aledari.arabicscreenagent.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.model.Bounds

/**
 * Floating kill-switch and instant consent-revocation overlay rendered via
 * TYPE_ACCESSIBILITY_OVERLAY without adding SYSTEM_ALERT_WINDOW.
 */
class AgentOverlayController(
    private val context: Context,
    private val onStopClicked: () -> Unit,
    private val onRevokeConsentClicked: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: LinearLayout? = null
    private var tvStatus: TextView? = null
    private var btnStop: Button? = null
    private var btnRevokeConsent: Button? = null
    private var btnDismiss: Button? = null

    @Volatile
    private var attached: Boolean = false

    @Volatile
    private var overlayBounds: Bounds? = null

    @Volatile
    private var externalModeActive: Boolean = false

    fun isAttached(): Boolean = attached

    fun currentBounds(): Bounds? = overlayBounds

    fun setExternalMode(enabled: Boolean) {
        externalModeActive = enabled
        mainHandler.post {
            if (btnStop?.visibility == View.VISIBLE) {
                btnRevokeConsent?.visibility = if (enabled) View.VISIBLE else View.GONE
            }
        }
    }

    fun render(state: AgentState) {
        mainHandler.post {
            when (state) {
                is AgentState.Idle -> hideInternal()
                is AgentState.Running -> {
                    ensureAttached()
                    tvStatus?.text = "الخطوة ${state.step}/${state.maxSteps}: ${state.statusArabic}"
                    btnStop?.visibility = View.VISIBLE
                    btnRevokeConsent?.visibility = if (externalModeActive) View.VISIBLE else View.GONE
                    btnDismiss?.visibility = View.GONE
                }
                is AgentState.WaitingForUser -> {
                    ensureAttached()
                    tvStatus?.text = "${state.reasonArabic}\n${state.detailArabic}"
                    btnStop?.visibility = View.GONE
                    btnRevokeConsent?.visibility = View.GONE
                    btnDismiss?.visibility = View.VISIBLE
                }
                is AgentState.Completed -> {
                    ensureAttached()
                    tvStatus?.text = "تمت المهمة: ${state.summaryArabic}"
                    btnStop?.visibility = View.GONE
                    btnRevokeConsent?.visibility = View.GONE
                    btnDismiss?.visibility = View.VISIBLE
                }
                is AgentState.StoppedByUser -> {
                    ensureAttached()
                    tvStatus?.text = "تم إيقاف المساعد فوراً."
                    btnStop?.visibility = View.GONE
                    btnRevokeConsent?.visibility = View.GONE
                    btnDismiss?.visibility = View.VISIBLE
                }
                is AgentState.Failed -> {
                    ensureAttached()
                    tvStatus?.text = "توقف بسبب خطأ: ${state.reasonArabic}"
                    btnStop?.visibility = View.GONE
                    btnRevokeConsent?.visibility = View.GONE
                    btnDismiss?.visibility = View.VISIBLE
                }
            }
        }
    }

    fun hide() {
        mainHandler.post {
            hideInternal()
        }
    }

    private fun ensureAttached() {
        if (rootView != null) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F0161D21"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#557FD0EC"))
            }
        }

        val headerView = TextView(context).apply {
            text = "مساعد الشاشة الشخصي"
            setTextColor(Color.parseColor("#7FD0EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
        }

        val statusView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.2f)
            maxLines = 4
            setPadding(0, dp(4), 0, 0)
        }

        val stopButton = Button(context).apply {
            text = "إيقاف فوري (STOP)"
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D32F2F"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { onStopClicked() }
        }

        val revokeButton = Button(context).apply {
            text = "إلغاء الموافقة وإيقاف الإرسال"
            isAllCaps = false
            minHeight = dp(44)
            visibility = View.GONE
            setTextColor(Color.parseColor("#FFE082"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B2B0E"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { onRevokeConsentClicked() }
        }

        val dismissButton = Button(context).apply {
            text = "إخفاء"
            isAllCaps = false
            minHeight = dp(48)
            visibility = View.GONE
            setTextColor(Color.parseColor("#E3E8EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A353B"))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { hideInternal() }
        }

        val buttonParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }

        container.addView(headerView)
        container.addView(statusView)
        container.addView(stopButton, buttonParams)
        container.addView(revokeButton, buttonParams)
        container.addView(dismissButton, buttonParams)

        val params = WindowManager.LayoutParams(
            dp(260),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = OVERLAY_WINDOW_TITLE
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(48)
        }

        container.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (view.width > 0 && view.height > 0) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                overlayBounds = Bounds(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
            }
        }

        runCatching {
            windowManager.addView(container, params)
            rootView = container
            tvStatus = statusView
            btnStop = stopButton
            btnRevokeConsent = revokeButton
            btnDismiss = dismissButton
            attached = true
        }
    }

    private fun hideInternal() {
        val view = rootView ?: run {
            attached = false
            overlayBounds = null
            return
        }
        runCatching { windowManager.removeViewImmediate(view) }
        attached = false
        overlayBounds = null
        rootView = null
        tvStatus = null
        btnStop = null
        btnRevokeConsent = null
        btnDismiss = null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    companion object {
        const val OVERLAY_WINDOW_TITLE = "ArabicScreenAgentStopOverlay"
    }
}
