package com.aledari.arabicscreenagent.core.format

import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.ScrollDirection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Formats a sanitized screen snapshot into a compact, token-efficient list for LLM planning.
 */
object ScreenSerializer {
    private val SAFE_NODE_CLASS_NAMES = setOf(
        "View", "TextView", "EditText", "Button", "ImageButton", "ImageView", "CheckBox",
        "RadioButton", "Switch", "Spinner", "SeekBar", "ProgressBar", "ScrollView",
        "HorizontalScrollView", "RecyclerView", "AutoCompleteTextView", "SearchView",
        "LinearLayout", "FrameLayout", "RelativeLayout"
    )

    fun formatForPrompt(snapshot: ScreenSnapshot, maxNodes: Int = 60): String {
        val header = buildString {
            appendLine("active_package: ${snapshot.activePackage}")
            appendLine("visible_nodes: ${snapshot.nodes.size}")
        }
        val lines = snapshot.nodes.take(maxNodes).joinToString("\n") { node ->
            val flags = buildList {
                if (node.isClickable) add("clickable")
                if (node.isEditable) add("editable")
                if (node.isScrollable) add("scrollable")
                if (node.isFocused) add("focused")
            }.joinToString(",")

            val parts = buildList {
                if (node.text.isNotBlank()) add("text=\"${escapePromptField(node.text)}\"")
                if (node.contentDescription.isNotBlank()) add("desc=\"${escapePromptField(node.contentDescription)}\"")
                if (node.hintText.isNotBlank()) add("hint=\"${escapePromptField(node.hintText)}\"")
                if (node.viewId.isNotBlank()) add("id=\"${escapePromptField(node.viewId)}\"")
            }.joinToString(" ")

            "[${node.nodeId}] ${safeNodeClassName(node.className)} ($flags) $parts"
        }
        return "$header$lines"
    }

    private fun safeNodeClassName(raw: String): String {
        val simpleName = raw.substringAfterLast('.')
        return simpleName.takeIf { it in SAFE_NODE_CLASS_NAMES } ?: "View"
    }

    private fun escapePromptField(raw: String): String {
        val cleaned = com.aledari.arabicscreenagent.core.safety.OutboundTextRedactor.stripInvisibleAndBidi(raw)
        return buildString(cleaned.length) {
            for (ch in cleaned) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
        }
    }
}

@Serializable
internal data class RawActionPayload(
    val action: String,
    val packageName: String? = null,
    val nodeId: JsonElement? = null,
    val expectedLabel: String? = null,
    val text: String? = null,
    val submitSearch: Boolean? = null,
    val direction: String? = null,
    val confidence: JsonElement? = null,
    val reason: String? = null,
    val summary: String? = null
)

/**
 * Parses model output strictly into the constrained MVP [AgentAction] hierarchy.
 * Any malformed or unconfident response degrades safely to [AgentAction.AskUser].
 */
object AgentActionParser {
    private const val MAX_RAW_RESPONSE_CHARS = 16_384
    private const val MAX_PACKAGE_LEN = 160
    private const val MAX_LABEL_LEN = 160
    private const val MAX_REASON_LEN = 300
    private const val MAX_NODE_ID = 10_000

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun extractNodeId(element: JsonElement?): Int? {
        if (element == null) return null
        if (element is JsonPrimitive) {
            if (element.isString) return null
            return element.intOrNull
        }
        return null
    }

