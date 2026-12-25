# ADR 0082: auditoría de seguridad del cálculo — glucosa escrita, formulario, suplemento, reparto y basal del día

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, que pidió la auditoría («evalúa qué
  seguro es el cálculo, busca posibles bugs y los corregimos; se busca la
  máxima seguridad con el cálculo») y respondió el 2026-12-06 a las cuatro
  decisiones clínicas de abajo («10 min, como Dexcom», «Sí, 2 h desde
  cualquier rápida», «Corregir», «Sumar todas»); Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Las reglas siguen siendo
  candidatas (`usableForTreatment = false`)
- Fuente de Legacy: ninguna nueva. El reparto dual bajo el bolo máximo es el
  vector ya capturado `maximum_bolus_larger_than_the_upfront_part`
  (`CandidateDualDeliveryLegacyVectors.kt`, SHA de `CandidateRuleSet.LEGACY_SHA`).
  `bolus_ai/main` resuelto al escribir este ADR:
  `e48c4ab896751091f323379b17c6211aff793487`
- Modifica: ADR 0024 (glucosa escrita a mano), ADR 0038 (reparto bajo el bolo
  máximo), ADR 0039 §2 (qué cuenta como «sin glucosa utilizable»), ADR 0074
  (basal real por día) y ADR 0079 (espera del suplemento)

## Contexto

Auditoría del motor único y de cómo Android monta sus entradas. Se leyó entero
el núcleo (`CandidateEngine`, IOB, curvas, modos), se revisaron Autosens y el
montaje de entradas, y se añadió una prueba de invariantes con peticiones
generadas. El núcleo no dio ningún resultado negativo, por encima del bolo
máximo ni con glucosa por debajo de 70 mg/dL. Los fallos estaban alrededor:

1. **Una glucosa escrita que no es un número contaba como «sin glucosa».**
   `5O` en lugar de `50` daba el bolo entero de la comida, sin corrección y sin
   la parada por glucosa baja. El ADR 0039 solo deja calcular sin glucosa
   cuando está ausente, caducada o retenida.
2. **La glucosa escrita a mano no caducaba.** La de Dexcom vale 10 minutos
   (ADR 0023 C5); la escrita valía siempre, sin antigüedad en pantalla.
3. **El formulario de Bolo sobrevivía a la dosis.** Tras anotar la dosis solo
   se borraba la hora de la comida. La glucosa y el IOB escritos seguían ahí
   horas después, y mientras hubiera algo escrito Bolo ya no volvía a
   preseleccionar Dexcom ni el registro. Un IOB escrito antes de la dosis ni
   siquiera contenía la dosis recién puesta.
4. **El suplemento por cetonas solo esperaba al suplemento anterior.** No lo
   reduce el IOB (ADR 0079), así que tras una corrección normal de hace 30
   minutos proponía el suplemento entero encima.
5. **El reparto dual podía sumar menos que el total.** Copiado de Legacy: con
   el bolo máximo recortando más que la parte de ahora, «ahora 0 U + después
   0,5 U» para un total de 1 U.
6. **De varias dosis de basal de un día solo contaba la última.** Con basal
   repartida en dos pinchazos, la dosis diaria (Autosens, suplemento) salía
   corta.
7. **Una dosis con fecha posterior a ahora contaba en la dosis diaria de hoy.**
   El IOB ya bloquea con ella (`iob.history.future_dose`); la TDD no.

## Decisión

1. **Glucosa escrita ilegible: bloquea.** El motor declara en
   `GlucoseCauses.BLOCKING` las causas `glucose.manual.invalid` y
   `glucose.manual.entry_time_unknown`. No son la ausencia del ADR 0039: la
   corrección y el total se bloquean con la causa («La glucosa no es un número
   válido»). El componente de la comida se sigue calculando y mostrando.
   Motor `0.12.0-candidate`.
2. **Glucosa escrita: vale 10 minutos** (decisión del propietario, «como
   Dexcom»). `TestCalculation.MANUAL_GLUCOSE_MAX_AGE_MS` es la misma constante
   `DexcomReadingValidity.MAX_AGE_MS`. Pasados 10 minutos desde que se
   escribió, o si su hora es posterior al cálculo, es
   `glucose.manual.expired`: como una lectura caducada, la comida se dosifica
   sin corrección con el aviso de glucosa no comprobada. El resumen de la
   fila siempre dice su antigüedad («A mano · 190 mg/dL · hace 3 min») y,
   caducada, «caducada · hace 25 min» con la ayuda «Escríbela otra vez». Un
   resultado calculado mientras valía se descarta al caducar, como con Dexcom.
3. **Anotar la dosis vacía el formulario.** `TestCalculationModel.startOver()`:
   hidratos, fibra, grasa, proteína, glucosa, IOB, ejercicio, cetonas, hora de
   la comida y reparto vuelven a estar en blanco, y Bolo preselecciona otra vez
   Dexcom, el registro de dosis y la comida elegida.
