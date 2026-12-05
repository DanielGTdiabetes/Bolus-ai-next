# ADR 0069 — Aviso de espera previa en el resultado de Bolo

- Estado: aceptado como candidato de prueba (validación clínica pendiente)
- Fecha: 2026-12-05
- Legacy auditado: `DanielGTdiabetes/bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487`

## Contexto

Cuando llega una comida, el bot de `bolus_ai` añade a la tarjeta una línea de
espera entre el bolo y la comida (`backend/app/bot/service.py`,
`on_new_meal_received`). La regla, en este orden:

1. sin glucosa o con lectura de más de 20 min: «sin estimar»;
2. glucosa por debajo de 90 mg/dL o tendencia descendente (`DoubleDown`,
   `SingleDown`, `FortyFiveDown`, `down`, `falling`): «no recomendada»;
3. dosis inmediata `<= 0`: «no aplica»;
4. en otro caso, «Espera orientativa: {pre_bolus_min} min»
   (`InsulinSettings.pre_bolus_min`, 15 por defecto en `models/settings.py`).

La web tiene otra variante (`PreBolusTimer.jsx` en `ResultView.jsx`): muestra
«Espera {min} min» siempre que `pre_bolus_min > 0`, sin mirar glucosa ni
tendencia; Ajustes propone 5 min para Fiasp y 15 para el resto.

## Decisión del propietario — 2026-12-05

Next muestra el aviso en el resultado de Bolo con la regla del bot, pero con
**valores que declara el usuario en Ajustes**, nunca los literales de Legacy
(90 mg/dL, 20 min, 15 min). Sin ajustes, una línea discreta «espera previa sin
configurar». El aviso nunca bloquea ni cambia la dosis.

## Diseño

- **Ajustes → Cálculo**, tarjeta «Espera antes de comer», tres límites sin valor
  por defecto: minutos de espera, glucosa por debajo de la cual no hay espera
  (en la unidad del perfil) y antigüedad máxima de la lectura (min). Enteros.
- **Perfil**: esquema de contenido **8** (`ProfileContent.CURRENT_SCHEMA`). Son
  tres filas más de `profile_limits` (`pre_bolus_wait`, `pre_bolus_low_glucose`,
  `pre_bolus_max_reading_age`), así que `clinical-profile.db` sigue en **v6** sin
  migración. Las versiones de esquema 1–7 las conservan ausentes; una fila de
  estas en una versión anterior a 8 es corrupción y la lectura falla cerrada.
  La glucosa exige unidad declarada, se borra al cambiar de unidad y no se
  edita con un cambio de unidad pendiente.
- **Motor único**: `shared/bolus-engine/.../prebolus/CandidatePreBolusWait.kt`,
  regla `legacy-pre-bolus-wait-candidate-v1`, validación pendiente,
  `usableForTreatment = false`, reloj inyectado (`calculationAtEpochMs`),
  petición serializada `bolus-ai-next/pre-bolus-request/v1` con huella. Orden:
  ajustes → lectura futura / demasiado antigua (`>` máximo) → unidad distinta →
  glucosa `<` umbral → tendencia ausente, desconocida o descendente → dosis
  inmediata desconocida o `<= 0` → espera.
- **Códigos estables**: `pre_bolus.advised`, `not_configured`,
  `glucose_unavailable`, `reading_in_the_future`, `reading_too_old`,
  `glucose_unit_mismatch`, `glucose_low`, `trend_unavailable`, `trend_unknown`,
  `trend_falling`, `dose_unavailable`, `no_immediate_dose`, más
  `pre_bolus.candidate_validation_pending`.
- **Tendencia**: se clasifica solo internamente con la tabla de normalización
  de Legacy (`_nightscout_direction` / `DEXCOM_TO_NIGHTSCOUT_TREND`); en
  pantalla el literal del productor sigue sin traducirse (ADR 0023 B5). Una
  glucosa manual no tiene tendencia (`trend.manual_entry`); la lectura debe ser
  la misma que usó el cálculo (`trend.reading_changed` si no).
- **Dosis inmediata**: el total, o la parte de ahora de un bolo dividido, igual
  que `_resolve_bolus_delivery`.
- **Pantalla**: una línea secundaria `test_calc:pre_bolus`, «Espera antes de
  comer: N min tras ponerte el bolo (tus ajustes)» o la causa concreta con su
  código.
- **Auditoría**: el resultado registrado pasa a codec v3 con regla, SHA de
  Legacy, validación, huella de la petición y resultado
  (`PRE_BOLUS_MISMATCH` si no coinciden).

## Diferencias con Legacy

- Valores declarados por el usuario, sin defaults; sin ajustes no hay aviso.
- Tendencia ausente o sin dirección (`NOT_COMPUTABLE`, `NONE` o un literal no
  reconocido, como `SIDEWAYS` en los vectores): Legacy da la espera; Next no la da y lo dice
  (`trend_unavailable` / `trend_unknown`). Fail closed.
- Lectura con fecha futura o en otra unidad: Next no da espera; Legacy no lo
  comprueba.
- Glucosa manual: sin tendencia, nunca hay espera.
- Con 0 min declarados se muestra «0 min», como el bot con `pre_bolus_min = 0`
  (la web lo oculta).
- La variante web (espera incondicional) no se porta.

## Pruebas

- `ProfilePreBolusWaitTest` (esquema 8, ausencia en 1–7, unidad requerida,
  borrado al cambiar unidad, enteros); esquema 8 en las pruebas de perfil.
- `CandidatePreBolusWaitTest` con vectores capturados de Legacy
  (`scripts/legacy-vectors/capture_pre_bolus_vectors.py` →
  `PreBolusLegacyVectors.kt`, 26 casos, 3 de divergencia), límites exactos,
  mmol/L, orden y huella.
- Android JVM: `PreBolusWaitTest` (presentación y entradas),
  `DoseHistoryCalculationTest` (auditoría v3).
- Dispositivo: `ClinicalProfilePreBolusDeviceTest` (SQLite v6 con esquema 7 y 8;
  fila falsa en esquema 7 = corrupción). Escrita, **no ejecutada** todavía en el
  Pixel.

## Consecuencias

No concede autoridad de tratamiento ni aprueba la regla. Cubre la línea de
espera de «Calcular y aceptar un bolo desde el chat» del inventario funcional.