    fun parse(
        rawResponse: String,
        snapshot: ScreenSnapshot? = null,
        screenText: String? = null
    ): AgentAction {
        if (rawResponse.length > MAX_RAW_RESPONSE_CHARS) {
            return AgentAction.AskUser("استجابة النموذج تتجاوز الحد الأقصى المسموح؛ تم الرفض حفاظاً على السلامة.")
        }
        val jsonObject = extractJsonObject(rawResponse)
            ?: return AgentAction.AskUser("تعذر تحليل استجابة نموذج الذكاء الاصطناعي كـ JSON صالح.")

        val payload = runCatching {
            json.decodeFromString(RawActionPayload.serializer(), jsonObject)
        }.getOrElse {
            return AgentAction.AskUser("استجابة النموذج لا تطابق الصيغة المتوقعة؛ يرجى المتابعة يدوياً.")
        }

        val reason = payload.reason?.trim().orEmpty().take(MAX_REASON_LEN)
        val actionName = payload.action.trim().lowercase()
        val confidence = (payload.confidence as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.doubleOrNull
            ?.takeIf {
                it.isFinite() && it in 0.0..1.0
            }
        if (actionName == "tap" || actionName == "type_text") {
            if (confidence == null) {
                return AgentAction.AskUser("الثقة في الإجراء غير موجودة أو غير صالحة؛ تم رفض التنفيذ حفاظاً على السلامة.")
            }
            if (payload.nodeId != null && extractNodeId(payload.nodeId) == null) {
                return AgentAction.AskUser("معرّف العنصر غير رقمي؛ تم رفض الإجراء حفاظاً على السلامة.")
            }
        }

        return when (actionName) {
            "open_app" -> {
                val pkg = payload.packageName?.trim().orEmpty()
                if (pkg.isBlank() || pkg.length > MAX_PACKAGE_LEN) {
                    AgentAction.AskUser("لم يحدد النموذج اسم حزمة تطبيق صالحاً.")
                } else {
                    AgentAction.OpenApp(packageName = pkg, reason = reason)
                }
            }

            "tap" -> {
                val id = extractNodeId(payload.nodeId)
                if (id == null || id <= 0 || id > MAX_NODE_ID) {
                    AgentAction.AskUser("لم يحدد النموذج رقم عنصر صالح للضغط عليه (missing_node_id).")
                } else {
                    val label = payload.expectedLabel?.trim().orEmpty().take(MAX_LABEL_LEN).ifBlank {
                        snapshot?.findNode(id)?.bestLabel().orEmpty()
                    }
                    AgentAction.TapNode(
                        nodeId = id,
                        expectedLabel = label,
                        confidence = confidence ?: return AgentAction.AskUser("الثقة في الإجراء غير صالحة؛ تم رفض التنفيذ حفاظاً على السلامة."),
                        reason = reason
                    )
                }
            }

            "type_text" -> {
                val parsedId = extractNodeId(payload.nodeId)
                val targetId = parsedId ?: run {
                    if (snapshot != null) {
                        val editables = snapshot.nodes.filter { it.isEditable }
                        val focused = editables.firstOrNull { it.isFocused }
                        focused?.nodeId ?: if (editables.size == 1) editables.first().nodeId else null
                    } else if (screenText != null) {
                        val editableLines = screenText.lines().filter { it.contains("editable") }
                        val focusedLine = editableLines.firstOrNull { it.contains("focused") }
                            ?: if (editableLines.size == 1) editableLines.first() else null
                        focusedLine?.let { line ->
                            Regex("""^\[(\d+)\]""").find(line.trim())?.groupValues?.get(1)?.toIntOrNull()
                        }
                    } else {
                        null
                    }
                }

                val text = payload.text.orEmpty()
                val hasInvalidControlChars = text.any { ch ->
                    ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t'
                }

                if (targetId == null || targetId <= 0 || targetId > MAX_NODE_ID) {
                    AgentAction.AskUser("بيانات الكتابة غير صالحة: لم يحدد النموذج حقل الكتابة (missing_node_id).")
                } else if (text.isBlank()) {
                    AgentAction.AskUser("بيانات الكتابة غير صالحة: النص فارغ (empty_text).")
                } else if (text.length > 1_000) {
                    AgentAction.AskUser("بيانات الكتابة غير صالحة: النص يتجاوز الحد الأقصى 1000 حرف (too_long).")
                } else if (hasInvalidControlChars) {
                    AgentAction.AskUser("بيانات الكتابة غير صالحة: يحتوي النص على محارف غير مسموحة (invalid_control_chars).")
                } else {
                    val label = payload.expectedLabel?.trim().orEmpty().take(MAX_LABEL_LEN).ifBlank {
                        snapshot?.findNode(targetId)?.bestLabel().orEmpty()
                    }
                    AgentAction.TypeText(
                        nodeId = targetId,
                        text = text,
                        submitSearch = payload.submitSearch ?: false,
                        expectedLabel = label,
                        confidence = confidence ?: return AgentAction.AskUser("الثقة في الإجراء غير صالحة؛ تم رفض التنفيذ حفاظاً على السلامة."),
                        reason = reason
                    )
                }
            }

            "scroll" -> {
                val dir = when (payload.direction?.trim()?.lowercase()) {
                    "up" -> ScrollDirection.UP
                    "down", null, "" -> ScrollDirection.DOWN
                    else -> return AgentAction.AskUser("اتجاه التمرير المقترح من النموذج غير معروف.")
                }
                AgentAction.Scroll(direction = dir, reason = reason)
            }

            "back" -> AgentAction.NavigateBack(reason = reason)

            "ask_user" -> AgentAction.AskUser(
                reason = reason.ifBlank { "النموذج غير متأكد من الخطوة التالية." }
            )

            "done" -> AgentAction.Done(
                summary = payload.summary?.trim().orEmpty().take(MAX_REASON_LEN).ifBlank {
                    reason.ifBlank { "تم تنفيذ المهمة." }
                }
            )

            "fail" -> AgentAction.Fail(
                reason = reason.ifBlank { "تعذر إكمال المهمة." }
            )

            else -> AgentAction.AskUser("طلب النموذج إجراءً غير مدعوم في هذه النسخة: ${payload.action}")
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until trimmed.length) {
            val c = trimmed[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        val candidate = trimmed.substring(start, i + 1)
                        val trailing = trimmed.substring(i + 1).trim()
                        // Reject multiple trailing JSON objects from an untrusted response
                        if (trailing.contains('{') && trailing.contains('}')) {
                            return null
                        }
                        return candidate
                    }
                }
            }
        }
        return null
    }
}
