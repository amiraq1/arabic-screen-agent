package com.aledari.arabicscreenagent.core.format

import com.aledari.arabicscreenagent.core.model.AgentAction
import com.aledari.arabicscreenagent.core.model.ScreenSnapshot
import com.aledari.arabicscreenagent.core.model.ScrollDirection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Formats a sanitized screen snapshot into a compact, token-efficient list for LLM planning.
 */
object ScreenSerializer {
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
                if (node.text.isNotBlank()) add("text=\"${node.text}\"")
                if (node.contentDescription.isNotBlank()) add("desc=\"${node.contentDescription}\"")
                if (node.hintText.isNotBlank()) add("hint=\"${node.hintText}\"")
                if (node.viewId.isNotBlank()) add("id=\"${node.viewId}\"")
            }.joinToString(" ")

            "[${node.nodeId}] ${node.className.substringAfterLast('.')} ($flags) $parts"
        }
        return "$header$lines"
    }
}

@Serializable
internal data class RawActionPayload(
    val action: String,
    val packageName: String? = null,
    val nodeId: Int? = null,
    val expectedLabel: String? = null,
    val text: String? = null,
    val submitSearch: Boolean? = null,
    val direction: String? = null,
    val confidence: Double? = null,
    val reason: String? = null,
    val summary: String? = null
)

/**
 * Parses model output strictly into the constrained MVP [AgentAction] hierarchy.
 * Any malformed or unconfident response degrades safely to [AgentAction.AskUser].
 */
object AgentActionParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(rawResponse: String): AgentAction {
        val jsonObject = extractJsonObject(rawResponse)
            ?: return AgentAction.AskUser("تعذر تحليل استجابة نموذج الذكاء الاصطناعي كـ JSON صالح.")

        val payload = runCatching {
            json.decodeFromString(RawActionPayload.serializer(), jsonObject)
        }.getOrElse {
            return AgentAction.AskUser("استجابة النموذج لا تطابق الصيغة المتوقعة؛ يرجى المتابعة يدوياً.")
        }

        val reason = payload.reason?.trim().orEmpty()
        val rawConfidence = payload.confidence
        val confidence = if (rawConfidence == null || rawConfidence.isNaN() || rawConfidence.isInfinite()) {
            0.0
        } else {
            rawConfidence.coerceIn(0.0, 1.0)
        }

        return when (payload.action.trim().lowercase()) {
            "open_app" -> {
                val pkg = payload.packageName?.trim().orEmpty()
                if (pkg.isBlank()) {
                    AgentAction.AskUser("لم يحدد النموذج اسم حزمة التطبيق.")
                } else {
                    AgentAction.OpenApp(packageName = pkg, reason = reason)
                }
            }

            "tap" -> {
                val id = payload.nodeId
                if (id == null || id <= 0) {
                    AgentAction.AskUser("لم يحدد النموذج رقم عنصر صالح للضغط عليه.")
                } else {
                    AgentAction.TapNode(
                        nodeId = id,
                        expectedLabel = payload.expectedLabel?.trim().orEmpty(),
                        confidence = confidence,
                        reason = reason
                    )
                }
            }

            "type_text" -> {
                val id = payload.nodeId
                val text = payload.text?.trim().orEmpty()
                val hasControlChars = text.any { it.isISOControl() }
                if (id == null || id <= 0 || text.isBlank() || hasControlChars || text.length > 120) {
                    AgentAction.AskUser("بيانات الكتابة غير صالحة أو غير مكتملة من النموذج.")
                } else {
                    AgentAction.TypeText(
                        nodeId = id,
                        text = text,
                        submitSearch = payload.submitSearch ?: true,
                        expectedLabel = payload.expectedLabel?.trim().orEmpty(),
                        confidence = confidence,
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
                summary = payload.summary?.trim().orEmpty().ifBlank { reason.ifBlank { "تم تنفيذ المهمة." } }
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
