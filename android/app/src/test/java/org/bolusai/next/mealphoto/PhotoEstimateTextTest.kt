package org.bolusai.next.mealphoto

import org.bolusai.mealphoto.EstimateFailure
import org.bolusai.mealphoto.EstimateProvenance
import org.bolusai.mealphoto.EstimateProvider
import org.bolusai.mealphoto.EstimateRejection
import org.bolusai.mealphoto.EstimatedFood
import org.bolusai.mealphoto.Grams
import org.bolusai.mealphoto.MealPhotoEstimate
import org.bolusai.mealphoto.PhotoSettings
import org.bolusai.mealphoto.PhotoSettingsForm
import org.bolusai.mealphoto.PhotoSetup
import org.bolusai.mealphoto.PhotoSetups
import org.bolusai.mealphoto.ReferenceConfidence
import org.bolusai.mealphoto.ReferenceKind
import org.bolusai.mealphoto.SizeReference
import org.bolusai.mealphoto.VolatilePhotoSettingsStore
import org.bolusai.mealphoto.PhotoSettingsRead
import org.bolusai.next.ui.PhotoEstimateText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR 0062: every state of Escanear and of Ajustes → IA / Visión says its real cause; no text shows a key. */
class PhotoEstimateTextTest {
    private val key = "sk-synthetic-text-test-WXYZ"

    private fun estimate(reference: SizeReference, foods: List<EstimatedFood> = listOf(
        EstimatedFood("Arroz", "1 taza", Grams.Known("45.5"), Grams.Unknown, Grams.Known("1"), Grams.Unknown),
        EstimatedFood("Pan", "", Grams.Known("20"), Grams.Known("2"), Grams.Unknown, Grams.Unknown),
    )) = MealPhotoEstimate(foods, reference,
        EstimateProvenance(EstimateProvider.ANTHROPIC, "claude-opus-5-5", "claude-opus-5-5-answer", "meal-photo-prompt-v1"))

    @Test fun everyFailureHasItsOwnTextWithItsStableCode() {
        val texts = EstimateFailure.entries.map { failure ->
            PhotoEstimateText.cause(EstimateRejection(failure, 429, "insufficient_quota")).also {
                assertTrue(it, it.contains(failure.code))
                assertTrue(it, it.contains("HTTP 429"))
                assertFalse("no generic «sin conexión» for $failure", it.contains("sin conexión"))
            }
        }
        assertEquals(texts.size, texts.map { it.substringBefore(" (") }.toSet().size)
        assertTrue(PhotoEstimateText.rejected(EstimateRejection(EstimateFailure.AUTHENTICATION, 401))
            .contains("la foto se ha borrado"))
    }

    @Test fun eachCameraFailureSaysItsCauseWithItsCodeAndOffersTheGalleryWhenTheCameraCannotBeUsed() {
        val codes = listOf(org.bolusai.next.ui.PhotoEstimateModel.CAMERA_PERMISSION_DENIED,
            org.bolusai.next.mealphoto.PlateCamera.UNAVAILABLE, org.bolusai.next.mealphoto.PlateCamera.CAPTURE_FAILED)
        val texts = codes.map { code -> PhotoEstimateText.notice(code).also { assertTrue(it, it.contains("($code)")) } }
        assertEquals(codes.size, texts.toSet().size)
        assertTrue(texts[0].contains("galería") && texts[1].contains("galería"))
    }

    @Test fun theAnswerShowsTotalReferenceAndFoodsWithUnknownAsSinDato() {
        val pen = estimate(SizeReference(ReferenceKind.INSULIN_PEN, ReferenceConfidence.LOW, false))
        assertEquals("Hidratos estimados: 65,5 g en 2 alimentos", PhotoEstimateText.total(pen))
        assertEquals("Referencia de tamaño: pluma de insulina (confianza baja, pluma no entera a la vista)",
            PhotoEstimateText.reference(pen))
        assertEquals("Arroz · 1 taza\nHidratos 45,5 g · fibra sin dato · grasa 1 g · proteína sin dato",
            PhotoEstimateText.food(pen.foods[0]))
        assertEquals("Referencia de tamaño: ninguna", PhotoEstimateText.reference(estimate(SizeReference(ReferenceKind.NONE, null, null))))
        assertEquals("Referencia de tamaño: el modelo no lo indica", PhotoEstimateText.reference(estimate(SizeReference.Unknown)))
    }