4. **Suplemento por cetonas: 2 h desde cualquier insulina rápida** (decisión
   del propietario; NHS Scotland, «Always wait 2 hours between insulin
   doses»). Además del intervalo entre suplementos, el último bolo del
   registro (el mismo dato del aviso de apilamiento, ADR 0033) debe tener al
   menos 120 minutos: si no, `sick.supplement.last_dose_too_recent` con la
   hora en que será posible; último bolo desconocido,
   `sick.supplement.last_dose_unknown`, retenido y nunca supuesto; registro
   sin dosis, calcula con lo que tiene (ADR 0055). Conjunto de reglas
   `guideline-sick-day-alcohol-candidate-v2`.
5. **El reparto suma siempre el total** (decisión del propietario). El recorte
   del bolo máximo se quita primero de la parte de ahora, como Legacy, y de la
   de después solo lo que falte. Divergencia declarada de Legacy en ese único
   vector capturado; el total no cambia.
6. **La basal de un día es la suma de sus dosis en vigor** (decisión del
   propietario). `AutosensInputs.basalByDaysAgo` suma todas las dosis del día;
   con una sola dosis al día el resultado es el de antes.
7. **Una dosis con fecha posterior a ahora deja la dosis diaria sin calcular**
   (`autosens.doses.future_dose`), igual que bloquea el IOB.

## Lo que no cambia

- Con los modos y Autosens apagados y entradas válidas, cada paso, total y
  reparto son los de antes: las pruebas «byte a byte» pasaron con la versión
  `0.11.0-candidate` tras estos cambios; sus huellas se volvieron a capturar
  solo porque la versión del motor forma parte del texto.
- Los vectores capturados de Legacy no se han tocado. El único que Next ya no
  reproduce es el del punto 5, y la prueba lo nombra.
- Sin valores por defecto: los 10 minutos y las 2 horas son decisiones del
  propietario citadas arriba.
- Next sigue sin autoridad de tratamiento y sin escribir en Dexcom ni en
  Nightscout.

## Observado y no cambiado

- **Autosens neutral fuera de los límites.** Con hipo reciente o sin datos, el
  ratio es 1,0 aunque los límites configurados no contengan el 1 (máximo
  menor que 1). Solo ocurre con una configuración que no abarca «sin ajuste». Corregido en el
  [ADR 0084](0084-autosens-bounds-around-one-and-bolus-self-refresh.md).
- **El bolo máximo puede dejar un total que no es múltiplo del paso** (máximo
  7,3 U con paso 0,5 U). Como Legacy. Cambiado por el ADR 0085: baja al
  múltiplo y Ajustes lo valida.
- **El redondeo es al paso más cercano**, no hacia abajo, y la parte de ahora
  y la de después se redondean por separado. Como Legacy; el ADR 0085 lo
  confirma como decisión del propietario. Desde el
  [ADR 0090](0090-trend-arrow-on-screen-and-directed-rounding.md), con
  «Redondeo según la flecha» marcado, la parte de ahora sigue la flecha.
- **La regla de fibra no es monótona**: con fibra mayor o igual que los
  hidratos no se descuenta nada. Como Legacy. Desde el
  [ADR 0127](0127-fibre-is-not-deducted-twice.md) la fibra ya no se resta.
- **El IOB escrito a mano** sigue permitido (sirve para comparar con
  `bolus_ai`); ya no sobrevive a la dosis. Desde el
  [ADR 0088](0088-implausible-values-confirmation-and-fallback-iob.md) solo se
  escribe cuando el registro no puede calcularlo.
- **Bolo no se repinta solo**: un resultado en pantalla no se recalcula hasta
  que se toca algo. La caducidad se comprueba al calcular y al repintar. Corregido en el
  [ADR 0084](0084-autosens-bounds-around-one-and-bolus-self-refresh.md).

## Pruebas

- `CandidateEngineInvariantsTest` (nueva): 80 000 peticiones generadas con
  semilla. Nunca total negativo, no finito, por encima del bolo máximo o con
  glucosa menor de 70; las partes suman el total; más IOB, menos glucosa,
  ejercicio o un techo de IOB nunca dan más dosis.
- `CandidateNoGlucoseTest`: la glucosa ilegible bloquea, también en modo
  enfermo; la ausente sigue dosificando la comida.
- `CandidateTemporaryModesTest`: bolo de hace 30 min retiene el suplemento y
  dice la hora; a las 2 h se aplica; último bolo desconocido retiene.
- `CandidateDualDeliveryTest`: el vector divergente y que en todos las partes
  suman el total.
- `TestCalculationTest`: 10 minutos exactos y un milisegundo más, hora
  posterior, textos de antigüedad, descarte del resultado al caducar,
  formulario vacío tras la dosis y nueva preselección.
- `AutosensIntegrationTest`: suma de la basal del día y dosis futura.

## iOS

Mismo motor y mismas causas. La validez de la glucosa escrita y el vaciado del
formulario son del adaptador de plataforma: el cliente iOS los repite con la
misma constante.
