# ADR 0066: «Hora de la comida» en Bolo

- Estado: **aceptado e implementado el 2026-12-05**
- Decisión del propietario: 2026-12-05 («Sí, añádelo», a la propuesta de un
  selector de hora de la comida para elegir la franja, como el de `bolus_ai`)
- Legacy: `DanielGTdiabetes/bolus_ai` `main` en
  `e48c4ab896751091f323379b17c6211aff793487`

## Contexto

El propietario calculó el bolo del desayuno de las 9:00 unos diez minutos
antes. Next elige las franjas de ratio, sensibilidad y objetivo por la hora del
cálculo (ADR 0024), así que usó la franja anterior y la dosis no era la del
desayuno.

En `bolus_ai` no ocurre porque el formulario tiene un selector de franja
(`frontend/src/pages/BolusPage.jsx`, estado `slot` y su `<select>`: Desayuno,
Comida, Cena, Snack) que se preselecciona por la hora y que la persona puede
cambiar; el backend toma el ratio y el objetivo de esa franja
(`backend/app/models/bolus_v2.py::meal_slot`,
`backend/app/services/bolus_calc_service.py`). Es decir, en Legacy la franja es
una declaración de quien calcula, no solo el reloj.

## Decisión

1. Bolo tiene una fila plegable «Hora de la comida» con dos opciones:
   - **«Ahora»** (la de siempre y la que está elegida al abrir): las franjas
     son las de la hora del cálculo, en la zona de los ajustes. Bajo la opción
     se lee qué franja del ratio se va a usar («Franja del ratio:
     09:00–14:00»), para ver el problema antes de calcular.
   - **«Otra hora»**: la persona escribe la hora de la comida (`h:mm` o
     `hh:mm`). Ratio, sensibilidad y objetivo se toman de la franja de esa hora.
2. La hora declarada solo cambia `localMinuteOfDay` de la petición al motor
   único. El instante del cálculo, la glucosa, su vigencia, el IOB, el COB y el
   aviso de apilamiento siguen siendo los de ahora. El motor no cambia: ya
   recibía ese minuto como entrada explícita y forma parte de la huella.
3. Fail-closed: con «Otra hora» elegida, una hora en blanco
   (`meal_time.missing`) o que no es una hora (`meal_time.invalid`) bloquea las
   franjas con su causa a la vista. Nunca se sustituye por la hora actual.
4. El resultado calculado con una hora declarada lo dice bajo el total
   («Calculado con las franjas de las 09:00, no con las de la hora actual»).
5. Al anotar la dosis, la hora declarada se borra y Bolo vuelve a «Ahora»: la
   hora pertenecía a esa comida.

No se copian las horas con las que `bolus_ai` preselecciona su franja (6, 12,
16 y 19 h): son literales sin procedencia y Next no tiene franjas con nombre,
sino las horas que el propietario configura en Ajustes → Cálculo. Tampoco se
preselecciona ninguna hora distinta de la del cálculo.

## Trazabilidad

El registro de auditoría de una dosis anotada guarda la petición completa: el
instante del cálculo y el minuto de franja usado. Si no coinciden, la franja
fue declarada. El origen del minuto (reloj o declaración) no es todavía un
campo propio de la petición; añadirlo cambia la huella del motor y queda
pendiente junto con la validación final de las reglas.

## Consecuencias

- Sigue siendo un cálculo de prueba: `usableForTreatment` es `false` y las
  reglas, candidatas. No concede autoridad de tratamiento.
- `bolus_ai` no se modifica ni recibe nada.
- iOS: `TestCalculationForm` y la traducción a la petición son lógica de
  aplicación sin APIs de Android; el cliente iOS declarará la hora igual.

## Pruebas

- `TestCalculationTest`: `aDeclaredMealHourChoosesTheSegmentsOfThatHour`
  (dos franjas de ratio: 5 U con la hora actual, 8 U con la declarada; mismo
  instante, glucosa e IOB; huella distinta) y
  `aBlankOrUnreadableDeclaredHourBlocksAndNeverFallsBackToNow`.
- `TestCalculationDeviceTest`:
  `aDeclaredMealHourBlocksWhileBlankAndIsNamedWithTheResult` (pendiente de
  ejecutar en el Pixel: el móvil no estaba disponible al entregar).
