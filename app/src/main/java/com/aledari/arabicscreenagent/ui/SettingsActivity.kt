package com.aledari.arabicscreenagent.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import com.aledari.arabicscreenagent.R
import com.aledari.arabicscreenagent.core.llm.ConnectionTestOutcome
import com.aledari.arabicscreenagent.core.llm.ConnectionTestRequest
import com.aledari.arabicscreenagent.core.llm.ProviderConfig
import com.aledari.arabicscreenagent.core.llm.ProviderConnectionTester
import com.aledari.arabicscreenagent.core.llm.ProviderDefaults
import com.aledari.arabicscreenagent.core.llm.ProviderKind
import com.aledari.arabicscreenagent.runtime.AgentRuntime
import com.aledari.arabicscreenagent.storage.ActionAuditRecord
import com.aledari.arabicscreenagent.storage.AuditActionType
import com.aledari.arabicscreenagent.storage.AuditOutcome
import com.aledari.arabicscreenagent.storage.EncryptedActionAuditLog
import com.aledari.arabicscreenagent.storage.SecureProviderStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var tvProviderModeBadge: TextView
    private lateinit var tvApiKeyBadge: TextView
    private lateinit var tvConsentBadge: TextView
    private lateinit var tvSavedKeyStatus: TextView
    private lateinit var btnClearSavedKey: MaterialButton
    private lateinit var tvActionAuditRecords: TextView
    private lateinit var btnClearActionAudit: MaterialButton
    private lateinit var actionAuditLog: EncryptedActionAuditLog

    private lateinit var cardProviderLocal: MaterialCardView
    private lateinit var cardProviderOpenRouter: MaterialCardView
    private lateinit var cardProviderOpenAi: MaterialCardView
    private lateinit var cardProviderGemini: MaterialCardView

    private lateinit var rbLocal: RadioButton
    private lateinit var rbOpenRouter: RadioButton
    private lateinit var rbOpenAi: RadioButton
    private lateinit var rbGemini: RadioButton

    private lateinit var cardLocalModeInfo: MaterialCardView
    private lateinit var cardExternalConnection: MaterialCardView
    private lateinit var cardExternalPrivacy: MaterialCardView
    private lateinit var cardPolicyReadiness: LinearLayout
    private lateinit var tvPolicyReadinessTitle: TextView
    private lateinit var tvPolicyReadinessDetail: TextView

    private lateinit var cardSaveFeedback: MaterialCardView
    private lateinit var ivSaveFeedbackIcon: ImageView
    private lateinit var tvSaveFeedback: TextView

    private lateinit var btnTestConnection: MaterialButton
    private lateinit var cardTestConnectionResult: MaterialCardView
    private lateinit var ivTestConnectionIcon: ImageView
    private lateinit var tvTestConnectionTitle: TextView
    private lateinit var tvTestConnectionDetail: TextView

    private lateinit var tilBaseUrl: TextInputLayout
    private lateinit var tilModelId: TextInputLayout
    private lateinit var tilApiKey: TextInputLayout

    private lateinit var etBaseUrl: TextInputEditText
    private lateinit var etModelId: TextInputEditText
    private lateinit var etApiKey: TextInputEditText
    private lateinit var cbConsent: MaterialCheckBox

    private val connectionTestController = SettingsConnectionTestController()
    private var activeTestJob: Job? = null

    private var currentKind: ProviderKind = ProviderKind.LOCAL_DRY_RUN
    private var savedApiKey: String = ""
    private var savedKeyAuthorizedBaseUrl: String = ""
    private var clearKeyRequested: Boolean = false
    private var suppressConsentDialog: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_settings)

        UiInsetsHelper.applyEdgeToEdge(
            activity = this,
            appBar = findViewById<View>(R.id.settingsAppBarLayout),
            scrollView = findViewById<View>(R.id.settingsScrollView)
        )

        findViewById<MaterialToolbar>(R.id.settingsToolbar).setNavigationOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnBackToMain).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnSettingsOpenPermissions).setOnClickListener {
            startActivity(Intent(this, PermissionsActivity::class.java))
        }

        val store = SecureProviderStore(this)
        actionAuditLog = EncryptedActionAuditLog(applicationContext)
        val current = store.load()
        savedApiKey = current.apiKey
        savedKeyAuthorizedBaseUrl = current.authorizedBaseUrlForKey
        currentKind = current.kind

        tvProviderModeBadge = findViewById(R.id.tvProviderModeBadge)
        tvApiKeyBadge = findViewById(R.id.tvApiKeyBadge)
        tvConsentBadge = findViewById(R.id.tvConsentBadge)
        tvSavedKeyStatus = findViewById(R.id.tvSavedKeyStatus)
        btnClearSavedKey = findViewById(R.id.btnClearSavedKey)
        tvActionAuditRecords = findViewById(R.id.tvActionAuditRecords)
        btnClearActionAudit = findViewById(R.id.btnClearActionAudit)
        btnClearActionAudit.isEnabled = false

        cardProviderLocal = findViewById(R.id.cardProviderLocal)
        cardProviderOpenRouter = findViewById(R.id.cardProviderOpenRouter)
        cardProviderOpenAi = findViewById(R.id.cardProviderOpenAi)
        cardProviderGemini = findViewById(R.id.cardProviderGemini)

        rbLocal = findViewById(R.id.rbLocalDryRun)
        rbOpenRouter = findViewById(R.id.rbOpenRouter)
        rbOpenAi = findViewById(R.id.rbOpenAiCompatible)
        rbGemini = findViewById(R.id.rbGeminiRest)

        cardLocalModeInfo = findViewById(R.id.cardLocalModeInfo)
        cardExternalConnection = findViewById(R.id.cardExternalConnection)
        cardExternalPrivacy = findViewById(R.id.cardExternalPrivacy)
        cardPolicyReadiness = findViewById(R.id.cardPolicyReadiness)
        tvPolicyReadinessTitle = findViewById(R.id.tvPolicyReadinessTitle)
        tvPolicyReadinessDetail = findViewById(R.id.tvPolicyReadinessDetail)

        cardSaveFeedback = findViewById(R.id.cardSaveFeedback)
        ivSaveFeedbackIcon = findViewById(R.id.ivSaveFeedbackIcon)
        tvSaveFeedback = findViewById(R.id.tvSaveFeedback)

        btnTestConnection = findViewById(R.id.btnTestConnection)
        cardTestConnectionResult = findViewById(R.id.cardTestConnectionResult)
        ivTestConnectionIcon = findViewById(R.id.ivTestConnectionIcon)
        tvTestConnectionTitle = findViewById(R.id.tvTestConnectionTitle)
        tvTestConnectionDetail = findViewById(R.id.tvTestConnectionDetail)

        tilBaseUrl = findViewById(R.id.tilBaseUrl)
        tilModelId = findViewById(R.id.tilModelId)
        tilApiKey = findViewById(R.id.tilApiKey)

        etBaseUrl = findViewById(R.id.etBaseUrl)
        etModelId = findViewById(R.id.etModelId)
        etApiKey = findViewById(R.id.etApiKey)
        cbConsent = findViewById(R.id.cbExternalConsent)

        cardProviderLocal.setOnClickListener { selectProviderKind(ProviderKind.LOCAL_DRY_RUN) }
        cardProviderOpenRouter.setOnClickListener { selectProviderKind(ProviderKind.OPENROUTER) }
        cardProviderOpenAi.setOnClickListener { selectProviderKind(ProviderKind.OPENAI_COMPATIBLE) }
        cardProviderGemini.setOnClickListener { selectProviderKind(ProviderKind.GEMINI_REST) }

        val initialBaseUrl = when {
            current.kind == ProviderKind.OPENROUTER ->
                current.baseUrl.ifBlank { ProviderDefaults.OPENROUTER_BASE_URL }
            current.kind == ProviderKind.GEMINI_REST && current.baseUrl.isBlank() ->
                ProviderDefaults.GEMINI_DEFAULT_BASE_URL
            else -> current.baseUrl
        }
        etBaseUrl.setText(initialBaseUrl)
        etModelId.setText(current.modelId)
        // Security requirement: never prefill or expose a previously saved API key in full.
        etApiKey.setText("")

        suppressConsentDialog = true
        cbConsent.isChecked = current.externalScreenSharingApproved
        suppressConsentDialog = false

        cbConsent.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressConsentDialog && isChecked) {
                showConsentRiskConfirmationDialog()
            } else {
                updateUiState()
            }
        }

        etBaseUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                tilBaseUrl.error = null
                updatePolicyReadinessCard()
            }
        })
        etModelId.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                tilModelId.error = null
                updatePolicyReadinessCard()
            }
        })
        etApiKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                tilApiKey.error = null
                updatePolicyReadinessCard()
            }
        })

        btnClearSavedKey.setOnClickListener {
            clearKeyRequested = true
            etApiKey.setText("")
            updateKeyDisplay()
            updatePolicyReadinessCard()
            showFeedback(success = true, message = getString(R.string.settings_clear_key_confirmation))
        }

        btnClearActionAudit.setOnClickListener { confirmClearActionAudit() }

        btnTestConnection.setOnClickListener {
            handleTestConnectionClick()
        }

        findViewById<MaterialButton>(R.id.btnSaveSettings).setOnClickListener {
            saveSettings(store)
        }

        updateUiState()
        refreshActionAuditRecords()
    }

    private fun refreshActionAuditRecords() {
        btnClearActionAudit.isEnabled = false
        lifecycleScope.launch {
            val records = withContext(Dispatchers.IO) { actionAuditLog.readRecords() }
            if (!isFinishing && !isDestroyed) {
                renderActionAuditRecords(records)
                btnClearActionAudit.isEnabled = true
            }
        }
    }

    private fun renderActionAuditRecords(records: List<ActionAuditRecord>) {
        if (records.isEmpty()) {
            tvActionAuditRecords.text = getString(R.string.action_audit_empty)
            return
        }
        val dateFormat = DateFormat.getDateTimeInstance(
            DateFormat.SHORT,
            DateFormat.SHORT,
            Locale.getDefault()
        )
        tvActionAuditRecords.text = records.asReversed().joinToString("\n") { record ->
            getString(
                R.string.action_audit_entry_format,
                dateFormat.format(Date(record.timestampEpochMs)),
                getString(actionLabelResource(record.actionType)),
                getString(outcomeLabelResource(record.outcome))
            )
        }
    }

    private fun actionLabelResource(actionType: AuditActionType): Int = when (actionType) {
        AuditActionType.OPEN_APP -> R.string.action_audit_action_open_app
        AuditActionType.TAP -> R.string.action_audit_action_tap
        AuditActionType.TYPE_TEXT -> R.string.action_audit_action_type_text
        AuditActionType.SCROLL -> R.string.action_audit_action_scroll
        AuditActionType.NAVIGATE_BACK -> R.string.action_audit_action_back
        AuditActionType.ASK_USER -> R.string.action_audit_action_ask_user
        AuditActionType.DONE -> R.string.action_audit_action_done
        AuditActionType.FAIL -> R.string.action_audit_action_fail
    }

    private fun outcomeLabelResource(outcome: AuditOutcome): Int = when (outcome) {
        AuditOutcome.SUCCESS -> R.string.action_audit_outcome_success
        AuditOutcome.FAILURE -> R.string.action_audit_outcome_failure
        AuditOutcome.NEEDS_USER -> R.string.action_audit_outcome_needs_user
        AuditOutcome.RETRYABLE_UI_CHANGE -> R.string.action_audit_outcome_retryable
    }

    private fun confirmClearActionAudit() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.action_audit_clear_title)
            .setMessage(R.string.action_audit_clear_message)
            .setNegativeButton(R.string.action_audit_cancel, null)
            .setPositiveButton(R.string.action_audit_confirm_clear) { _, _ -> clearActionAuditRecords() }
            .show()
    }

    private fun clearActionAuditRecords() {
        btnClearActionAudit.isEnabled = false
        lifecycleScope.launch {
            val cleared = withContext(Dispatchers.IO) { actionAuditLog.clear() }
            if (!isFinishing && !isDestroyed) {
                if (cleared) {
                    renderActionAuditRecords(emptyList())
                    Toast.makeText(this@SettingsActivity, R.string.action_audit_cleared, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@SettingsActivity, R.string.action_audit_clear_failed, Toast.LENGTH_SHORT).show()
                }
                btnClearActionAudit.isEnabled = true
            }
        }
    }

    private fun selectProviderKind(nextKind: ProviderKind) {
        val previousKind = currentKind
        currentKind = nextKind
        cancelOngoingTestUi()
        cardTestConnectionResult.visibility = View.GONE
        if (nextKind == ProviderKind.OPENROUTER) {
            etBaseUrl.setText(ProviderDefaults.OPENROUTER_BASE_URL)
        } else if (nextKind == ProviderKind.GEMINI_REST &&
            (etBaseUrl.text.isNullOrBlank() ||
                ProviderDefaults.urlsMatchNormalized(
                    etBaseUrl.text?.toString().orEmpty(),
                    ProviderDefaults.OPENROUTER_BASE_URL
                ))
        ) {
            etBaseUrl.setText(ProviderDefaults.GEMINI_DEFAULT_BASE_URL)
        } else if (previousKind == ProviderKind.OPENROUTER &&
            ProviderDefaults.urlsMatchNormalized(
                etBaseUrl.text?.toString().orEmpty(),
                ProviderDefaults.OPENROUTER_BASE_URL
            )
        ) {
            etBaseUrl.setText("")
        }
        clearInlineErrors()
        updateUiState()
    }

    private fun updateUiState() {
        val isRemote = currentKind != ProviderKind.LOCAL_DRY_RUN
        val isOpenRouter = currentKind == ProviderKind.OPENROUTER

        syncProviderCardsSelection()

        // Hide unnecessary external inputs completely when Local Dry Run is selected.
        cardLocalModeInfo.visibility = if (isRemote) View.GONE else View.VISIBLE
        cardExternalConnection.visibility = if (isRemote) View.VISIBLE else View.GONE
        cardExternalPrivacy.visibility = if (isRemote) View.VISIBLE else View.GONE

        etBaseUrl.isFocusable = !isOpenRouter
        etBaseUrl.isFocusableInTouchMode = !isOpenRouter
        etBaseUrl.isCursorVisible = !isOpenRouter
        tilBaseUrl.helperText = when (currentKind) {
            ProviderKind.OPENROUTER ->
                getString(R.string.settings_base_url_helper_openrouter)
            ProviderKind.GEMINI_REST ->
                getString(R.string.settings_base_url_helper_gemini)
            else ->
                getString(R.string.settings_base_url_helper_openai)
        }

        if (isRemote) {
            val modeLabel = when (currentKind) {
                ProviderKind.OPENROUTER -> "OpenRouter"
                ProviderKind.GEMINI_REST -> "Gemini REST"
                else -> "OpenAI-Compatible"
            }
            UiHelpers.styleBadge(
                this,
                tvProviderModeBadge,
                modeLabel,
                R.color.status_warning_container,
                R.color.status_on_warning_container
            )
        } else {
            UiHelpers.styleBadge(
                this,
                tvProviderModeBadge,
                "محلي بدون API",
                R.color.status_neutral_container,
                R.color.status_on_neutral_container
            )
        }

        when {
            !isRemote -> UiHelpers.styleBadge(
                this,
                tvConsentBadge,
                "محلي فقط",
                R.color.status_neutral_container,
                R.color.status_on_neutral_container
            )
            cbConsent.isChecked -> UiHelpers.styleBadge(
                this,
                tvConsentBadge,
                getString(R.string.settings_consent_enabled_badge),
                R.color.status_warning_container,
                R.color.status_on_warning_container
            )
            else -> UiHelpers.styleBadge(
                this,
                tvConsentBadge,
                getString(R.string.settings_consent_disabled_badge),
                R.color.status_warning_container,
                R.color.status_on_warning_container
            )
        }

        updateKeyDisplay()
        updatePolicyReadinessCard()
    }

    private fun syncProviderCardsSelection() {
        val pairs = listOf(
            Triple(cardProviderLocal, rbLocal, ProviderKind.LOCAL_DRY_RUN to getString(R.string.settings_provider_local_title)),
            Triple(cardProviderOpenRouter, rbOpenRouter, ProviderKind.OPENROUTER to getString(R.string.settings_provider_openrouter_title)),
            Triple(cardProviderOpenAi, rbOpenAi, ProviderKind.OPENAI_COMPATIBLE to getString(R.string.settings_provider_openai_title)),
            Triple(cardProviderGemini, rbGemini, ProviderKind.GEMINI_REST to getString(R.string.settings_provider_gemini_title))
        )
        val density = resources.displayMetrics.density
        val selectedStrokePx = (2f * density).toInt().coerceAtLeast(2)
        val defaultStrokePx = (1f * density).toInt().coerceAtLeast(1)
        val primaryColor = ContextCompat.getColor(this, R.color.md_theme_primary)
        val outlineColor = ContextCompat.getColor(this, R.color.md_theme_outlineVariant)

        pairs.forEach { (card, radio, kindAndTitle) ->
            val (kind, title) = kindAndTitle
            val selected = currentKind == kind
            radio.isChecked = selected
            card.strokeWidth = if (selected) selectedStrokePx else defaultStrokePx
            card.strokeColor = if (selected) primaryColor else outlineColor
            val stateLabel = if (selected) "محدّد" else "غير محدّد"
            ViewCompat.setStateDescription(card, stateLabel)
            card.contentDescription = "$title — $stateLabel"
        }
    }

    private fun updateKeyDisplay() {
        val effectiveSaved = if (clearKeyRequested) "" else savedApiKey
        val masked = SettingsFormValidator.maskSavedApiKey(effectiveSaved)
        if (masked.isNotEmpty()) {
            tvSavedKeyStatus.text =
                "حالة المفتاح المحفوظ: محفوظ ومشفر ($masked) — مخفي ولا يُعرض كاملاً."
            tilApiKey.hint = "أدخل مفتاحاً جديداً لاستبداله (اتركه فارغاً للإبقاء عليه)"
            btnClearSavedKey.visibility = View.VISIBLE
            UiHelpers.styleBadge(
                this,
                tvApiKeyBadge,
                "محفوظ ومشفر",
                R.color.status_info_container,
                R.color.status_on_info_container
            )
        } else {
            tvSavedKeyStatus.text = "حالة المفتاح المحفوظ: لا يوجد مفتاح محفوظ حالياً."
            tilApiKey.hint = "مفتاح الـ API (مخفي افتراضياً)"
            btnClearSavedKey.visibility = View.GONE
            UiHelpers.styleBadge(
                this,
                tvApiKeyBadge,
                "غير محفوظ",
                R.color.status_neutral_container,
                R.color.status_on_neutral_container
            )
        }
    }

    private fun updatePolicyReadinessCard() {
        if (currentKind == ProviderKind.LOCAL_DRY_RUN) return
        val rawBaseUrl = ProviderDefaults.trimEdges(etBaseUrl.text?.toString().orEmpty())
        val effectiveBaseUrl = if (currentKind == ProviderKind.OPENROUTER) {
            ProviderDefaults.OPENROUTER_BASE_URL
        } else {
            rawBaseUrl
        }
        val enteredKey = etApiKey.text?.toString().orEmpty()
        val effectiveKey = SettingsFormValidator.resolveEffectiveApiKey(
            enteredKey = enteredKey,
            existingSavedKey = savedApiKey,
            clearSavedRequested = clearKeyRequested
        )
        val needsUrlConfirm = SettingsFormValidator.requiresUrlChangeConfirmation(
            kind = currentKind,
            enteredNewKey = enteredKey,
            existingSavedKey = savedApiKey,
            clearSavedRequested = clearKeyRequested,
            previouslyAuthorizedBaseUrl = savedKeyAuthorizedBaseUrl,
            newBaseUrl = effectiveBaseUrl
        )
        val readiness = SettingsFormValidator.evaluateExternalReadiness(
            kind = currentKind,
            baseUrl = effectiveBaseUrl,
            modelId = ProviderDefaults.trimEdges(etModelId.text?.toString().orEmpty()),
            effectiveApiKey = effectiveKey,
            consentApproved = cbConsent.isChecked,
            requiresUrlConfirm = needsUrlConfirm
        )

        tvPolicyReadinessTitle.text = readiness.statusBadgeArabic
        if (readiness.usableByPolicy) {
            tvPolicyReadinessTitle.setTextColor(ContextCompat.getColor(this, R.color.status_warning_accent))
            tvPolicyReadinessDetail.text = getString(
                R.string.settings_external_ready_notice,
                readiness.statusDetailArabic
            )
        } else {
            tvPolicyReadinessTitle.setTextColor(ContextCompat.getColor(this, R.color.stop_button_bg))
            tvPolicyReadinessDetail.text =
                readiness.statusDetailArabic + "\n• " + readiness.blockersArabic.joinToString("\n• ")
        }
    }

    private fun handleTestConnectionClick() {
        clearInlineErrors()
        val precheck = connectionTestController.evaluatePrecheck(
            kind = currentKind,
            rawBaseUrl = etBaseUrl.text?.toString().orEmpty(),
            rawModelId = etModelId.text?.toString().orEmpty(),
            enteredApiKey = etApiKey.text?.toString().orEmpty(),
            existingSavedKey = savedApiKey,
            clearSavedRequested = clearKeyRequested,
            previouslyAuthorizedBaseUrl = savedKeyAuthorizedBaseUrl
        )

        when (precheck) {
            is ConnectionTestPrecheck.InvalidInput -> {
                tilBaseUrl.error = precheck.baseUrlError
                tilModelId.error = precheck.modelIdError
                tilApiKey.error = precheck.apiKeyError
                focusFirstInvalidField(precheck.modelIdError, precheck.baseUrlError, precheck.apiKeyError)
                renderTestConnectionCard(
                    bgRes = R.color.md_theme_errorContainer,
                    fgRes = R.color.md_theme_onErrorContainer,
                    accentRes = R.color.stop_button_bg,
                    iconRes = R.drawable.ic_error,
                    title = "تعذر بدء الاختبار: مدخلات غير صالحة (${ProviderConnectionTester.formatDurationMs(0L)})",
                    detail = precheck.summaryArabic
                )
            }

            is ConnectionTestPrecheck.NeedsUrlConfirmation -> {
                val prevLabel = precheck.previousUrl.ifBlank { "عنوان غير محدد سابقاً" }
                MaterialAlertDialogBuilder(this)
                    .setTitle("تأكيد اختبار الاتصال بعنوان مختلف")
                    .setMessage(
                        "المفتاح المحفوظ كان مخصصاً للعنوان:\n$prevLabel\n\n" +
                            "هل تؤكد إرسال نفس المفتاح لاختبار الاتصال بالعنوان:\n${precheck.newUrl}؟"
                    )
                    .setPositiveButton("تأكيد وإجراء الاختبار") { _, _ ->
                        launchConnectionTest(precheck.pendingRequest)
                    }
                    .setNegativeButton("إلغاء") { _, _ ->
                        renderTestConnectionCard(
                            bgRes = R.color.status_warning_container,
                            fgRes = R.color.status_on_warning_container,
                            accentRes = R.color.status_warning_accent,
                            iconRes = R.drawable.ic_warning,
                            title = "أُلغي اختبار الاتصال قبل الإرسال",
                            detail = "لم يُرسل المفتاح المحفوظ إلى العنوان الجديد."
                        )
                    }
                    .show()
            }

            is ConnectionTestPrecheck.Ready -> {
                launchConnectionTest(precheck.request)
            }
        }
    }

    private fun launchConnectionTest(request: ConnectionTestRequest) {
        cancelOngoingTestUi()
        btnTestConnection.isEnabled = false
        btnTestConnection.text = getString(R.string.settings_test_connection_running)
        renderTestConnectionCard(
            bgRes = R.color.status_info_container,
            fgRes = R.color.status_on_info_container,
            accentRes = R.color.status_info_accent,
            iconRes = R.drawable.ic_info,
            title = "جاري اختبار الاتصال بالمزوّد (المهلة ١٥ ثانية)...",
            detail = "يُرسل طلب قصير وثابت دون نص الشاشة أو المهمة أو السجل."
        )

        activeTestJob = lifecycleScope.launch {
            try {
                val outcome = connectionTestController.executeTest(request)
                if (isFinishing || isDestroyed) return@launch
                when (outcome) {
                    is ConnectionTestOutcome.Connected -> renderTestConnectionCard(
                        bgRes = R.color.status_success_container,
                        fgRes = R.color.status_on_success_container,
                        accentRes = R.color.status_success_accent,
                        iconRes = R.drawable.ic_check_circle,
                        title = "نجح الاتصال واستجاب النموذج (HTTP ${outcome.statusCode} • ${ProviderConnectionTester.formatDurationMs(outcome.latencyMs)})",
                        detail = "${outcome.summaryArabic}\nتنبيه: نجاح الاختبار لا يفعّل مشاركة الشاشة أو تنفيذ المهام الخارجية."
                    )

                    is ConnectionTestOutcome.RequestRejected -> renderTestConnectionCard(
                        bgRes = R.color.status_warning_container,
                        fgRes = R.color.status_on_warning_container,
                        accentRes = R.color.status_warning_accent,
                        iconRes = R.drawable.ic_warning,
                        title = "تم الوصول للخادم لكنه رفض الطلب (HTTP ${outcome.statusCode} • ${ProviderConnectionTester.formatDurationMs(outcome.latencyMs)})",
                        detail = outcome.summaryArabic
                    )

                    is ConnectionTestOutcome.NetworkFailed -> renderTestConnectionCard(
                        bgRes = R.color.md_theme_errorContainer,
                        fgRes = R.color.md_theme_onErrorContainer,
                        accentRes = R.color.stop_button_bg,
                        iconRes = R.drawable.ic_error,
                        title = "تعذر الاتصال أو انتهت المهلة (${ProviderConnectionTester.formatDurationMs(outcome.latencyMs)})",
                        detail = outcome.summaryArabic
                    )

                    is ConnectionTestOutcome.InvalidInput -> {
                        tilBaseUrl.error = outcome.baseUrlError
                        tilModelId.error = outcome.modelIdError
                        tilApiKey.error = outcome.apiKeyError
                        renderTestConnectionCard(
                            bgRes = R.color.md_theme_errorContainer,
                            fgRes = R.color.md_theme_onErrorContainer,
                            accentRes = R.color.stop_button_bg,
                            iconRes = R.drawable.ic_error,
                            title = "تعذر بدء الاختبار: مدخلات غير صالحة (${ProviderConnectionTester.formatDurationMs(outcome.latencyMs)})",
                            detail = outcome.summaryArabic
                        )
                    }
                }
            } finally {
                if (!isFinishing && !isDestroyed) {
                    btnTestConnection.isEnabled = true
                    btnTestConnection.text = getString(R.string.settings_test_connection_button)
                }
            }
        }
    }

    private fun cancelOngoingTestUi() {
        activeTestJob?.cancel()
        activeTestJob = null
        connectionTestController.cancelActive()
        btnTestConnection.isEnabled = true
        btnTestConnection.text = getString(R.string.settings_test_connection_button)
    }

    private fun renderTestConnectionCard(
        @ColorRes bgRes: Int,
        @ColorRes fgRes: Int,
        @ColorRes accentRes: Int,
        @DrawableRes iconRes: Int,
        title: String,
        detail: String
    ) {
        cardTestConnectionResult.visibility = View.VISIBLE
        cardTestConnectionResult.setCardBackgroundColor(ContextCompat.getColor(this, bgRes))
        tvTestConnectionTitle.text = title
        tvTestConnectionTitle.setTextColor(ContextCompat.getColor(this, fgRes))
        tvTestConnectionDetail.text = detail
        tvTestConnectionDetail.setTextColor(ContextCompat.getColor(this, fgRes))
        ivTestConnectionIcon.setImageResource(iconRes)
        ImageViewCompat.setImageTintList(
            ivTestConnectionIcon,
            ColorStateList.valueOf(ContextCompat.getColor(this, accentRes))
        )
    }

    private fun saveSettings(store: SecureProviderStore) {
        clearInlineErrors()
        val kind = currentKind
        val rawBaseUrl = ProviderDefaults.trimEdges(etBaseUrl.text?.toString().orEmpty())
        val baseUrl = if (kind == ProviderKind.OPENROUTER) {
            ProviderDefaults.OPENROUTER_BASE_URL
        } else {
            rawBaseUrl
        }
        val modelId = ProviderDefaults.trimEdges(etModelId.text?.toString().orEmpty())
        val enteredKey = etApiKey.text?.toString().orEmpty()
        val effectiveKey = SettingsFormValidator.resolveEffectiveApiKey(
            enteredKey = enteredKey,
            existingSavedKey = savedApiKey,
            clearSavedRequested = clearKeyRequested
        )

        when (val validation = SettingsFormValidator.validate(kind, baseUrl, modelId, effectiveKey)) {
            is SettingsValidationResult.Invalid -> {
                tilBaseUrl.error = validation.baseUrlError
                tilModelId.error = validation.modelIdError
                tilApiKey.error = validation.apiKeyError
                focusFirstInvalidField(validation.modelIdError, validation.baseUrlError, validation.apiKeyError)
                showFeedback(success = false, message = validation.summaryArabic)
                return
            }
            SettingsValidationResult.Valid -> Unit
        }

        val normalizedBaseUrl = if (kind == ProviderKind.LOCAL_DRY_RUN) {
            ""
        } else {
            ProviderDefaults.normalizeBaseUrl(baseUrl)
        }
        val approvedForExternal = kind != ProviderKind.LOCAL_DRY_RUN && cbConsent.isChecked
        val boundUrl = if (effectiveKey.isNotBlank() && kind != ProviderKind.LOCAL_DRY_RUN) {
            normalizedBaseUrl
        } else {
            ""
        }
        val updated = ProviderConfig(
            kind = kind,
            baseUrl = normalizedBaseUrl,
            modelId = modelId,
            apiKey = effectiveKey,
            externalScreenSharingApproved = approvedForExternal,
            authorizedBaseUrlForKey = boundUrl
        )

        val needsUrlConfirmation = SettingsFormValidator.requiresUrlChangeConfirmation(
            kind = kind,
            enteredNewKey = enteredKey,
            existingSavedKey = savedApiKey,
            clearSavedRequested = clearKeyRequested,
            previouslyAuthorizedBaseUrl = savedKeyAuthorizedBaseUrl,
            newBaseUrl = normalizedBaseUrl
        )
        if (needsUrlConfirmation) {
            val prevLabel = savedKeyAuthorizedBaseUrl.ifBlank { "عنوان غير محدد سابقاً" }
            MaterialAlertDialogBuilder(this)
                .setTitle("تأكيد إرسال المفتاح إلى عنوان مختلف")
                .setMessage(
                    "المفتاح المحفوظ كان مخصصاً للعنوان:\n$prevLabel\n\n" +
                        "هل تؤكد إرسال نفس المفتاح إلى العنوان الجديد:\n$normalizedBaseUrl؟"
                )
                .setPositiveButton("تأكيد العنوان وحفظ") { _, _ ->
                    commitSave(store, updated)
                }
                .setNegativeButton("إلغاء") { _, _ ->
                    showFeedback(
                        success = false,
                        message = "أُلغي الحفظ ولم يُربط المفتاح بالعنوان الجديد."
                    )
                }
                .show()
            return
        }

        commitSave(store, updated)
    }

    private fun showConsentRiskConfirmationDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_consent_dialog_title)
            .setMessage(R.string.settings_consent_dialog_message)
            .setPositiveButton(R.string.settings_consent_dialog_positive) { _, _ ->
                updateUiState()
            }
            .setNegativeButton(R.string.settings_consent_dialog_negative) { _, _ ->
                suppressConsentDialog = true
                cbConsent.isChecked = false
                suppressConsentDialog = false
                updateUiState()
            }
            .setOnCancelListener {
                suppressConsentDialog = true
                cbConsent.isChecked = false
                suppressConsentDialog = false
                updateUiState()
            }
            .show()
    }

    private fun commitSave(store: SecureProviderStore, updated: ProviderConfig) {
        runCatching {
            store.save(updated)
        }.onSuccess {
            savedApiKey = updated.apiKey
            savedKeyAuthorizedBaseUrl = updated.authorizedBaseUrlForKey
            clearKeyRequested = false
            etApiKey.setText("")
            if (updated.kind != ProviderKind.LOCAL_DRY_RUN) {
                etBaseUrl.setText(updated.baseUrl)
            }
            etModelId.setText(updated.modelId)
            AgentRuntime.syncConsentFromSettings(this)
            updateUiState()

            val msg = when {
                updated.kind == ProviderKind.LOCAL_DRY_RUN ->
                    getString(R.string.settings_local_save_confirmation)
                updated.externalScreenSharingApproved ->
                    getString(R.string.settings_consent_saved)
                else ->
                    getString(R.string.settings_external_disabled_confirmation)
            }
            showFeedback(success = true, message = msg)
            Toast.makeText(this, "تم حفظ الإعدادات محلياً.", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            showFeedback(
                success = false,
                message = "تعذر حفظ الإعدادات محلياً بسبب خطأ في التخزين الآمن (${err::class.simpleName ?: "غير متوقع"})."
            )
        }
    }

    private fun clearInlineErrors() {
        tilBaseUrl.error = null
        tilModelId.error = null
        tilApiKey.error = null
    }

    private fun focusFirstInvalidField(modelErr: String?, baseUrlErr: String?, apiKeyErr: String?) {
        when {
            modelErr != null -> etModelId.requestFocus()
            baseUrlErr != null -> etBaseUrl.requestFocus()
            apiKeyErr != null -> etApiKey.requestFocus()
        }
    }

    private fun showFeedback(success: Boolean, message: String) {
        @ColorRes val bgRes = if (success) R.color.status_success_container else R.color.md_theme_errorContainer
        @ColorRes val fgRes = if (success) R.color.status_on_success_container else R.color.md_theme_onErrorContainer
        @ColorRes val accentRes = if (success) R.color.status_success_accent else R.color.stop_button_bg
        @DrawableRes val iconRes = if (success) R.drawable.ic_check_circle else R.drawable.ic_error

        cardSaveFeedback.visibility = View.VISIBLE
        cardSaveFeedback.setCardBackgroundColor(ContextCompat.getColor(this, bgRes))
        tvSaveFeedback.text = message
        tvSaveFeedback.setTextColor(ContextCompat.getColor(this, fgRes))
        ivSaveFeedbackIcon.setImageResource(iconRes)
        ImageViewCompat.setImageTintList(
            ivSaveFeedbackIcon,
            ColorStateList.valueOf(ContextCompat.getColor(this, accentRes))
        )
    }

    override fun onDestroy() {
        activeTestJob?.cancel()
        connectionTestController.cancelActive()
        super.onDestroy()
    }
}
