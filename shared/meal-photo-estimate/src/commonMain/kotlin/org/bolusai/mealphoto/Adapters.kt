package org.bolusai.mealphoto

import kotlin.io.encoding.Base64

/**
 * The three adapters behind [MealPhotoEstimator] (ADR 0062). They differ only in how they wrap the common prompt,
 * schema and photo, and in how they read the provider's envelope and errors; the answer itself always goes through
 * [EstimateResponse].
 *
 * Request shapes were checked on 2026-12-05 against the providers' current documentation (ADR 0062, «Fuentes»):
 * - Anthropic Messages API: `POST /v1/messages`, headers `x-api-key` and `anthropic-version`, an `image` block with a
 *   base64 source, and structured output through `output_config.format` of type `json_schema`.
 * - OpenAI Chat Completions: `POST /v1/chat/completions`, `Authorization: Bearer`, an `image_url` part with a data URL,
 *   `response_format` of type `json_schema` with `strict: true`, and `max_completion_tokens`.
 */
internal object PhotoLimits {
    /**
     * Largest photo sent, in bytes before base64. Technical: the phone prepares a JPEG far below it, and the bound
     * keeps the encoded request within what the providers accept for one image.
     */
    const val MAX_PHOTO_BYTES = 3_750_000

    /** Output budget of one answer, thinking included. Technical, not clinical. */
    const val MAX_OUTPUT_TOKENS = 16_000

    /** Version of the Anthropic API the request is written for. */
    const val ANTHROPIC_VERSION = "2026-10-21"
}

internal fun checkPhoto(photo: PlatePhoto): EstimateRejection? = when {
    photo.bytes.isEmpty() -> EstimateRejection(EstimateFailure.PHOTO_EMPTY)
    photo.bytes.size > PhotoLimits.MAX_PHOTO_BYTES -> EstimateRejection(EstimateFailure.PHOTO_TOO_LARGE)
    else -> null
}

internal fun base64(photo: PlatePhoto): String = Base64.Default.encode(photo.bytes)

/** What a transport outcome other than an answer means for the user. */
internal fun noAnswer(exchange: PhotoExchange): EstimateRejection? = when (exchange) {
    is PhotoExchange.Answered -> null
    PhotoExchange.TimedOut -> EstimateRejection(EstimateFailure.TIMEOUT)
    is PhotoExchange.Unreachable -> EstimateRejection(EstimateFailure.UNREACHABLE, detail = exchange.cause)
    is PhotoExchange.Refused -> EstimateRejection(exchange.failure)
}

internal fun parseEnvelope(body: String): JsonObject? = try {
    Json.parse(body) as? JsonObject
} catch (_: JsonSyntaxException) {
    null
}

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonString)?.value

private fun rejected(failure: EstimateFailure, status: Int? = null, detail: String? = null) =
    EstimateResult.Rejected(EstimateRejection(failure, status, detail))

