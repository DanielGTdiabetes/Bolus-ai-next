package org.bolusai.mealphoto

/** Synthetic answers and a recording transport. No value here comes from a real meal, account or provider. */
internal object Fixtures {
    const val KEY_TEXT = "sk-synthetic-key-0000-TAIL"
    val KEY = ApiKey(KEY_TEXT)
    val PHOTO = PlatePhoto(byteArrayOf(-1, -40, -1, -32, 1, 2, 3, 4), ImageMediaType.JPEG)

    /** A valid answer whose size reference is the insulin pen. */
    val PEN_ANSWER = """
        {"foods":[
          {"name":"Arroz blanco","quantity":"1 plato hondo","carbs_g":52.5,"fiber_g":null,"fat_g":2,"protein_g":5.25},
          {"name":"Pollo a la plancha","quantity":"1 filete","carbs_g":0,"fiber_g":0,"fat_g":null,"protein_g":null}
        ],
        "reference":{"type":"insulin_pen","confidence":"medium","pen_fully_visible":true}}
    """.trimIndent()

    /** A valid answer that declares no size reference. */
    val NO_REFERENCE_ANSWER = """
        {"foods":[{"name":"Manzana","quantity":"1 pieza mediana","carbs_g":18,"fiber_g":3.5,"fat_g":null,"protein_g":null}],
         "reference":{"type":"none","confidence":null,"pen_fully_visible":null}}
    """.trimIndent()

    fun anthropicEnvelope(text: String, stopReason: String = "end_turn", model: String = "claude-opus-5-5"): String =
        Json.write(jsonObject(
            "id" to jsonString("msg_synthetic"),
            "type" to jsonString("message"),
            "role" to jsonString("assistant"),
            "model" to jsonString(model),
            "content" to jsonArray(
                jsonObject("type" to jsonString("thinking"), "thinking" to jsonString(""), "signature" to jsonString("x")),
                jsonObject("type" to jsonString("text"), "text" to jsonString(text)),
            ),
            "stop_reason" to jsonString(stopReason),
        ))

    fun chatEnvelope(content: String?, finishReason: String = "stop", refusal: String? = null,
                     model: String = "synthetic-model"): String = Json.write(jsonObject(
        "id" to jsonString("chatcmpl-synthetic"),
        "object" to jsonString("chat.completion"),
        "model" to jsonString(model),
        "choices" to jsonArray(jsonObject(
            "index" to JsonNumber("0"),
            "message" to jsonObject(
                "role" to jsonString("assistant"),
                "content" to (content?.let(::jsonString) ?: JsonNull),
                "refusal" to (refusal?.let(::jsonString) ?: JsonNull),
            ),
            "finish_reason" to jsonString(finishReason),
        )),
    ))

    /** An error body as both providers write it, with a message that repeats part of the key, as OpenAI's 401 does. */
    fun errorBody(type: String, code: String? = null): String = Json.write(jsonObject(
        "type" to jsonString("error"),
        "error" to JsonObject(linkedMapOf<String, JsonValue>(
            "type" to jsonString(type),
            "message" to jsonString("Incorrect API key provided: ${KEY_TEXT.take(6)}***${KEY_TEXT.takeLast(4)}"),
        ).apply { code?.let { put("code", jsonString(it)) } }),
    ))
}

internal class RecordingTransport(private val answer: (PhotoRequest) -> PhotoExchange) : PhotoTransport {
    val requests = mutableListOf<PhotoRequest>()

    override fun send(request: PhotoRequest): PhotoExchange {
        requests += request
        return answer(request)
    }

    companion object {
        fun answering(status: Int, body: String) = RecordingTransport { PhotoExchange.Answered(status, body) }
    }
}

internal fun EstimateResult.accepted(): MealPhotoEstimate =
    (this as? EstimateResult.Accepted)?.estimate ?: error("expected an estimate, got $this")

internal fun EstimateResult.rejection(): EstimateRejection =
    (this as? EstimateResult.Rejected)?.rejection ?: error("expected a rejection, got $this")
