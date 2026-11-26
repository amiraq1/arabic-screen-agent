# مساعد الشاشة الشخصي (Arabic Screen Agent — MVP)

مشروع أندرويد شخصي مستقل بلغة Kotlin يعمل بدون روت عبر `AccessibilityService`، محصور في نسخته الأولية باختبار البحث عن صيدلية في خرائط Google مع ضوابط أمان صارمة.

## البنية

- `:core`: نواة المنطق النقية (`SafetyGuard`، `ScreenSerializer`، `AgentActionParser`، `AiProvider` القابل للتبديل، `AgentLoopEngine`) + اختبارات JUnit.
- `:app`: تطبيق أندرويد (`AgentAccessibilityService` بدون التقاط صور شاشة، شريط إيقاف فوري عائم، خدمة أمامية لإشعار الإيقاف، تخزين مشفّر عبر `AndroidKeyStore`، وواجهات عربية RTL).

## الضوابط الأمنية

1. القراءة النصية لعناصر الواجهة فقط (`android:canTakeScreenshot="false"`).
2. زر إيقاف فوري عائم + زر إيقاف في الإشعار + زر إيقاف داخل التطبيق.
3. عزل حزم التطبيقات: مسموح فقط بتطبيقنا و`com.google.android.apps.maps` في النسخة الأولية.
4. فحص هيكلي متعدد الطبقات (حقول كلمات المرور، `isAccessibilityDataSensitive`، `inputType` السري، حدود العناصر، عتبة اليقين، كشف الحلقات المتكررة).
5. حظر إرسال محتوى الشاشة خارجياً افتراضياً (`externalScreenSharingApproved = false`) حتى يوافق المستخدم صراحةً.