    @Test fun anthropicIsPreselectedWithItsModelAndIsUnusableUntilAKeyIsWritten() {
        val form = PhotoSettingsForm(PhotoSettings())
        assertEquals(EstimateProvider.ANTHROPIC, form.selected)
        assertEquals("claude-opus-5-5", form.fields(EstimateProvider.ANTHROPIC).model)
        assertTrue(PhotoEstimateText.modelHelp(EstimateProvider.ANTHROPIC).contains("claude-opus-5-5"))
        val readiness = PhotoEstimateText.readiness(PhotoSetups.check(form.preview()))
        assertTrue(readiness, readiness.contains("falta la clave de API") && readiness.contains("photo.config.no_key"))
        form.setNewKey(EstimateProvider.ANTHROPIC, key)
        assertEquals("Con estos valores se puede enviar: Proveedor: Anthropic · modelo claude-opus-5-5.",
            PhotoEstimateText.readiness(PhotoSetups.check(form.preview())))
        assertEquals("", PhotoSettingsForm(PhotoSettings()).fields(EstimateProvider.OPENAI).model)
    }

    @Test fun aSavedKeyIsShownOnlyAsSavedWithItsLastFourAndNeverInAnyText() {
        val store = VolatilePhotoSettingsStore()
        val form = PhotoSettingsForm(PhotoSettings())
        form.setNewKey(EstimateProvider.ANTHROPIC, key)
        form.select(EstimateProvider.OPENAI)
        form.setModel(EstimateProvider.OPENAI, "synthetic-vision-model")
        form.setNewKey(EstimateProvider.OPENAI, "sk-other-synthetic-ABCD")
        assertTrue(store.save(form.change()))
        val saved = PhotoSettingsForm((store.read() as PhotoSettingsRead.Loaded).settings)

        val anthropic = PhotoEstimateText.keyState(saved.keyState(EstimateProvider.ANTHROPIC))
        assertEquals("Clave guardada (…WXYZ). Para cambiarla escribe la nueva abajo.", anthropic)
        assertTrue(PhotoEstimateText.keyState(saved.keyState(EstimateProvider.OPENAI)).contains("…ABCD"))
        assertEquals("the saved key is never put back in the field", "", saved.fields(EstimateProvider.ANTHROPIC).newKey)
        saved.setRemoveKey(EstimateProvider.OPENAI, true)
        assertEquals("Al guardar, se borra la clave guardada.", PhotoEstimateText.keyState(saved.keyState(EstimateProvider.OPENAI)))

        val everything = buildList {
            EstimateProvider.entries.forEach { provider ->
                add(PhotoEstimateText.keyState(saved.keyState(provider)))
                saved.select(provider)
                add(PhotoEstimateText.readiness(PhotoSetups.check(saved.preview())))
                (PhotoSetups.check(saved.preview()) as? PhotoSetup.Ready)?.let { add(PhotoEstimateText.ready(it)) }
            }
            add(saved.fields(EstimateProvider.ANTHROPIC).toString())
            add(saved.change().toString())
            EstimateFailure.entries.forEach { add(PhotoEstimateText.cause(EstimateRejection(it))) }
        }.joinToString("\n")
        listOf(key, key.dropLast(4), "sk-other-synthetic").forEach { assertFalse(it, everything.contains(it)) }
    }

    @Test fun theCompatibleProviderExplainsAnAddressOutsideTheLocalNetworkOrOverHttps() {
        assertTrue(PhotoEstimateText.cause(EstimateRejection(EstimateFailure.BASE_URL_INVALID, detail = "https_not_supported"))
            .contains("solo se admite http en la red local"))
        assertTrue(PhotoEstimateText.cause(EstimateRejection(EstimateFailure.ADDRESS_NOT_LOCAL)).contains("no está en la red local"))
        assertFalse("the help names no address", PhotoEstimateText.BASE_URL_HELP.contains("://"))
    }
}
