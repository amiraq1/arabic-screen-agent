package com.aledari.arabicscreenagent.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import com.aledari.arabicscreenagent.R
import com.aledari.arabicscreenagent.runtime.AgentRuntime
import com.aledari.arabicscreenagent.storage.SecureProviderStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Dedicated Android permissions and privacy-control center.
 * Every permission shows its live status, purpose, risks, and an individual request/settings
 * action with an explicit explanation dialog before Android's prompt or Settings screen opens.
 */
class PermissionsActivity : AppCompatActivity() {

    private lateinit var coreContainer: LinearLayout
    private lateinit var optionalContainer: LinearLayout
    private lateinit var protectedContainer: LinearLayout

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (Build.VERSION.SDK_INT >= 33) {
            PermissionPromptPrefs.saveOutcome(
                context = this,
                key = PermissionPromptPrefs.KEY_NOTIFICATIONS,
                granted = granted,
                shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
        }
        renderAllSections()
    }

    private val microphoneLauncher = registerForActivityResult(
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
        renderAllSections()
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        PermissionPromptPrefs.saveOutcome(
            context = this,
            key = PermissionPromptPrefs.KEY_CAMERA,
            granted = granted,
            shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                this,
                Manifest.permission.CAMERA
            )
        )
        renderAllSections()
    }

    private val locationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val fineGranted = isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val rationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) || ActivityCompat.shouldShowRequestPermissionRationale(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        PermissionPromptPrefs.saveOutcome(
            context = this,
            key = PermissionPromptPrefs.KEY_LOCATION,
            granted = fineGranted,
            shouldShowRationale = rationale
        )
        renderAllSections()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permissions)

        UiInsetsHelper.applyEdgeToEdge(
            activity = this,
            appBar = findViewById(R.id.permissionsAppBarLayout),
            scrollView = findViewById(R.id.permissionsScrollView)
        )

        findViewById<MaterialToolbar>(R.id.permissionsToolbar).setNavigationOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnPermissionsBack).setOnClickListener { finish() }

        coreContainer = findViewById(R.id.containerCorePermissions)
        optionalContainer = findViewById(R.id.containerOptionalPermissions)
        protectedContainer = findViewById(R.id.containerProtectedCapabilities)

        lifecycleScope.launch {
            AgentRuntime.serviceConnected.collectLatest {
                renderAllSections()
            }
        }
        renderAllSections()
    }

    override fun onResume() {
        super.onResume()
        renderAllSections()
    }

    private fun renderAllSections() {
        coreContainer.removeAllViews()
        optionalContainer.removeAllViews()
        protectedContainer.removeAllViews()

        renderCoreSection()
        renderOptionalSection()
        renderProtectedSection()
    }

    private fun renderCoreSection() {
        // 1. AccessibilityService
        val a11yConnected = AgentRuntime.serviceConnected.value
        addPermissionCard(
            parent = coreContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_accessibility,
                iconTintRes = if (a11yConnected) R.color.status_success_accent else R.color.status_warning_accent,
                title = PermissionCatalog.accessibilitySpec.titleArabic,
                meta = PermissionCatalog.accessibilitySpec.androidPermissionLabel,
                badgeText = if (a11yConnected) "مفعّلة" else "غير مفعّلة",
                badgeBgRes = if (a11yConnected) R.color.status_success_container else R.color.status_warning_container,
                badgeFgRes = if (a11yConnected) R.color.status_on_success_container else R.color.status_on_warning_container,
                statusLine = if (a11yConnected) {
                    "الحالة: مفعّلة ومتصلة وتقرأ نصوص الشاشة داخل خرائط Google فقط."
                } else {
                    "الحالة: غير مفعّلة — تتطلب موافقتك اليدوية في إعدادات الوصول."
                },
                details = "${PermissionCatalog.accessibilitySpec.explanationArabic}\n${PermissionCatalog.accessibilitySpec.currentUsageGuaranteeArabic}",
                primaryLabel = "إعدادات الوصول",
                onPrimaryClick = {
                    showPreActionDialog(PermissionCatalog.accessibilitySpec) {
                        UiHelpers.openAccessibilitySettings(this)
                    }
                },
                secondaryLabel = "معلومات التطبيق (HyperOS)",
                onSecondaryClick = {
                    showPreSettingNoteDialog(
                        title = "فتح معلومات التطبيق",
                        message = "تحتاج في Android 16 وHyperOS إلى هذه الصفحة إذا ظهر «إعداد مقيد» لتفعيل «السماح بالإعدادات المقيدة» من قائمة (⋮)، أو لتمكين «النوافذ المنبثقة أثناء التشغيل في الخلفية»."
                    ) {
                        UiHelpers.openAppDetailsSettings(this)
                    }
                }
            )
        )

        // 2. POST_NOTIFICATIONS
        val notifGranted = Build.VERSION.SDK_INT < 33 || isPermissionGranted(Manifest.permission.POST_NOTIFICATIONS)
        val notifRationale = Build.VERSION.SDK_INT >= 33 &&
            ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.POST_NOTIFICATIONS)
        val notifState = PermissionStatusResolver.resolveRuntimeState(
            sdkInt = Build.VERSION.SDK_INT,
            minRequiredSdk = 33,
            isGranted = notifGranted,
            shouldShowRationale = notifRationale,
            record = loadRecord(KEY_NOTIFICATIONS)
        )
        addRuntimePermissionCard(
            parent = coreContainer,
            iconRes = R.drawable.ic_notifications,
            spec = PermissionCatalog.notificationsSpec,
            state = notifState,
            askButtonLabel = "طلب إذن الإشعارات",
            retryButtonLabel = "إعادة طلب الإشعارات",
            onRequestSystemPrompt = {
                if (Build.VERSION.SDK_INT >= 33) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )

        // 3. INTERNET + Local Lock Policy
        val providerCfg = SecureProviderStore(this).load()
        val internetPolicy = PermissionStatusResolver.resolveInternetSummary(
            kind = providerCfg.kind,
            externalScreenSharingApproved = providerCfg.externalScreenSharingApproved
        )
        addPermissionCard(
            parent = coreContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_public,
                iconTintRes = if (internetPolicy.isActiveExternal) R.color.status_warning_accent else R.color.status_info_accent,
                title = "الوصول للإنترنت (INTERNET)",
                meta = "INTERNET • صلاحية تثبيت + تحكم برمجي من التطبيق",
                badgeText = internetPolicy.badgeText,
                badgeBgRes = if (internetPolicy.isActiveExternal) R.color.status_warning_container else R.color.status_info_container,
                badgeFgRes = if (internetPolicy.isActiveExternal) R.color.status_on_warning_container else R.color.status_on_info_container,
                statusLine = internetPolicy.statusText,
                details = "في الوضع المحلي لا تخرج أي حزمة شبكة من التطبيق. عند تفعيل مزود خارجي اختيارياً، ترسل نصوص الخرائط وأمرك تلقائياً دون مراجعة قبل كل خطوة مع بقاء الحظر على تطبيقنا والشاشات الحساسة، ويمكنك إلغاء الموافقة وإيقاف الإرسال في أي وقت.",
                primaryLabel = "مراجعة أو تعطيل الإرسال في الإعدادات",
                onPrimaryClick = {
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            )
        )

        // 4. Foreground Service (specialUse)
        addPermissionCard(
            parent = coreContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_info,
                iconTintRes = R.color.status_info_accent,
                title = "الخدمة الأمامية المؤقتة (specialUse)",
                meta = "FOREGROUND_SERVICE و FOREGROUND_SERVICE_SPECIAL_USE • وقت التثبيت",
                badgeText = "نشطة أثناء المهام فقط",
                badgeBgRes = R.color.status_info_container,
                badgeFgRes = R.color.status_on_info_container,
                statusLine = "الحالة: مهيأة وفق متطلبات Android 14–16 وتعمل فقط عند بدئك لمهمة ثم تتوقف تلقائياً.",
                details = "تمنع النظام من إيقاف تنفيذ المهمة فجأة وتوفر إشعاراً وزر إيقاف فوري، دون أن تبقى شغالة في الخلفية بعد انتهاء المهمة.",
                primaryLabel = null,
                onPrimaryClick = null
            )
        )
    }

    private fun renderOptionalSection() {
        // 5. Microphone (RECORD_AUDIO)
        val micGranted = isPermissionGranted(Manifest.permission.RECORD_AUDIO)
        val micRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECORD_AUDIO)
        val micState = PermissionStatusResolver.resolveRuntimeState(
            sdkInt = Build.VERSION.SDK_INT,
            minRequiredSdk = 23,
            isGranted = micGranted,
            shouldShowRationale = micRationale,
            record = loadRecord(KEY_MICROPHONE)
        )
        addRuntimePermissionCard(
            parent = optionalContainer,
            iconRes = R.drawable.ic_mic,
            spec = PermissionCatalog.microphoneSpec,
            state = micState,
            askButtonLabel = "طلب إذن المايكروفون",
            retryButtonLabel = "إعادة طلب المايكروفون",
            onRequestSystemPrompt = {
                microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        )

        // 6. Location (Coarse & Fine together per Android 12–16 rules)
        val coarseGranted = isPermissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val fineGranted = isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarseRationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val fineRationale = ActivityCompat.shouldShowRequestPermissionRationale(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        val locRecord = loadRecord(KEY_LOCATION)
        val locState = PermissionStatusResolver.resolveLocationState(
            coarseGranted = coarseGranted,
            fineGranted = fineGranted,
            shouldShowCoarseRationale = coarseRationale,
            shouldShowFineRationale = fineRationale,
            record = locRecord
        )
        val canPromptFineUpgrade = !((locRecord.sawRationale && !fineRationale) || locRecord.deniedWithoutRationaleCount >= 2)
        if (locState == RuntimePermissionState.GRANTED_APPROXIMATE_ONLY) {
            addPermissionCard(
                parent = optionalContainer,
                spec = CardRenderSpec(
                    iconRes = R.drawable.ic_location,
                    iconTintRes = R.color.status_info_accent,
                    title = PermissionCatalog.locationSpec.titleArabic,
                    meta = PermissionCatalog.locationSpec.androidPermissionLabel,
                    badgeText = "تقريبي فقط",
                    badgeBgRes = R.color.status_info_container,
                    badgeFgRes = R.color.status_on_info_container,
                    statusLine = "الحالة: ممنوح بشكل تقريبي فقط (احترمنا اختيارك؛ ولا يقرأ التطبيق موقعك حالياً).",
                    details = "${PermissionCatalog.locationSpec.explanationArabic}\n${PermissionCatalog.locationSpec.currentUsageGuaranteeArabic}",
                    primaryLabel = if (canPromptFineUpgrade) "طلب الترقية للدقيق (اختياري)" else "الإعدادات للترقية للدقيق",
                    onPrimaryClick = {
                        if (canPromptFineUpgrade) {
                            showPreActionDialog(PermissionCatalog.locationSpec) {
                                locationLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            }
                        } else {
                            openAppSettingsWithNote("مراجعة إذن الموقع", "يمكنك التبديل بين التقريبي والدقيق أو السحب من إعدادات التطبيق.")
                        }
                    },
                    secondaryLabel = "إعدادات التطبيق",
                    onSecondaryClick = {
                        openAppSettingsWithNote("إدارة إذن الموقع", "يمكنك إبقاء الموقع تقريبياً أو سحبه بالكامل من إعدادات التطبيق.")
                    }
                )
            )
        } else {
            addRuntimePermissionCard(
                parent = optionalContainer,
                iconRes = R.drawable.ic_location,
                spec = PermissionCatalog.locationSpec,
                state = locState,
                askButtonLabel = "طلب إذن الموقع",
                retryButtonLabel = "إعادة طلب الموقع",
                grantedDetailSuffix = "ممنوحة (موقع دقيق وتقريبي) — ولا يقرأ التطبيق موقعك حالياً.",
                onRequestSystemPrompt = {
                    locationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            )
        }

        // 7. Camera (CAMERA)
        val camGranted = isPermissionGranted(Manifest.permission.CAMERA)
        val camRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.CAMERA)
        val camState = PermissionStatusResolver.resolveRuntimeState(
            sdkInt = Build.VERSION.SDK_INT,
            minRequiredSdk = 23,
            isGranted = camGranted,
            shouldShowRationale = camRationale,
            record = loadRecord(KEY_CAMERA)
        )
        addRuntimePermissionCard(
            parent = optionalContainer,
            iconRes = R.drawable.ic_camera,
            spec = PermissionCatalog.cameraSpec,
            state = camState,
            askButtonLabel = "طلب إذن الكاميرا",
            retryButtonLabel = "إعادة طلب الكاميرا",
            onRequestSystemPrompt = {
                cameraLauncher.launch(Manifest.permission.CAMERA)
            }
        )

        // 8. Battery optimization exemption (HyperOS / Doze)
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = powerManager.isIgnoringBatteryOptimizations(packageName)
        addPermissionCard(
            parent = optionalContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_battery,
                iconTintRes = if (ignoringBattery) R.color.status_success_accent else R.color.status_neutral_accent,
                title = PermissionCatalog.batteryOptimizationSpec.titleArabic,
                meta = PermissionCatalog.batteryOptimizationSpec.androidPermissionLabel,
                badgeText = if (ignoringBattery) "مستثنى" else "الوضع القياسي",
                badgeBgRes = if (ignoringBattery) R.color.status_success_container else R.color.status_neutral_container,
                badgeFgRes = if (ignoringBattery) R.color.status_on_success_container else R.color.status_on_neutral_container,
                statusLine = if (ignoringBattery) {
                    "الحالة: التطبيق مستثنى من تحسين البطارية (يعمل باستقرار)."
                } else {
                    "الحالة: خاضع لتحسين البطارية الافتراضي (يمكن طلب الاستثناء إذا أردت)."
                },
                details = "${PermissionCatalog.batteryOptimizationSpec.explanationArabic}\n${PermissionCatalog.batteryOptimizationSpec.currentUsageGuaranteeArabic}",
                primaryLabel = if (ignoringBattery) "مراجعة إعدادات التطبيق" else "طلب استثناء البطارية",
                onPrimaryClick = {
                    if (ignoringBattery) {
                        openAppSettingsWithNote(
                            title = "إدارة استثناء البطارية",
                            message = "يمكنك إعادة التطبيق إلى الوضع المقيد بالبطارية من صفحة «البطارية» داخل معلومات التطبيق."
                        )
                    } else {
                        showPreActionDialog(PermissionCatalog.batteryOptimizationSpec) {
                            launchBatteryExemptionPrompt()
                        }
                    }
                }
            )
        )
    }

    private fun renderProtectedSection() {
        addPermissionCard(
            parent = protectedContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_lock,
                iconTintRes = R.color.status_neutral_accent,
                title = "تصوير الشاشة وMediaProjection",
                meta = "canTakeScreenshot=\"false\" • بدون صلاحية تصوير",
                badgeText = "معطّلة للحماية",
                badgeBgRes = R.color.status_neutral_container,
                badgeFgRes = R.color.status_on_neutral_container,
                statusLine = "الحالة: معطّلة عمداً — القراءة نصية من شجرة الواجهة فقط.",
                details = "يحافظ التطبيق على تعطيل تصوير الشاشة وعدم تجاوز FLAG_SECURE، ومعاملة حالة حماية نوافذ التطبيقات الأخرى كغير معروفة من النظام.",
                primaryLabel = null,
                onPrimaryClick = null
            )
        )

        addPermissionCard(
            parent = protectedContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_lock,
                iconTintRes = R.color.status_neutral_accent,
                title = "الرسائل والمكالمات وجهات الاتصال والنوافذ الإضافية",
                meta = "SEND_SMS • CALL_PHONE • READ_CONTACTS • SYSTEM_ALERT_WINDOW • QUERY_ALL_PACKAGES",
                badgeText = "غير مضافة",
                badgeBgRes = R.color.status_neutral_container,
                badgeFgRes = R.color.status_on_neutral_container,
                statusLine = "الحالة: غير مصرح بها في التطبيق ومحظورة سلوكياً.",
                details = "يبقي حارس الأمان (SafetyGuard) حظر الدفع والحذف وإرسال الرسائل والمكالمات والخروج من خرائط Google فعالاً في كل الأوضاع.",
                primaryLabel = null,
                onPrimaryClick = null
            )
        )

        addPermissionCard(
            parent = protectedContainer,
            spec = CardRenderSpec(
                iconRes = R.drawable.ic_lock,
                iconTintRes = R.color.status_neutral_accent,
                title = "صلاحيات النظام والروت المحظورة",
                meta = "INJECT_EVENTS • WRITE_SECURE_SETTINGS • CAPTURE_SECURE_VIDEO_OUTPUT",
                badgeText = "غير متاحة نظامياً",
                badgeBgRes = R.color.status_neutral_container,
                badgeFgRes = R.color.status_on_neutral_container,
                statusLine = "الحالة: محصورة بتوقيع نظام Android/المصنّع ولا تتاح لتطبيق عادي.",
                details = "لا يستخدم التطبيق أي روت أو التفاف لتجاوز حماية Android 16؛ تفعيل الخدمة أو الصلاحيات يبقى بقرارك اليدوي المباشر.",
                primaryLabel = null,
                onPrimaryClick = null
            )
        )
    }

    private fun addRuntimePermissionCard(
        parent: LinearLayout,
        @DrawableRes iconRes: Int,
        spec: PermissionRationaleSpec,
        state: RuntimePermissionState,
        askButtonLabel: String,
        retryButtonLabel: String,
        grantedDetailSuffix: String = "ممنوحة (يمكنك سحبها في أي وقت من إعدادات التطبيق).",
        onRequestSystemPrompt: () -> Unit
    ) {
        val badgeText: String
        @ColorRes val badgeBg: Int
        @ColorRes val badgeFg: Int
        @ColorRes val iconTint: Int
        val statusLine: String
        val primaryLabel: String?
        val primaryClick: (() -> Unit)?

        when (state) {
            RuntimePermissionState.NOT_REQUIRED_ON_OS -> {
                badgeText = "غير مطلوبة"
                badgeBg = R.color.status_info_container
                badgeFg = R.color.status_on_info_container
                iconTint = R.color.status_info_accent
                statusLine = "الحالة: متاحة تلقائياً في إصدار أندرويد لديك قبل Android 13."
                primaryLabel = null
                primaryClick = null
            }
            RuntimePermissionState.GRANTED -> {
                badgeText = "ممنوحة"
                badgeBg = R.color.status_success_container
                badgeFg = R.color.status_on_success_container
                iconTint = R.color.status_success_accent
                statusLine = "الحالة: $grantedDetailSuffix"
                primaryLabel = "مراجعة أو سحب من الإعدادات"
                primaryClick = {
                    openAppSettingsWithNote(
                        title = "إدارة صلاحية ${spec.titleArabic}",
                        message = "في Android يمكنك سحب أي صلاحية ممنوحة متى شئت من صفحة «الأذونات» داخل إعدادات التطبيق."
                    )
                }
            }
            RuntimePermissionState.GRANTED_APPROXIMATE_ONLY -> {
                badgeText = "تقريبي فقط"
                badgeBg = R.color.status_info_container
                badgeFg = R.color.status_on_info_container
                iconTint = R.color.status_info_accent
                statusLine = "الحالة: ممنوحة بشكل تقريبي فقط."
                primaryLabel = "مراجعة في الإعدادات"
                primaryClick = {
                    openAppSettingsWithNote("إدارة الصلاحية", "يمكنك تعديلها أو سحبها من إعدادات التطبيق.")
                }
            }
            RuntimePermissionState.NOT_REQUESTED -> {
                badgeText = "لم تُطلب بعد"
                badgeBg = R.color.status_neutral_container
                badgeFg = R.color.status_on_neutral_container
                iconTint = R.color.status_neutral_accent
                statusLine = "الحالة: معطّلة حالياً ولم تُطلب منك بعد — القرار لك وحدك."
                primaryLabel = askButtonLabel
                primaryClick = {
                    showPreActionDialog(spec, onRequestSystemPrompt)
                }
            }
            RuntimePermissionState.DENIED_CAN_RETRY -> {
                badgeText = "مرفوضة"
                badgeBg = R.color.status_warning_container
                badgeFg = R.color.status_on_warning_container
                iconTint = R.color.status_warning_accent
                statusLine = "الحالة: رفضتَ هذه الصلاحية ونحترم قرارك. لا تُستخدم هذه الميزة، ويمكنك إعادة الطلب إذا غيرت رأيك."
                primaryLabel = retryButtonLabel
                primaryClick = {
                    showPreActionDialog(spec, onRequestSystemPrompt)
                }
            }
            RuntimePermissionState.DENIED_PERMANENTLY -> {
                badgeText = "مرفوضة نهائياً"
                badgeBg = R.color.md_theme_errorContainer
                badgeFg = R.color.md_theme_onErrorContainer
                iconTint = R.color.stop_button_bg
                statusLine = "الحالة: مرفوضة مع إيقاف السؤال المتكرر من أندرويد. نحترم رفضك، وإذا رغبت لاحقاً بتغييرها افتح «الأذونات» في إعدادات التطبيق."
                primaryLabel = "فتح إعدادات التطبيق"
                primaryClick = {
                    openAppSettingsWithNote(
                        title = "تعديل ${spec.titleArabic} يدوياً",
                        message = "بما أنك اخترت عدم السماح سابقاً، يمنع أندرويد إظهار نافذة الطلب مرة أخرى. إذا غيرت رأيك، افتح «الأذونات» داخل إعدادات التطبيق."
                    )
                }
            }
        }

        addPermissionCard(
            parent = parent,
            spec = CardRenderSpec(
                iconRes = iconRes,
                iconTintRes = iconTint,
                title = spec.titleArabic,
                meta = spec.androidPermissionLabel,
                badgeText = badgeText,
                badgeBgRes = badgeBg,
                badgeFgRes = badgeFg,
                statusLine = statusLine,
                details = "${spec.explanationArabic}\n${spec.currentUsageGuaranteeArabic}",
                primaryLabel = primaryLabel,
                onPrimaryClick = primaryClick
            )
        )
    }

    private fun addPermissionCard(parent: LinearLayout, spec: CardRenderSpec) {
        val cardView = LayoutInflater.from(this).inflate(R.layout.item_permission_card, parent, false)
        val ivIcon = cardView.findViewById<ImageView>(R.id.ivPermIcon)
        val tvTitle = cardView.findViewById<TextView>(R.id.tvPermTitle)
        val tvMeta = cardView.findViewById<TextView>(R.id.tvPermMeta)
        val tvBadge = cardView.findViewById<TextView>(R.id.tvPermBadge)
        val tvStatus = cardView.findViewById<TextView>(R.id.tvPermStatus)
        val tvDetails = cardView.findViewById<TextView>(R.id.tvPermDetails)
        val actionsRow = cardView.findViewById<LinearLayout>(R.id.layoutPermActions)
        val btnPrimary = cardView.findViewById<MaterialButton>(R.id.btnPermPrimary)
        val btnSecondary = cardView.findViewById<MaterialButton>(R.id.btnPermSecondary)

        ivIcon.setImageResource(spec.iconRes)
        ImageViewCompat.setImageTintList(
            ivIcon,
            ColorStateList.valueOf(ContextCompat.getColor(this, spec.iconTintRes))
        )
        tvTitle.text = spec.title
        tvMeta.text = spec.meta
        UiHelpers.styleBadge(this, tvBadge, spec.badgeText, spec.badgeBgRes, spec.badgeFgRes)
        tvStatus.text = spec.statusLine
        tvDetails.text = spec.details

        val hasPrimary = !spec.primaryLabel.isNullOrBlank() && spec.onPrimaryClick != null
        val hasSecondary = !spec.secondaryLabel.isNullOrBlank() && spec.onSecondaryClick != null
        if (!hasPrimary && !hasSecondary) {
            actionsRow.visibility = View.GONE
        } else {
            actionsRow.visibility = View.VISIBLE
            if (hasPrimary) {
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = spec.primaryLabel
                btnPrimary.setOnClickListener { spec.onPrimaryClick?.invoke() }
            } else {
                btnPrimary.visibility = View.GONE
            }
            if (hasSecondary) {
                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = spec.secondaryLabel
                btnSecondary.setOnClickListener { spec.onSecondaryClick?.invoke() }
            } else {
                btnSecondary.visibility = View.GONE
            }
        }
        parent.addView(cardView)
    }

    private fun showPreActionDialog(spec: PermissionRationaleSpec, onContinue: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle("شرح قبل طلب: ${spec.titleArabic}")
            .setMessage(spec.buildPrePromptDialogMessage())
            .setPositiveButton("متابعة لنظام أندرويد") { _, _ -> onContinue() }
            .setNegativeButton("إلغاء (الإبقاء كما هو)", null)
            .show()
    }

    private fun showPreSettingNoteDialog(title: String, message: String, onContinue: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("فتح الإعدادات") { _, _ -> onContinue() }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openAppSettingsWithNote(title: String, message: String) {
        showPreSettingNoteDialog(title, message) {
            UiHelpers.openAppDetailsSettings(this)
        }
    }

    private fun launchBatteryExemptionPrompt() {
        val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching {
            startActivity(directIntent)
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                UiHelpers.openAppDetailsSettings(this)
            }
        }
    }

    private fun isPermissionGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun loadRecord(key: String): RuntimePermissionRecord =
        PermissionPromptPrefs.load(this, key)

    private data class CardRenderSpec(
        @DrawableRes val iconRes: Int,
        @ColorRes val iconTintRes: Int,
        val title: String,
        val meta: String,
        val badgeText: String,
        @ColorRes val badgeBgRes: Int,
        @ColorRes val badgeFgRes: Int,
        val statusLine: String,
        val details: String,
        val primaryLabel: String?,
        val onPrimaryClick: (() -> Unit)?,
        val secondaryLabel: String? = null,
        val onSecondaryClick: (() -> Unit)? = null
    )

    companion object {
        private const val KEY_NOTIFICATIONS = PermissionPromptPrefs.KEY_NOTIFICATIONS
        private const val KEY_MICROPHONE = PermissionPromptPrefs.KEY_MICROPHONE
        private const val KEY_CAMERA = PermissionPromptPrefs.KEY_CAMERA
        private const val KEY_LOCATION = PermissionPromptPrefs.KEY_LOCATION
    }
}