/** Claude, through the Anthropic Messages API. */
class AnthropicEstimator(
    private val key: ApiKey,
    private val model: String,
    private val transport: PhotoTransport,
) : MealPhotoEstimator {
    override fun estimate(photo: PlatePhoto): EstimateResult {
        checkPhoto(photo)?.let { return EstimateResult.Rejected(it) }
        val body = jsonObject(
            "model" to jsonString(model),
            "max_tokens" to JsonNumber(PhotoLimits.MAX_OUTPUT_TOKENS.toString()),
            "system" to jsonString(EstimatePrompt.SYSTEM),
            "messages" to jsonArray(jsonObject(
                "role" to jsonString("user"),
                "content" to jsonArray(
                    jsonObject(
                        "type" to jsonString("image"),
                        "source" to jsonObject(
                            "type" to jsonString("base64"),
                            "media_type" to jsonString(photo.mediaType.mime),
                            "data" to jsonString(base64(photo)),
                        ),
                    ),
                    jsonObject("type" to jsonString("text"), "text" to jsonString(EstimatePrompt.user(photo.weightGrams, photo.note, photo.alreadyOnPlate))),
                ),
            )),
            "output_config" to jsonObject(
                "format" to jsonObject("type" to jsonString("json_schema"), "schema" to EstimatePrompt.SCHEMA),
            ),
        )
        val exchange = transport.send(PhotoRequest(ProviderEndpoints.ANTHROPIC_MESSAGES, listOf(
            "content-type" to "application/json",
            "x-api-key" to key.value,
            "anthropic-version" to PhotoLimits.ANTHROPIC_VERSION,
        ), Json.write(body)))
        noAnswer(exchange)?.let { return EstimateResult.Rejected(it) }
        val answer = exchange as PhotoExchange.Answered
        if (answer.status != 200) return rejected(status(answer.status), answer.status, errorType(answer.body))
        val envelope = parseEnvelope(answer.body) ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200)
        when (envelope.string("stop_reason")) {
            "refusal" -> return rejected(EstimateFailure.REFUSED, 200)
            "max_tokens" -> return rejected(EstimateFailure.TRUNCATED, 200)
        }
        val content = envelope["content"] as? JsonArray ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200, "content")
        // Thinking blocks carry no answer; only text blocks do.
        val texts = content.items.filterIsInstance<JsonObject>().filter { it.string("type") == "text" }
        if (texts.isEmpty()) return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200, "no_text")
        val text = texts.joinToString("") { it.string("text") ?: "" }
        return EstimateResponse.read(text,
            EstimateProvenance(EstimateProvider.ANTHROPIC, model, envelope.string("model"), EstimatePrompt.VERSION))
            .weighed(photo)
    }

    private fun errorType(body: String): String? =
        ((parseEnvelope(body)?.get("error") as? JsonObject)?.string("type"))?.takeIf(::isCode)

    companion object {
        /** Initial, editable text of the model field (owner, 2026-12-05). A technical constant, not a clinical one. */
        const val SUGGESTED_MODEL = "claude-opus-5-5"

        /** Anthropic's documented statuses (error types in brackets). */
        fun status(code: Int): EstimateFailure = when (code) {
            400 -> EstimateFailure.REQUEST_REJECTED // invalid_request_error
            401 -> EstimateFailure.AUTHENTICATION // authentication_error
            402 -> EstimateFailure.QUOTA // billing_error
            403 -> EstimateFailure.FORBIDDEN // permission_error
            404 -> EstimateFailure.MODEL_NOT_FOUND // not_found_error
            413 -> EstimateFailure.REQUEST_TOO_LARGE // request_too_large
            429 -> EstimateFailure.RATE_LIMITED // rate_limit_error
            504 -> EstimateFailure.TIMEOUT // timeout_error
            529, 503 -> EstimateFailure.OVERLOADED // overloaded_error
            in 500..599 -> EstimateFailure.SERVER_ERROR // api_error
            else -> EstimateFailure.UNEXPECTED_STATUS
        }
    }
}

/**
 * The Chat Completions protocol: OpenAI itself, or a compatible server (Ollama, llama.cpp, LM Studio…) at [endpoint].
 * For a compatible server [key] is optional and the output budget is left to the server, whose parameter names vary.
 */
