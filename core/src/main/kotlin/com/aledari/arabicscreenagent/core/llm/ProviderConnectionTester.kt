package com.aledari.arabicscreenagent.core.llm

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

data class ConnectionTestRequest(
    val kind: ProviderKind,
    val baseUrl: String,
    val modelId: String,
    val apiKey: String
)

sealed class ConnectionTestOutcome {
    abstract val latencyMs: Long
    abstract val summaryArabic: String

    /** HTTPS connection succeeded and the provider returned a valid model response. */
    data class Connected(
        val statusCode: Int,
        val modelEcho: String,
        override val latencyMs: Long,
        override val summaryArabic: String
    ) : ConnectionTestOutcome()

    /** HTTPS endpoint was reached, but the provider rejected the request or returned an HTTP/API error. */
    data class RequestRejected(
        val statusCode: Int,
        override val latencyMs: Long,
        override val summaryArabic: String
    ) : ConnectionTestOutcome()

    /** Local validation failed before any network call was attempted. */
    data class InvalidInput(
        val baseUrlError: String? = null,
        val modelIdError: String? = null,
        val apiKeyError: String? = null,
        override val latencyMs: Long = 0L,
        override val summaryArabic: String
    ) : ConnectionTestOutcome()

    /** Network, DNS, TLS, or 15-second timeout error prevented receiving a valid HTTP response. */
    data class NetworkFailed(
        override val latencyMs: Long,
        override val summaryArabic: String
    ) : ConnectionTestOutcome()
}

/**
 * Runs an explicit, user-triggered external connectivity probe with a fixed short payload,
 * strict 15-second timeout, zero screen/task/log content, and zero modification to user consent.
 */
