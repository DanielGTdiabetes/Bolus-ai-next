package org.bolusai.mealphoto

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Claude adapter against synthetic answers (ADR 0062). No test reaches Anthropic. */
class AnthropicEstimatorTest {
    private fun estimator(transport: PhotoTransport) = AnthropicEstimator(Fixtures.KEY, "claude-opus-5-5", transport)

    @Test fun theRequestCarriesThePhotoThePromptAndTheSchemaToTheMessagesEndpoint() {
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        estimator(transport).estimate(Fixtures.PHOTO).accepted()

        val request = transport.requests.single()
        assertEquals(ProviderUrl("https", "api.anthropic.com", 443, "/v1/messages"), request.url)
        assertEquals(listOf("content-type" to "application/json", "x-api-key" to Fixtures.KEY_TEXT,
            "anthropic-version" to "2026-10-21"), request.headers)
        val body = Json.parse(request.body) as JsonObject
        assertEquals(JsonString("claude-opus-5-5"), body["model"])
        assertEquals(JsonString(EstimatePrompt.SYSTEM), body["system"])
        val content = ((body["messages"] as JsonArray).items.single() as JsonObject)["content"] as JsonArray
        val image = content.items[0] as JsonObject
        assertEquals(JsonString("image"), image["type"])
        val source = image["source"] as JsonObject
        assertEquals(JsonString("base64"), source["type"])
        assertEquals(JsonString("image/jpeg"), source["media_type"])
        assertTrue(Base64.Default.decode((source["data"] as JsonString).value).contentEquals(Fixtures.PHOTO.bytes))
        assertEquals(JsonString(EstimatePrompt.USER), (content.items[1] as JsonObject)["text"])
        val format = (body["output_config"] as JsonObject)["format"] as JsonObject
        assertEquals(JsonString("json_schema"), format["type"])
        assertEquals(EstimatePrompt.SCHEMA, format["schema"])
        assertNull(body["temperature"], "sampling parameters are rejected by current models")
        assertNull(body["thinking"])
    }

    @Test fun aValidAnswerWithThePenBecomesAnEstimateWithItsProvenance() {
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        val estimate = estimator(transport).estimate(Fixtures.PHOTO).accepted()

        assertEquals(ReferenceKind.INSULIN_PEN, estimate.reference.kind)
        assertEquals(true, estimate.reference.penFullyVisible)
        assertEquals(EstimateProvenance(EstimateProvider.ANTHROPIC, "claude-opus-5-5", "claude-opus-5-5",
            EstimatePrompt.VERSION), estimate.provenance)
    }

