package com.aledari.arabicscreenagent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import com.aledari.arabicscreenagent.R
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.model.AgentState
import com.aledari.arabicscreenagent.core.safety.SafetyPolicy
import com.aledari.arabicscreenagent.runtime.AgentRuntime
import com.aledari.arabicscreenagent.storage.SecureProviderStore
import com.aledari.arabicscreenagent.voice.AndroidSpeechCommandClient
import com.aledari.arabicscreenagent.voice.VoiceCommandCoordinator
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var layoutProviderPill: View
    private lateinit var layoutProviderPillBg: LinearLayout
    private lateinit var ivHeaderProviderDot: ImageView
    private lateinit var tvHeaderProviderName: TextView

    private lateinit var cardAccessibilityAlert: MaterialCardView
    private lateinit var cardExternalConsentBar: MaterialCardView
    private lateinit var btnRevokeConsentMain: MaterialButton

    private lateinit var cardInputNotice: MaterialCardView
    private lateinit var tvInputNotice: TextView

    private lateinit var layoutIdleState: LinearLayout
    private lateinit var layoutConversationThread: LinearLayout
    private lateinit var tvSubmittedTask: TextView
    private lateinit var ivAgentStateDot: ImageView
    private lateinit var tvAgentStateTitle: TextView
    private lateinit var tvExecutionStep: TextView
    private lateinit var tvAgentState: TextView
    private lateinit var layoutResultActions: LinearLayout

    private lateinit var tvVoiceStatus: TextView
    private lateinit var cardInputCapsule: MaterialCardView
    private lateinit var etTaskPrompt: EditText
    private lateinit var btnVoiceCommand: ImageButton
    private lateinit var btnStartTask: ImageButton
    private lateinit var tvVoicePrivacyNote: TextView

    private lateinit var layoutRunningDock: LinearLayout
    private lateinit var btnRevokeConsentRunning: MaterialButton
    private lateinit var btnStopTask: MaterialButton

    private lateinit var speechClient: AndroidSpeechCommandClient
    private lateinit var voiceCoordinator: VoiceCommandCoordinator

    private var currentProviderConfig: ProviderConfig = ProviderConfig()
    private var latestLogs: List<String> = emptyList()
    private var lastSubmittedTaskText: String = ""

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        PermissionPromptPrefs.saveOutcome(
            context = this,
            key = PermissionPromptPrefs.KEY_MICROPHONE,
            granted = granted,
            shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this,
                Manifest.permission.RECORD_AUDIO
            )
        )
        if (granted) {
            startVoiceListening()
        } else {
            val msg = "رُفضت صلاحية الميكروفون (RECORD_AUDIO)؛ احترمنا قرارك ولم يُنفّذ أي إجراء."
            showVoiceStatus(msg, isError = true)
            AgentRuntime.reportVoiceFailure()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        UiInsetsHelper.applyEdgeToEdge(
            activity = this,
            appBar = findViewById<View>(R.id.appBarLayout),
            scrollView = findViewById<View>(R.id.mainScrollView),
            bottomBar = findViewById<View>(R.id.bottomInputDock)
        )

        layoutProviderPill = findViewById(R.id.layoutProviderPill)
        layoutProviderPillBg = (layoutProviderPill as android.view.ViewGroup).getChildAt(0) as LinearLayout
        ivHeaderProviderDot = findViewById(R.id.ivHeaderProviderDot)
        tvHeaderProviderName = findViewById(R.id.tvHeaderProviderName)

        cardAccessibilityAlert = findViewById(R.id.cardAccessibilityAlert)
        cardExternalConsentBar = findViewById(R.id.cardExternalConsentBar)
        btnRevokeConsentMain = findViewById(R.id.btnRevokeConsentMain)

        cardInputNotice = findViewById(R.id.cardInputNotice)
        tvInputNotice = findViewById(R.id.tvInputNotice)

        layoutIdleState = findViewById(R.id.layoutIdleState)
        layoutConversationThread = findViewById(R.id.layoutConversationThread)
        tvSubmittedTask = findViewById(R.id.tvSubmittedTask)
        ivAgentStateDot = findViewById(R.id.ivAgentStateDot)
        tvAgentStateTitle = findViewById(R.id.tvAgentStateTitle)
        tvExecutionStep = findViewById(R.id.tvExecutionStep)
        tvAgentState = findViewById(R.id.tvAgentState)
        layoutResultActions = findViewById(R.id.layoutResultActions)

        tvVoiceStatus = findViewById(R.id.tvVoiceStatus)
        cardInputCapsule = findViewById(R.id.cardInputCapsule)
        etTaskPrompt = findViewById(R.id.etTaskPrompt)
        btnVoiceCommand = findViewById(R.id.btnVoiceCommand)
        btnStartTask = findViewById(R.id.btnStartTask)
        tvVoicePrivacyNote = findViewById(R.id.tvVoicePrivacyNote)

        layoutRunningDock = findViewById(R.id.layoutRunningDock)
        btnRevokeConsentRunning = findViewById(R.id.btnRevokeConsentRunning)
        btnStopTask = findViewById(R.id.btnStopTask)

        speechClient = AndroidSpeechCommandClient(this)
        voiceCoordinator = VoiceCommandCoordinator(
            displayRecognizedText = { transcript ->
                etTaskPrompt.setText(transcript)
                etTaskPrompt.setSelection(transcript.length)
                showVoiceStatus(getString(R.string.voice_recognized_direct, transcript), isError = false)
                AgentRuntime.reportVoiceRecognitionSuccess()
            },
            startTaskDirect = { transcript ->
                submitTaskText(transcript)
            },
            reportFailure = { safeReason ->
                lastSubmittedTaskText = etTaskPrompt.text?.toString().orEmpty().trim()
                showVoiceStatus(safeReason, isError = true)
                AgentRuntime.reportVoiceFailure()
            },
            displayPartialTranscript = { transcript ->
                if (speechClient.isListening()) {
                    showVoiceStatus(
                        getString(R.string.voice_partial_transcript, transcript),
                        isError = false
                    )
                }
            }
        )

        val openSettingsAction = {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        val openPermissionsAction = {
            startActivity(Intent(this, PermissionsActivity::class.java))
        }

        layoutProviderPill.setOnClickListener { openSettingsAction() }
        findViewById<ImageButton>(R.id.btnToolbarPermissions).setOnClickListener { openPermissionsAction() }
        findViewById<ImageButton>(R.id.btnToolbarSettings).setOnClickListener { openSettingsAction() }
        findViewById<MaterialButton>(R.id.btnInputNoticeSettings).setOnClickListener { openSettingsAction() }

        findViewById<MaterialButton>(R.id.btnActivateAccessibility).setOnClickListener {
            UiHelpers.openAccessibilitySettings(this)
        }
        findViewById<MaterialButton>(R.id.btnHyperOsHelp).setOnClickListener {
            showHyperOsHelpSheet()
        }

        findViewById<Chip>(R.id.chipShortcutPharmacy).setOnClickListener {
            fillShortcutPromptOnly(MainUiPolicy.PHARMACY_SHORTCUT_PROMPT)
        }
        findViewById<Chip>(R.id.chipShortcutFuel).setOnClickListener {
            fillShortcutPromptOnly(MainUiPolicy.FUEL_SHORTCUT_PROMPT)
        }
        findViewById<Chip>(R.id.chipShortcutAllowedApps).setOnClickListener {
            showAllowedAppsSheet()
        }
        findViewById<Chip>(R.id.chipShortcutLogs).setOnClickListener {
            showExecutionLogsSheet()
        }

        findViewById<MaterialButton>(R.id.btnResultOpenLogs).setOnClickListener {
            showExecutionLogsSheet()
        }
        findViewById<MaterialButton>(R.id.btnNewConversation).setOnClickListener {
            lastSubmittedTaskText = ""
            AgentRuntime.resetToIdleIfNotRunning()
        }

        val revokeAction = {
            AgentRuntime.revokeExternalConsent(this)
            refreshProviderUi()
        }
        btnRevokeConsentMain.setOnClickListener { revokeAction() }
        btnRevokeConsentRunning.setOnClickListener { revokeAction() }

        btnVoiceCommand.setOnClickListener {
            handleVoiceButtonClicked()
        }

        btnStartTask.setOnClickListener {
            submitTaskText(etTaskPrompt.text?.toString().orEmpty())
        }

        btnStopTask.setOnClickListener {
            cancelVoiceIfListening("توقف الاستماع الصوتي بناءً على طلب الإيقاف الفوري.")
            AgentRuntime.requestStop()
        }

        etTaskPrompt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                refreshTaskSupportNotice()
            }
        })
        etTaskPrompt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTaskText(etTaskPrompt.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        refreshVoiceButtonVisibility()
        observeRuntime()
        handleIncomingTaskIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingTaskIntent(intent)
    }

    private fun handleIncomingTaskIntent(intent: Intent?) {
        val prefill = MainUiPolicy.extractPrefillFromIncomingTask(intent?.getStringExtra("extra_task"))
        if (prefill != null) {
            etTaskPrompt.setText(prefill)
            etTaskPrompt.setSelection(prefill.length)
            refreshTaskSupportNotice()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshVoiceButtonVisibility()
        refreshProviderUi()
    }

    override fun onStop() {
        cancelVoiceIfListening("توقف الاستماع الصوتي؛ لا يستمع التطبيق في الخلفية.")
        super.onStop()
    }

    override fun onDestroy() {
        speechClient.cancelListening()
        super.onDestroy()
    }

    private fun refreshVoiceButtonVisibility() {
        val available = speechClient.isAvailable()
        btnVoiceCommand.visibility = if (available) View.VISIBLE else View.GONE
        tvVoicePrivacyNote.visibility = if (available) View.VISIBLE else View.GONE
        if (!available && tvVoiceStatus.visibility == View.VISIBLE) {
            tvVoiceStatus.visibility = View.GONE
        }
    }

    private fun fillShortcutPromptOnly(promptText: String) {
        etTaskPrompt.setText(promptText)
        etTaskPrompt.setSelection(promptText.length)
        if (AgentRuntime.agentState.value !is AgentState.Idle &&
            AgentRuntime.agentState.value !is AgentState.Running
        ) {
            lastSubmittedTaskText = ""
            AgentRuntime.resetToIdleIfNotRunning()
        }
        refreshTaskSupportNotice()
    }

    private fun submitTaskText(rawText: String) {
        val trimmed = rawText.trim()
        lastSubmittedTaskText = trimmed

        if (trimmed.isNotEmpty()) {
            when (val support = MainUiPolicy.evaluateTaskSupport(trimmed, currentProviderConfig)) {
                is LocalTaskSupportState.UnsupportedInLocalMode -> {
                    AgentRuntime.reportUnsupportedLocalTask(support.explanationArabic)
                    return
                }
                LocalTaskSupportState.Supported,
                is LocalTaskSupportState.ExternalBlockedByPolicy -> Unit
            }
        }
        AgentRuntime.startTask(this, rawText)
    }

    private fun refreshProviderUi() {
        currentProviderConfig = SecureProviderStore(this).load()
        val header = MainUiPolicy.resolveProviderHeader(currentProviderConfig)
        layoutProviderPill.contentDescription = header.contentDescriptionArabic
        tvHeaderProviderName.text = header.badgeText

        when (header.tone) {
            HeaderBadgeTone.NEUTRAL_LOCAL -> {
                ViewCompat.setBackgroundTintList(
                    layoutProviderPillBg,
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_neutral_container))
                )
                tvHeaderProviderName.setTextColor(
                    ContextCompat.getColor(this, R.color.status_on_neutral_container)
                )
                ImageViewCompat.setImageTintList(
                    ivHeaderProviderDot,
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_neutral_accent))
                )
            }
            HeaderBadgeTone.AMBER_ATTENTION -> {
                ViewCompat.setBackgroundTintList(
                    layoutProviderPillBg,
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_warning_container))
                )
                tvHeaderProviderName.setTextColor(
                    ContextCompat.getColor(this, R.color.status_on_warning_container)
                )
                ImageViewCompat.setImageTintList(
                    ivHeaderProviderDot,
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_warning_accent))
                )
            }
        }

        val isRunning = AgentRuntime.agentState.value is AgentState.Running
        cardExternalConsentBar.visibility =
            if (header.isExternalConsentActive && !isRunning) View.VISIBLE else View.GONE
        btnRevokeConsentRunning.visibility =
            if (header.isExternalConsentActive && isRunning) View.VISIBLE else View.GONE

        refreshTaskSupportNotice()
    }

    private fun refreshTaskSupportNotice() {
        val currentText = etTaskPrompt.text?.toString().orEmpty()
        val isRunning = AgentRuntime.agentState.value is AgentState.Running
        if (isRunning || currentText.isBlank()) {
            cardInputNotice.visibility = View.GONE
            return
        }

        when (val support = MainUiPolicy.evaluateTaskSupport(currentText, currentProviderConfig)) {
            LocalTaskSupportState.Supported -> {
                cardInputNotice.visibility = View.GONE
            }
            is LocalTaskSupportState.UnsupportedInLocalMode -> {
                tvInputNotice.text = support.explanationArabic
                cardInputNotice.visibility = View.VISIBLE
            }
            is LocalTaskSupportState.ExternalBlockedByPolicy -> {
                tvInputNotice.text =
                    "المزود الخارجي غير قابل للاستخدام الآن حسب سياسة الأمان:\n• " +
                        support.blockersArabic.joinToString("\n• ")
                cardInputNotice.visibility = View.VISIBLE
            }
        }
    }

    private fun observeRuntime() {
        lifecycleScope.launch {
            AgentRuntime.serviceConnected.collectLatest { connected ->
                cardAccessibilityAlert.visibility = if (connected) View.GONE else View.VISIBLE
            }
        }

        lifecycleScope.launch {
            AgentRuntime.agentState.collectLatest { state ->
                renderAgentState(state)
            }
        }

        lifecycleScope.launch {
            AgentRuntime.logs.collectLatest { entries ->
                latestLogs = entries
            }
        }
    }

    private fun renderAgentState(state: AgentState) {
        val isRunning = state is AgentState.Running
        val isIdle = state is AgentState.Idle

        layoutIdleState.visibility = if (isIdle) View.VISIBLE else View.GONE
        layoutConversationThread.visibility = if (isIdle) View.GONE else View.VISIBLE

        cardInputCapsule.visibility = if (isRunning) View.GONE else View.VISIBLE
        layoutRunningDock.visibility = if (isRunning) View.VISIBLE else View.GONE

        val micAvailable = speechClient.isAvailable()
        btnVoiceCommand.visibility = if (micAvailable) View.VISIBLE else View.GONE
        tvVoicePrivacyNote.visibility = if (micAvailable && !isRunning) View.VISIBLE else View.GONE

        val shownTask = lastSubmittedTaskText.ifBlank { etTaskPrompt.text?.toString().orEmpty().trim() }
        tvSubmittedTask.text = shownTask.ifBlank { "أمر بدون نص" }

        layoutResultActions.visibility = if (!isIdle && !isRunning) View.VISIBLE else View.GONE
        refreshProviderUi()

        when (state) {
            is AgentState.Idle -> {
                tvExecutionStep.visibility = View.GONE
            }
            is AgentState.Running -> {
                tvExecutionStep.visibility = View.VISIBLE
                tvExecutionStep.text = "الخطوة ${state.step} من ${state.maxSteps}"
                applyExecutionStatus(
                    title = "قيد التنفيذ",
                    detail = state.statusArabic,
                    dotColorRes = R.color.md_theme_primary,
                    strokeColorRes = R.color.md_theme_primary
                )
            }
            is AgentState.WaitingForUser -> {
                tvExecutionStep.visibility = View.GONE
                applyExecutionStatus(
                    title = state.reasonArabic,
                    detail = state.detailArabic,
                    dotColorRes = R.color.status_warning_accent,
                    strokeColorRes = R.color.status_warning_accent
                )
            }
            is AgentState.Completed -> {
                tvExecutionStep.visibility = View.GONE
                applyExecutionStatus(
                    title = "اكتملت المهمة بنجاح",
                    detail = state.summaryArabic,
                    dotColorRes = R.color.status_success_accent,
                    strokeColorRes = R.color.status_success_accent
                )
            }
            is AgentState.StoppedByUser -> {
                tvExecutionStep.visibility = View.GONE
                applyExecutionStatus(
                    title = "تم الإيقاف الفوري",
                    detail = "أُوقفت المهمة فوراً بناءً على طلبك.",
                    dotColorRes = R.color.stop_button_bg,
                    strokeColorRes = R.color.stop_button_bg
                )
            }
            is AgentState.Failed -> {
                tvExecutionStep.visibility = View.GONE
                applyExecutionStatus(
                    title = "تعذر إكمال المهمة",
                    detail = state.reasonArabic,
                    dotColorRes = R.color.stop_button_bg,
                    strokeColorRes = R.color.stop_button_bg
                )
            }
        }
    }

    private fun applyExecutionStatus(
        title: String,
        detail: String,
        @ColorRes dotColorRes: Int,
        @ColorRes strokeColorRes: Int
    ) {
        val card = findViewById<MaterialCardView>(R.id.cardExecutionBubble)
        card.strokeColor = ContextCompat.getColor(this, strokeColorRes)
        ImageViewCompat.setImageTintList(
            ivAgentStateDot,
            ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
        )
        tvAgentStateTitle.text = title
        tvAgentState.text = detail
    }

    private fun showHyperOsHelpSheet() {
        val dialog = BottomSheetDialog(this)
        val root = findViewById<ViewGroup>(android.R.id.content)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_hyperos_help, root, false)
        view.findViewById<MaterialButton>(R.id.btnSheetOpenAccessibility).setOnClickListener {
            dialog.dismiss()
            UiHelpers.openAccessibilitySettings(this)
        }
        view.findViewById<MaterialButton>(R.id.btnSheetOpenAppInfo).setOnClickListener {
            dialog.dismiss()
            UiHelpers.openAppDetailsSettings(this)
        }
        dialog.setContentView(view)
        dialog.show()
    }

    private fun showAllowedAppsSheet() {
        val dialog = BottomSheetDialog(this)
        val root = findViewById<ViewGroup>(android.R.id.content)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_allowed_apps, root, false)
        val header = MainUiPolicy.resolveProviderHeader(currentProviderConfig)
        view.findViewById<TextView>(R.id.tvSheetAllowedAppsSummary).text =
            getString(R.string.allowed_apps_summary, header.badgeText)
        view.findViewById<MaterialButton>(R.id.btnSheetAllowedClose).setOnClickListener {
            dialog.dismiss()
        }
        dialog.setContentView(view)
        dialog.show()
    }

    private fun showExecutionLogsSheet() {
        val dialog = BottomSheetDialog(this)
        val root = findViewById<ViewGroup>(android.R.id.content)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_execution_logs, root, false)
        view.findViewById<TextView>(R.id.tvSheetLogCount).text =
            resources.getQuantityString(R.plurals.log_lines_count, latestLogs.size, latestLogs.size)
        view.findViewById<TextView>(R.id.tvSheetLogBody).text = if (latestLogs.isEmpty()) {
            "لا توجد خطوات منفذة بعد."
        } else {
            latestLogs.mapIndexed { idx, line -> "${idx + 1}. $line" }.joinToString("\n")
        }
        view.findViewById<MaterialButton>(R.id.btnSheetLogClose).setOnClickListener {
            dialog.dismiss()
        }
        dialog.setContentView(view)
        dialog.show()
    }

    private fun handleVoiceButtonClicked() {
        if (!speechClient.isAvailable()) return
        if (speechClient.isListening()) {
            cancelVoiceIfListening("أُلغي الاستماع الصوتي بناءً على طلبك؛ لم يُنفّذ أي إجراء.")
            return
        }

        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            startVoiceListening()
            return
        }

        val state = PermissionStatusResolver.resolveRuntimeState(
            sdkInt = Build.VERSION.SDK_INT,
            minRequiredSdk = 23,
            isGranted = false,
            shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this,
                Manifest.permission.RECORD_AUDIO
            ),
            record = PermissionPromptPrefs.load(this, PermissionPromptPrefs.KEY_MICROPHONE)
        )
        if (state == RuntimePermissionState.DENIED_PERMANENTLY) {
            MaterialAlertDialogBuilder(this)
                .setTitle("صلاحية الميكروفون مرفوضة من النظام")
                .setMessage(
                    "اختَرت عدم السماح للميكروفون سابقاً. لتشغيل الأوامر الصوتية، افتح «الأذونات» من إعدادات التطبيق وفعّل الميكروفون يدوياً.\n\n" +
                        "تذكير: قد ترسل خدمة التعرف على الكلام بالهاتف الصوت خارج الجهاز، ولا يحفظ تطبيقنا أي تسجيلات صوتية."
                )
                .setPositiveButton("فتح إعدادات التطبيق") { _, _ ->
                    UiHelpers.openAppDetailsSettings(this)
                }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("طلب صلاحية الميكروفون للأمر الصوتي")
            .setMessage(PermissionCatalog.microphoneSpec.buildPrePromptDialogMessage())
            .setPositiveButton("متابعة وطلب الصلاحية") { _, _ ->
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            .setNegativeButton("إلغاء") { _, _ ->
                showVoiceStatus("أُلغي طلب الميكروفون؛ لم يُنفّذ أي إجراء.", isError = false)
            }
            .show()
    }

    private fun startVoiceListening() {
        btnVoiceCommand.isSelected = true
        btnVoiceCommand.contentDescription = getString(R.string.cd_mic_cancel_button)
        ViewCompat.setStateDescription(btnVoiceCommand, "جاري الاستماع")
        ImageViewCompat.setImageTintList(
            btnVoiceCommand,
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.stop_button_bg))
        )
        speechClient.startListening(
            onStatusArabic = { statusText ->
                runOnUiThread { showVoiceStatus(statusText, isError = false) }
            },
            onPartialTranscript = { transcript ->
                runOnUiThread {
                    if (speechClient.isListening()) {
                        voiceCoordinator.handlePartialTranscript(transcript)
                    }
                }
            },
            onResult = { result ->
                runOnUiThread {
                    resetVoiceMicTint()
                    voiceCoordinator.dispatch(result)
                }
            }
        )
    }

    private fun cancelVoiceIfListening(reasonArabic: String) {
        if (speechClient.isListening()) {
            speechClient.cancelListening()
            resetVoiceMicTint()
            showVoiceStatus(reasonArabic, isError = false)
        }
    }

    private fun resetVoiceMicTint() {
        btnVoiceCommand.isSelected = false
        btnVoiceCommand.contentDescription = getString(R.string.cd_mic_start_button)
        ViewCompat.setStateDescription(btnVoiceCommand, null)
        ImageViewCompat.setImageTintList(
            btnVoiceCommand,
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_theme_onSurfaceVariant))
        )
    }

    private fun showVoiceStatus(message: String, isError: Boolean) {
        tvVoiceStatus.visibility = View.VISIBLE
        tvVoiceStatus.text = message
        tvVoiceStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (isError) R.color.stop_button_bg else R.color.md_theme_primary
            )
        )
    }
}