class ProviderConnectionTester(
    private val transport: HttpTransport = JavaHttpTransport(DEFAULT_TIMEOUT_MS),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun cancel() {
        transport.cancelActive()
    }

    suspend fun testConnection(request: ConnectionTestRequest): ConnectionTestOutcome {
        if (request.kind == ProviderKind.LOCAL_DRY_RUN) {
            return ConnectionTestOutcome.InvalidInput(
                summaryArabic = "الوضع المحلي التجريبي يعمل بدون اتصال خارجي؛ اختر مزوداً خارجياً لاختبار الاتصال."
            )
        }

        val effectiveRawUrl = if (request.kind == ProviderKind.OPENROUTER &&
            ProviderDefaults.trimEdges(request.baseUrl).isEmpty()
        ) {
            ProviderDefaults.OPENROUTER_BASE_URL
        } else {
            request.baseUrl
        }

        val (cleanModel, modelErr) = ProviderDefaults.validateModelId(request.modelId)
        val (cleanKey, keyErr) = ProviderDefaults.validateApiKey(request.apiKey)
        val endpointResolution = ProviderDefaults.resolveEndpoint(
            kind = request.kind,
            rawBaseUrl = effectiveRawUrl,
            rawModelId = cleanModel
        )
        val urlErr = endpointResolution.errorArabic

        if (urlErr != null || modelErr != null || keyErr != null) {
            return ConnectionTestOutcome.InvalidInput(
                baseUrlError = urlErr,
                modelIdError = modelErr,
                apiKeyError = keyErr,
                summaryArabic = listOfNotNull(urlErr, modelErr, keyErr).first()
            )
        }

        val label = providerLabel(request.kind)
        val headers = when (request.kind) {
            ProviderKind.OPENROUTER -> mapOf(
                "Authorization" to "Bearer $cleanKey",
                "X-Title" to "Arabic Screen Agent"
            )
            ProviderKind.OPENAI_COMPATIBLE -> mapOf(
                "Authorization" to "Bearer $cleanKey"
            )
            ProviderKind.GEMINI_REST -> mapOf(
                "x-goog-api-key" to cleanKey
            )
            ProviderKind.LOCAL_DRY_RUN -> emptyMap()
        }

        val probeBody = buildFixedProbeBody(request.kind, cleanModel)
        val startedMs = clockMs()
        val responseResult = executeJsonPostWithTimeout(
            transport = transport,
            ioDispatcher = ioDispatcher,
            endpoint = endpointResolution.endpointUrl,
            headers = headers,
            jsonBody = json.encodeToString(JsonObject.serializer(), probeBody),
            readTimeoutMs = DEFAULT_TIMEOUT_MS
        )
        val elapsedMs = (clockMs() - startedMs).coerceAtLeast(0L)

        val response = responseResult.getOrElse { err ->
            return ConnectionTestOutcome.NetworkFailed(
                latencyMs = elapsedMs,
                summaryArabic = AiHttpErrorMapper.formatTransportErrorArabic(err, label)
            )
        }

        if (response.statusCode !in 200..299) {
            return ConnectionTestOutcome.RequestRejected(
                statusCode = response.statusCode,
                latencyMs = elapsedMs,
                summaryArabic = AiHttpErrorMapper.formatHttpErrorArabic(response.statusCode, label)
            )
        }

        val parsedRoot = runCatching {
            json.parseToJsonElement(response.body) as? JsonObject
        }.getOrNull()
        if (parsedRoot == null) {
            return ConnectionTestOutcome.RequestRejected(
                statusCode = response.statusCode,
                latencyMs = elapsedMs,
                summaryArabic = "وصل الاتصال إلى $label (HTTP ${response.statusCode}) لكن الاستجابة لا تطابق صيغة JSON المتوقعة؛ تحقق من مسار عنوان الخادم أو توافق البوابة."
            )
        }

        if (parsedRoot.containsKey("error") && parsedRoot["error"] != null) {
            return ConnectionTestOutcome.RequestRejected(
                statusCode = response.statusCode,
                latencyMs = elapsedMs,
                summaryArabic = "وصل الاتصال إلى $label (HTTP ${response.statusCode}) لكن الخادم أعاد رفضاً ضمن الاستجابة؛ تحقق من معرّف النموذج أو الرصيد أو الصلاحيات."
            )
        }

        val hasExpectedEnvelope = when (request.kind) {
            ProviderKind.OPENROUTER,
            ProviderKind.OPENAI_COMPATIBLE -> parsedRoot["choices"] is JsonArray
            ProviderKind.GEMINI_REST -> parsedRoot["candidates"] is JsonArray
            ProviderKind.LOCAL_DRY_RUN -> false
        }
        if (!hasExpectedEnvelope) {
            return ConnectionTestOutcome.RequestRejected(
                statusCode = response.statusCode,
                latencyMs = elapsedMs,
                summaryArabic = "استجاب الخادم لدى $label (HTTP ${response.statusCode}) بصيغة لا تطابق استجابة النموذج المتوقعة؛ تحقق من عنوان الخادم (/chat/completions)."
            )
        }

        val modelEcho = runCatching {
            parsedRoot["model"]?.jsonPrimitive?.content?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && !ProviderDefaults.containsControlOrWhitespace(it) }
            ?: cleanModel

        return ConnectionTestOutcome.Connected(
            statusCode = response.statusCode,
            modelEcho = modelEcho.take(80),
            latencyMs = elapsedMs,
            summaryArabic = "نجح الاتصال بـ $label واستجاب النموذج (${modelEcho.take(60)}) خلال ${formatDurationMs(elapsedMs)}."
        )
    }

    private fun buildFixedProbeBody(kind: ProviderKind, modelId: String): JsonObject = when (kind) {
        ProviderKind.OPENROUTER,
        ProviderKind.OPENAI_COMPATIBLE -> buildJsonObject {
            put("model", JsonPrimitive(modelId))
            put(
                "messages",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive(FIXED_PROBE_TEXT))
                        }
                    )
                )
            )
            put("max_tokens", JsonPrimitive(16))
            put("temperature", JsonPrimitive(0))
        }

        ProviderKind.GEMINI_REST -> buildJsonObject {
            put(
                "contents",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put(
                                "parts",
                                JsonArray(listOf(buildJsonObject { put("text", JsonPrimitive(FIXED_PROBE_TEXT)) }))
                            )
                        }
                    )
                )
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("maxOutputTokens", JsonPrimitive(16))
                    put("temperature", JsonPrimitive(0))
                }
            )
        }

        ProviderKind.LOCAL_DRY_RUN -> buildJsonObject {}
    }

    private fun providerLabel(kind: ProviderKind): String = when (kind) {
        ProviderKind.OPENROUTER -> "OpenRouter"
        ProviderKind.OPENAI_COMPATIBLE -> "OpenAI-Compatible"
        ProviderKind.GEMINI_REST -> "Gemini REST"
        ProviderKind.LOCAL_DRY_RUN -> "الوضع المحلي"
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000
        const val FIXED_PROBE_TEXT = "ping"

        fun formatDurationMs(latencyMs: Long): String =
            String.format(Locale.US, "%d مللي ثانية", latencyMs.coerceAtLeast(0L))
    }
}
