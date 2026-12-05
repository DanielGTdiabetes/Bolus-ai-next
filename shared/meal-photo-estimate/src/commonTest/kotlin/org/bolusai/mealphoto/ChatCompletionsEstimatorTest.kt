package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The OpenAI and OpenAI-compatible adapter against synthetic answers (ADR 0062). No test reaches a server. */
class ChatCompletionsEstimatorTest {
    private val localBase = ProviderUrl("http", "mini-pc.lan", 11434, "/v1/chat/completions")

    private fun openAi(transport: PhotoTransport) =
        ChatCompletionsEstimator(EstimateProvider.OPENAI, ProviderEndpoints.OPENAI_CHAT, Fixtures.KEY, "gpt-synthetic", transport)

    private fun compatible(transport: PhotoTransport, key: ApiKey? = null) =
        ChatCompletionsEstimator(EstimateProvider.OPENAI_COMPATIBLE, localBase, key, "llava-synthetic", transport)

    @Test fun theOpenAiRequestUsesTheSamePromptAndAStrictJsonSchema() {
        val transport = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.PEN_ANSWER))
        openAi(transport).estimate(Fixtures.PHOTO).accepted()

        val request = transport.requests.single()
        assertEquals(ProviderUrl("https", "api.openai.com", 443, "/v1/chat/completions"), request.url)
        assertEquals(listOf("content-type" to "application/json", "authorization" to "Bearer ${Fixtures.KEY_TEXT}"), request.headers)
        val body = Json.parse(request.body) as JsonObject
        val messages = (body["messages"] as JsonArray).items.map { it as JsonObject }
        assertEquals(JsonString(EstimatePrompt.SYSTEM), messages[0]["content"])
        val parts = (messages[1]["content"] as JsonArray).items.map { it as JsonObject }
        assertEquals(JsonString(EstimatePrompt.USER), parts[0]["text"])
        val url = ((parts[1]["image_url"] as JsonObject)["url"] as JsonString).value
        assertTrue(url.startsWith("data:image/jpeg;base64,"))
        val format = body["response_format"] as JsonObject
        assertEquals(JsonString("json_schema"), format["type"])
        val schema = format["json_schema"] as JsonObject
        assertEquals(JsonString(EstimatePrompt.SCHEMA_NAME), schema["name"])
        assertEquals(JsonBoolean(true), schema["strict"])
        assertEquals(EstimatePrompt.SCHEMA, schema["schema"])
        assertEquals(JsonNumber("16000"), body["max_completion_tokens"])
        assertNull(body["max_tokens"], "deprecated in favour of max_completion_tokens")
    }

    @Test fun aCompatibleServerGetsTheSameMessagesAtItsOwnAddressWithoutKeyOrOutputBudget() {
        val transport = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.NO_REFERENCE_ANSWER, model = "llava"))
        val estimate = compatible(transport).estimate(Fixtures.PHOTO).accepted()

        val request = transport.requests.single()
        assertEquals(localBase, request.url)
        assertEquals(listOf("content-type" to "application/json"), request.headers)
        val body = Json.parse(request.body) as JsonObject
        assertNull(body["max_completion_tokens"])
        assertEquals(EstimateProvenance(EstimateProvider.OPENAI_COMPATIBLE, "llava-synthetic", "llava", EstimatePrompt.VERSION),
            estimate.provenance)
        assertEquals(ReferenceKind.NONE, estimate.reference.kind)
        val keyed = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.PEN_ANSWER))
        compatible(keyed, Fixtures.KEY).estimate(Fixtures.PHOTO).accepted()
        assertEquals("authorization" to "Bearer ${Fixtures.KEY_TEXT}", keyed.requests.single().headers.last())
    }

    @Test fun bothAdaptersSendExactlyTheSamePromptAsAnthropic() {
        val anthropic = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        AnthropicEstimator(Fixtures.KEY, "m", anthropic).estimate(Fixtures.PHOTO)
        val chat = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.PEN_ANSWER))
        openAi(chat).estimate(Fixtures.PHOTO)
        val local = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.PEN_ANSWER))
        compatible(local).estimate(Fixtures.PHOTO)

        val systems = listOf(
            (Json.parse(anthropic.requests.single().body) as JsonObject)["system"],
            ((Json.parse(chat.requests.single().body) as JsonObject)["messages"] as JsonArray).items[0].let { (it as JsonObject)["content"] },
            ((Json.parse(local.requests.single().body) as JsonObject)["messages"] as JsonArray).items[0].let { (it as JsonObject)["content"] },
        )
        assertEquals(1, systems.toSet().size)
        assertTrue((systems.first() as JsonString).value.contains(EstimatePrompt.PEN_REFERENCE))
    }

    @Test fun quotaAndRateLimitAreDistinguishedOnA429() {
        assertEquals(EstimateFailure.QUOTA, openAi(RecordingTransport.answering(429,
            Fixtures.errorBody("insufficient_quota", "insufficient_quota"))).estimate(Fixtures.PHOTO).rejection().failure)
        assertEquals(EstimateFailure.QUOTA, openAi(RecordingTransport.answering(429,
            Fixtures.errorBody("billing", "credit_balance_exhausted"))).estimate(Fixtures.PHOTO).rejection().failure)
        val limited = openAi(RecordingTransport.answering(429, Fixtures.errorBody("requests", "rate_limit_exceeded")))
            .estimate(Fixtures.PHOTO).rejection()
        assertEquals(EstimateRejection(EstimateFailure.RATE_LIMITED, 429, "rate_limit_exceeded"), limited)
    }

    @Test fun otherStatusesKeepTheirCauseAndNeverTheProviderMessage() {
        mapOf(401 to EstimateFailure.AUTHENTICATION, 403 to EstimateFailure.FORBIDDEN, 404 to EstimateFailure.MODEL_NOT_FOUND,
            400 to EstimateFailure.REQUEST_REJECTED, 500 to EstimateFailure.SERVER_ERROR, 503 to EstimateFailure.OVERLOADED)
            .forEach { (status, failure) ->
                val rejection = openAi(RecordingTransport.answering(status, Fixtures.errorBody("invalid_request_error")))
                    .estimate(Fixtures.PHOTO).rejection()
                assertEquals(failure, rejection.failure, "status $status")
                assertKeyAbsent(rejection.toString())
            }
        // An error code that is not a plain identifier is dropped rather than shown.
        val odd = openAi(RecordingTransport.answering(401, Fixtures.errorBody("x", "Incorrect key ${Fixtures.KEY_TEXT}")))
            .estimate(Fixtures.PHOTO).rejection()
        assertEquals("x", odd.detail)
        assertKeyAbsent(odd.toString())
    }

    @Test fun refusalTruncationAndBrokenAnswersReachNoDraft() {
        fun failure(envelope: String) = openAi(RecordingTransport.answering(200, envelope)).estimate(Fixtures.PHOTO).rejection().failure
        assertEquals(EstimateFailure.REFUSED, failure(Fixtures.chatEnvelope(null, refusal = "No puedo ayudar con eso.")))
        assertEquals(EstimateFailure.REFUSED, failure(Fixtures.chatEnvelope("", finishReason = "content_filter")))
        assertEquals(EstimateFailure.TRUNCATED, failure(Fixtures.chatEnvelope("{\"foods\":[", finishReason = "length")))
        assertEquals(EstimateFailure.MALFORMED_ENVELOPE, failure(Fixtures.chatEnvelope(null)))
        assertEquals(EstimateFailure.MALFORMED_ENVELOPE, failure("""{"choices":[]}"""))
        assertEquals(EstimateFailure.NOT_JSON, failure(Fixtures.chatEnvelope("```json\n${Fixtures.PEN_ANSWER}\n```")))
        assertEquals(EstimateFailure.SCHEMA, failure(Fixtures.chatEnvelope("""{"foods":[{"name":"Pan","carbs_g":10}]}""")))
    }

    @Test fun aLocalServerThatIsNotRunningIsUnreachableAndAColdOneTimesOut() {
        assertEquals(EstimateRejection(EstimateFailure.UNREACHABLE, detail = "connection_refused"),
            compatible(RecordingTransport { PhotoExchange.Unreachable("connection_refused") }).estimate(Fixtures.PHOTO).rejection())
        assertEquals(EstimateFailure.TIMEOUT,
            compatible(RecordingTransport { PhotoExchange.TimedOut }).estimate(Fixtures.PHOTO).rejection().failure)
        assertEquals(EstimateFailure.ADDRESS_NOT_LOCAL, compatible(RecordingTransport {
            PhotoExchange.Refused(EstimateFailure.ADDRESS_NOT_LOCAL) }).estimate(Fixtures.PHOTO).rejection().failure)
    }
}
