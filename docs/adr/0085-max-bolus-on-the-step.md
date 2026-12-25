# ADR 0085: bolo máximo en el paso de redondeo; redondeo al más cercano sin cambios

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, que respondió el 2026-12-06 a las
  dos observaciones del ADR 0082 sobre el redondeo y el bolo máximo («Bajar al
  múltiplo y validar» para el bolo máximo; el redondeo se queda al paso más
  cercano); Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Las reglas siguen siendo
  candidatas (`usableForTreatment = false`)
- Fuente de Legacy: `bolus_ai/main` resuelto al escribir este ADR:
  `e48c4ab896751091f323379b17c6211aff793487`.
  `backend/app/services/bolus_engine.py:32-35` (`_round_step`:
  `round(value / step) * step`, al paso más cercano) y `:363-373` (con el total
  por encima de `max_bolus_u`, `final_total = inp.max_bolus_u`, sin volver al
  paso). Los vectores capturados siguen en `bcac891` (`CandidateRuleSet.LEGACY_SHA`)
- Modifica: ADR 0024 y ADR 0025 (paso `max_bolus` del motor candidato y
  límites del perfil) y la observación «el bolo máximo puede dejar un total que
  no es múltiplo del paso» del ADR 0082

## Contexto

La auditoría del ADR 0082 dejó dos observaciones sin cambiar, «como Legacy»:

1. **El redondeo es al paso más cercano**, no hacia abajo, y la parte de ahora
   y la de después se redondean por separado.
2. **El bolo máximo puede dejar un total que no es múltiplo del paso**: con un
   máximo de 7,3 U y paso de 0,5 U, un total de 8 U se recorta a 7,3 U, una
   dosis que una pluma de medias unidades no puede poner.

## Decisión

1. **Redondeo: se queda al paso más cercano** (decisión del propietario), como
   hoy y como Legacy. Sin cambios de código; queda escrito aquí.
2. **Bolo máximo: «Bajar al múltiplo y validar»** (decisión del propietario).
   - Cuando el máximo recorta el total, el total baja al mayor múltiplo del
     paso que no lo supera: 7,3 U con paso 0,5 U da 7,0 U; nunca sube a 7,5 U.
     Un máximo menor que un paso da 0 U.
   - La cuenta es decimal exacta (`StepArithmetic`, en milésimas sobre el texto
     canónico de las cantidades, que tienen como mucho tres decimales):
     `floor(7,0 / 0,5)` son 14 pasos, nunca 13 por la representación binaria.
     No hay tolerancia, ni clínica ni técnica.
   - Un máximo guardado que no sea múltiplo **no bloquea**: el motor baja al
     múltiplo y lo deja en los hechos del paso `max_bolus`
     (`max_bolus_off_step = 1` y `max_bolus_on_step_u`), recorte o no. Con un
     máximo en el paso los hechos son los de antes.
   - El recorte se quita primero de la parte de ahora y de la de después solo
     lo que falte: las partes de un reparto siguen sumando el total (ADR 0082).
   - Ajustes → Cálculo valida al guardar que el bolo máximo sea múltiplo del
     paso (`CalculationLimits`, `profile.edit.max_bolus_not_on_step`), con la
     causa en el campo: «El bolo máximo debe ser múltiplo del paso de redondeo
     (con paso 0,5: 7 o 7,5, no 7,3)». Solo se comprueba con los dos valores
     escritos y un paso mayor que 0; nada se redondea ni se rellena.
     `ClinicalProfiles.save` lo rechaza también, así que nunca se guarda.
3. **Divergencia declarada de Legacy.** Conjunto de reglas
   `legacy-backend-core-candidate-v7` y motor `0.13.0-candidate`.

## Vectores de Legacy y sombra

- Los vectores capturados no se han tocado. Ninguno llega a la divergencia:
  en todos los que tienen bolo máximo (núcleo, nutrición, reparto, ejercicio,
  techo de IOB y sin glucosa) el total de Legacy nunca es un máximo fuera del
  paso; `CandidateMaxBolusStepTest.noCapturedLegacyVectorReachesTheDivergence`
  lo comprueba y las pruebas de cada familia siguen reproduciéndolos exactos.
- La repetición en sombra (ADR 0030) clasifica un total recortado por un
  máximo fuera del paso como `DECLARED_DIVERGENCE` con la causa
  `divergence.max_bolus_down_to_step` cuando, puesto el máximo en lugar del
  total de Next, todos los componentes coinciden con los de Legacy. Cualquier
  otra diferencia sigue siendo `MISMATCH`. No cuenta como coincidencia.

## Lo que no cambia

- Con un máximo múltiplo del paso cada paso, total, hecho y reparto es el de
  antes: las pruebas «byte a byte» (`CandidateTemporaryModesTest` y
  `TemporaryModesIntegrationTest`) y todos los vectores pasaron con el motor
  `0.12.0-candidate` y las reglas `v6` tras el cambio; sus huellas se volvieron
  a capturar solo porque la versión del motor y el identificador de las reglas
  forman parte del texto.
- El redondeo, los modos, Autosens y la regla de fibra son los de antes.
- Sin valores por defecto: paso y máximo siguen siendo los del perfil; un
  ausente bloquea su paso como antes.
- Next sigue sin autoridad de tratamiento y sin escribir en Dexcom ni en
  Nightscout.

## Pendiente

- La regla de fibra con fibra mayor o igual que los hidratos (Legacy no
  descuenta nada; observación del ADR 0082) la está analizando el propietario
  aparte. Este ADR no la cambia. Resuelto en el
  [ADR 0127](0127-fibre-is-not-deducted-twice.md): la fibra ya no se resta.

## Pruebas

- `CandidateMaxBolusStepTest` (nueva): nombra la divergencia con el antes
  (7,3 U) y el después (7,0 U) y sus hechos; máximos en el paso con pasos de
  binario inexacto (0,1, 0,05, 0,3, 0,025) dan el máximo exacto sin hechos
  nuevos; un máximo fuera del paso que no recorta solo añade los hechos; un
  máximo menor que un paso da 0; el reparto 6,5 + 0,5 suma el total de 7,0;
  ningún vector capturado llega a la divergencia; aritmética exacta.
- `CandidateEngineInvariantsTest`: el total es siempre múltiplo del paso,
  también recortado por el máximo, y las partes suman el total; prueba nueva
  con máximos fuera del paso que recortan: múltiplo del paso, nunca por encima
  del máximo y el mayor múltiplo posible.
- `ShadowReplayTest`: el caso se clasifica como la divergencia declarada y
  nada más.
- `ProfileCalculationLimitsTest` y `CalculationLimitsFormTest`: el guardado
  rechaza el máximo fuera del paso con la causa en su campo y acepta el
  múltiplo, también con pasos de binario inexacto.

## iOS

Mismo motor y misma regla de guardado en el módulo compartido de perfil; el
cliente iOS solo traduce la causa a su texto.
