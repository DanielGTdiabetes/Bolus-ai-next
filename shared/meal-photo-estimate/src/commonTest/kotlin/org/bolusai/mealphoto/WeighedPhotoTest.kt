package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** ADR 0075: a weight given by the scale goes with the photo, in bolus_ai's words, to every provider alike. */
class WeighedPhotoTest {
    private val weighed = Fixtures.PHOTO.weighing(162)

    @Test fun theWeightIsAddedToTheUserTextInLegacysWords() {
        assertEquals(EstimatePrompt.USER, EstimatePrompt.user(null))
        val text = EstimatePrompt.user(162)
        assertTrue(text.startsWith(EstimatePrompt.USER + " I am adding a SPECIFIC ingredient or items to a plate. "))
        assertTrue(text.contains("The NET weight of the NEW item(s) I am adding is exactly 162 grams. "))
        assertTrue(text.contains(" Ignore other items on the plate that might be visible in the background. "))
        assertTrue(text.contains("Focus on identifying the food item(s) corresponding to this 162g portion. "))
        assertTrue(text.endsWith("distribute the total weight proportionally among them based on their visual size."))
        assertEquals("meal-photo-prompt-v2", EstimatePrompt.VERSION)
    }

    @Test fun bothAdaptersSendTheSameWeighedText() {
        val anthropic = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        AnthropicEstimator(Fixtures.KEY, "claude-opus-5-5", anthropic).estimate(weighed).accepted()
        val content = (((Json.parse(anthropic.requests.single().body) as JsonObject)["messages"] as JsonArray)
            .items.single() as JsonObject)["content"] as JsonArray
        assertEquals(JsonString(EstimatePrompt.user(162)), (content.items[1] as JsonObject)["text"])

        val chat = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.PEN_ANSWER))
        ChatCompletionsEstimator(EstimateProvider.OPENAI, ProviderEndpoints.OPENAI_CHAT, Fixtures.KEY, "gpt-synthetic", chat)
            .estimate(weighed).accepted()
        val messages = ((Json.parse(chat.requests.single().body) as JsonObject)["messages"] as JsonArray).items
        val parts = ((messages[1] as JsonObject)["content"] as JsonArray).items
        assertEquals(JsonString(EstimatePrompt.user(162)), (parts[0] as JsonObject)["text"])
    }

    @Test fun aWeighedEstimateHasTheScaleAsItsReferenceAsInLegacy() {
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.NO_REFERENCE_ANSWER))
        val estimator = AnthropicEstimator(Fixtures.KEY, "claude-opus-5-5", transport)
        assertEquals(ReferenceKind.NONE, estimator.estimate(Fixtures.PHOTO).accepted().reference.kind)
        val reference = estimator.estimate(weighed).accepted().reference
        assertEquals(ReferenceKind.SCALE, reference.kind)
        assertEquals(ReferenceConfidence.HIGH, reference.confidence)
    }

    @Test fun aRejectionStaysARejectionAndAWeightIsNeverZero() {
        val rejected = AnthropicEstimator(Fixtures.KEY, "m", RecordingTransport.answering(200, "not json")).estimate(weighed)
        assertEquals(EstimateFailure.MALFORMED_ENVELOPE, rejected.rejection().failure)
        assertFailsWith<IllegalArgumentException> { Fixtures.PHOTO.weighing(0) }
        assertEquals(null, Fixtures.PHOTO.weighing(null).weightGrams)
    }
}