class ChatCompletionsEstimator(
    private val provider: EstimateProvider,
    private val endpoint: ProviderUrl,
    private val key: ApiKey?,
    private val model: String,
    private val transport: PhotoTransport,
) : MealPhotoEstimator {
    init { require(provider != EstimateProvider.ANTHROPIC) { "photo.adapter.wrong_provider" } }

    override fun estimate(photo: PlatePhoto): EstimateResult {
        checkPhoto(photo)?.let { return EstimateResult.Rejected(it) }
        val members = linkedMapOf<String, JsonValue>(
            "model" to jsonString(model),
            "messages" to jsonArray(
                jsonObject("role" to jsonString("system"), "content" to jsonString(EstimatePrompt.SYSTEM)),
                jsonObject(
                    "role" to jsonString("user"),
                    "content" to jsonArray(
                        jsonObject("type" to jsonString("text"), "text" to jsonString(EstimatePrompt.user(photo.weightGrams, photo.note, photo.alreadyOnPlate))),
                        jsonObject(
                            "type" to jsonString("image_url"),
                            "image_url" to jsonObject(
                                "url" to jsonString("data:${photo.mediaType.mime};base64,${base64(photo)}"),
                            ),
                        ),
                    ),
                ),
            ),
            "response_format" to jsonObject(
                "type" to jsonString("json_schema"),
                "json_schema" to jsonObject(
                    "name" to jsonString(EstimatePrompt.SCHEMA_NAME),
                    "strict" to JsonBoolean(true),
                    "schema" to EstimatePrompt.SCHEMA,
                ),
            ),
        )
        if (provider == EstimateProvider.OPENAI) {
            members["max_completion_tokens"] = JsonNumber(PhotoLimits.MAX_OUTPUT_TOKENS.toString())
        }
        val headers = buildList {
            add("content-type" to "application/json")
            key?.let { add("authorization" to "Bearer ${it.value}") }
        }
        val exchange = transport.send(PhotoRequest(endpoint, headers, Json.write(JsonObject(members))))
        noAnswer(exchange)?.let { return EstimateResult.Rejected(it) }
        val answer = exchange as PhotoExchange.Answered
        if (answer.status != 200) {
            val error = parseEnvelope(answer.body)?.get("error") as? JsonObject
            val code = error?.string("code")?.takeIf(::isCode)
            val type = error?.string("type")?.takeIf(::isCode)
            return rejected(status(answer.status, code, type), answer.status, code ?: type)
        }
        val envelope = parseEnvelope(answer.body) ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200)
        val choice = ((envelope["choices"] as? JsonArray)?.items?.firstOrNull() as? JsonObject)
            ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200, "choices")
        val message = choice["message"] as? JsonObject ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200, "message")
        if (message.string("refusal") != null) return rejected(EstimateFailure.REFUSED, 200)
        when (choice.string("finish_reason")) {
            "length" -> return rejected(EstimateFailure.TRUNCATED, 200)
            "content_filter" -> return rejected(EstimateFailure.REFUSED, 200)
        }
        val text = message.string("content") ?: return rejected(EstimateFailure.MALFORMED_ENVELOPE, 200, "content")
        return EstimateResponse.read(text, EstimateProvenance(provider, model, envelope.string("model"), EstimatePrompt.VERSION))
            .weighed(photo)
    }

    companion object {
        /** OpenAI's billing codes of a 429: retrying does not help, the account needs credit or a higher limit. */
        private val QUOTA_CODES = setOf(
            "insufficient_quota", "credit_balance_exhausted", "organization_spend_limit_exceeded",
            "project_spend_limit_exceeded", "api_key_spend_limit_exceeded", "organization_usage_limit_exceeded",
        )

        fun status(code: Int, errorCode: String? = null, errorType: String? = null): EstimateFailure = when (code) {
            400 -> EstimateFailure.REQUEST_REJECTED
            401 -> EstimateFailure.AUTHENTICATION
            402 -> EstimateFailure.QUOTA
            403 -> EstimateFailure.FORBIDDEN
            404 -> EstimateFailure.MODEL_NOT_FOUND
            413 -> EstimateFailure.REQUEST_TOO_LARGE
            429 -> if (errorCode in QUOTA_CODES || errorType in QUOTA_CODES) EstimateFailure.QUOTA else EstimateFailure.RATE_LIMITED
            503 -> EstimateFailure.OVERLOADED
            504 -> EstimateFailure.TIMEOUT
            in 500..599 -> EstimateFailure.SERVER_ERROR
            else -> EstimateFailure.UNEXPECTED_STATUS
        }
    }
}

/** A provider's error code is shown only when it is a plain identifier; any other text could carry part of a key. */
internal fun isCode(text: String): Boolean =
    text.length in 1..64 && text.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' }