    @Test fun aValidAnswerWithoutReferenceSaysNone() {
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.NO_REFERENCE_ANSWER))
        assertEquals(ReferenceKind.NONE, estimator(transport).estimate(Fixtures.PHOTO).accepted().reference.kind)
    }

    @Test fun eachHttpErrorHasItsOwnCause() {
        mapOf(
            401 to (Fixtures.errorBody("authentication_error") to EstimateFailure.AUTHENTICATION),
            403 to (Fixtures.errorBody("permission_error") to EstimateFailure.FORBIDDEN),
            402 to (Fixtures.errorBody("billing_error") to EstimateFailure.QUOTA),
            404 to (Fixtures.errorBody("not_found_error") to EstimateFailure.MODEL_NOT_FOUND),
            400 to (Fixtures.errorBody("invalid_request_error") to EstimateFailure.REQUEST_REJECTED),
            413 to (Fixtures.errorBody("request_too_large") to EstimateFailure.REQUEST_TOO_LARGE),
            429 to (Fixtures.errorBody("rate_limit_error") to EstimateFailure.RATE_LIMITED),
            500 to (Fixtures.errorBody("api_error") to EstimateFailure.SERVER_ERROR),
            504 to (Fixtures.errorBody("timeout_error") to EstimateFailure.TIMEOUT),
            529 to (Fixtures.errorBody("overloaded_error") to EstimateFailure.OVERLOADED),
            418 to ("<html>teapot</html>" to EstimateFailure.UNEXPECTED_STATUS),
        ).forEach { (status, case) ->
            val (body, failure) = case
            val rejection = estimator(RecordingTransport.answering(status, body)).estimate(Fixtures.PHOTO).rejection()
            assertEquals(failure, rejection.failure, "status $status")
            assertEquals(status, rejection.httpStatus)
            assertKeyAbsent(rejection.toString())
        }
        assertEquals("overloaded_error",
            estimator(RecordingTransport.answering(529, Fixtures.errorBody("overloaded_error"))).estimate(Fixtures.PHOTO).rejection().detail)
    }

    @Test fun noAnswerIsATimeoutOrAnUnreachableProviderNotAGenericOffline() {
        assertEquals(EstimateFailure.TIMEOUT,
            estimator(RecordingTransport { PhotoExchange.TimedOut }).estimate(Fixtures.PHOTO).rejection().failure)
        val unreachable = estimator(RecordingTransport { PhotoExchange.Unreachable("dns") }).estimate(Fixtures.PHOTO).rejection()
        assertEquals(EstimateRejection(EstimateFailure.UNREACHABLE, detail = "dns"), unreachable)
    }

    @Test fun refusalAndTruncationAreTheirOwnCauses() {
        assertEquals(EstimateFailure.REFUSED, estimator(RecordingTransport.answering(200,
            Fixtures.anthropicEnvelope("", stopReason = "refusal"))).estimate(Fixtures.PHOTO).rejection().failure)
        assertEquals(EstimateFailure.TRUNCATED, estimator(RecordingTransport.answering(200,
            Fixtures.anthropicEnvelope("{\"foods\":[", stopReason = "max_tokens"))).estimate(Fixtures.PHOTO).rejection().failure)
    }

    @Test fun anAnswerOutsideTheSchemaOrWithTextAroundTheJsonReachesNoDraft() {
        fun answer(text: String) = estimator(RecordingTransport.answering(200, Fixtures.anthropicEnvelope(text)))
            .estimate(Fixtures.PHOTO).rejection().failure
        assertEquals(EstimateFailure.NOT_JSON, answer("Claro. " + Fixtures.PEN_ANSWER))
        assertEquals(EstimateFailure.SCHEMA, answer("""{"items":[{"name":"Arroz","carbs_g":50}]}"""))
        assertEquals(EstimateFailure.MALFORMED_ENVELOPE,
            estimator(RecordingTransport.answering(200, "not json")).estimate(Fixtures.PHOTO).rejection().failure)
        assertEquals(EstimateFailure.MALFORMED_ENVELOPE,
            estimator(RecordingTransport.answering(200, """{"content":[],"stop_reason":"end_turn"}""")).estimate(Fixtures.PHOTO).rejection().failure)
    }

    @Test fun anEmptyOrOversizedPhotoIsNeverSent() {
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        assertEquals(EstimateFailure.PHOTO_EMPTY,
            estimator(transport).estimate(PlatePhoto(ByteArray(0), ImageMediaType.JPEG)).rejection().failure)
        assertEquals(EstimateFailure.PHOTO_TOO_LARGE, estimator(transport)
            .estimate(PlatePhoto(ByteArray(PhotoLimits.MAX_PHOTO_BYTES + 1), ImageMediaType.JPEG)).rejection().failure)
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun theKeyNeverAppearsInTextsOfTheRequestOrResult() {
        val transport = RecordingTransport.answering(401, Fixtures.errorBody("authentication_error"))
        val result = estimator(transport).estimate(Fixtures.PHOTO)
        assertKeyAbsent(result.toString())
        assertKeyAbsent(transport.requests.single().toString())
        assertKeyAbsent(Fixtures.KEY.toString())
        assertFalse(Fixtures.PHOTO.toString().contains("-1"))
    }
}

internal fun assertKeyAbsent(text: String) {
    assertFalse(text.contains(Fixtures.KEY_TEXT), "key in: $text")
    assertFalse(text.contains(Fixtures.KEY_TEXT.takeLast(4)), "end of the key in: $text")
    assertFalse(text.contains(Fixtures.KEY_TEXT.take(6)), "start of the key in: $text")
}
