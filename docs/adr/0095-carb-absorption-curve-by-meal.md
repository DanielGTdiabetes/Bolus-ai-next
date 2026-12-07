# ADR 0095: curva de absorción de hidratos según la comida (fibra, grasa y proteína)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase y criterio de aceptación: fase 7 (uso en paralelo); LF-009 (COB) y
  LF-015 (gráfica «Lo que queda por actuar»)
- Responsables de decisión: el propietario, que pidió la propuesta («¿la curva
  de absorción de hidratos no la podemos modificar en función de la grasa que
  tomamos […]?»; a «¿Quieres que prepare la propuesta (ADR) para portar el
  perfil de absorción por grasa y fibra de bolus_ai?»: «Sí, prepáralo»; y «que
  modifique la curva también de la gráfica de absorción de hidratos que se
  muestra, que ahora es solo una línea en descenso totalmente lineal»); a «¿La
  implemento así: interruptor apagado por defecto y en recta solo la comida a la
  que le falten datos?»: «Ok». Claude, lo técnico (delegación de 2026-11-28)
- Evidencia clínica requerida: regla observada en Legacy, candidata y con
  validación pendiente. El COB es informativo y no entra en ninguna dosis
  (ADR 0037)
- Modifica: ADR 0037, punto 2 («`carbcurves` no se porta»), y la
  decisión del propietario del 2026-12-03 de que el COB sea el lineal de
  `bolus_ai`, solo con el interruptor encendido
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
  `git ls-remote` el 2026-12-07; es el mismo SHA de las auditorías del COB y
  del pronóstico). Solo lectura de tres archivos, sin ejecutar nada de Legacy

## Contexto

El COB de Next (ADR 0037) es el modelo lineal de `bolus_ai`: cada comida pierde
la misma cantidad de hidratos por minuto durante 4 h, sea un zumo o una pizza.
La gráfica «Lo que queda por actuar» (ADR 0040) y la de «¿Y si…?» (ADR 0068)
dibujan ese COB minuto a minuto, por eso la línea de hidratos baja en recta.

La grasa, la proteína y la fibra retrasan la absorción de los hidratos. Las
guías de bolo dual o Warsaw ya lo tienen en cuenta para la **dosis**, pero no
para la **forma** en que el COB se vacía.

## Lo que hay en Legacy

`bolus_ai` tiene **dos** curvas de absorción por macronutrientes que no
coinciden entre sí (auditoría del pronóstico, §4 y §10;
`LEGACY_SOURCE_MAP` §9 y §12):

| | A. COB `carbcurves` | B. Pronóstico |
|---|---|---|
| Dónde | `backend/app/services/iob.py::_carbcurves_remaining` con `math/curves.py::CarbCurves.get_biexponential_params` | `forecast_engine.py::_decide_absorption_profile` con `CarbCurves.get_dynamic_carb_params` |
| Para qué | gramos que quedan por absorber (COB) | velocidad de subida en el pronóstico |
| Entradas | hidratos, fibra, grasa, proteína | perfil (manual o decidido) y grasa |
| Perfil | uno continuo | rápido, medio o lento: lento si grasa + proteína > 60 g, fibra > 10 g o fibra ≥ hidratos |
| Final | sí: la curva se corta y se normaliza | no: la cola nunca llega a 0 |
| En uso | **no**: solo con `COB_MODEL=carbcurves`, que el propietario no definió | sí, en el pronóstico |

Detalle de la variante A, la que esta propuesta porta:

```text
curva(t) = f · h(t, tR) + (1 − f) · h(t, tL),   h(t, T) = t / T² · e^(−t/T)

base: f = 0,7   tR = 40 min   tL = 90 min
fibra ≥ 5 g:                          f −= fibra / hidratos
u = grasa + 0,5 · proteína; si u > 10:   f −= u / 100;   tL += 1,5 · u
límites: f entre 0,2 y 0,9;   tL entre 60 y 240 min
duración = 3 · tL, entre 120 y 360 min
COB de la comida = hidratos · (1 − área hasta ahora / área total), pasos de 5 min
```

Si alguna comida de las últimas 6 h no tiene ninguno de los tres
macronutrientes, Legacy calcula **todo** el COB con el modelo lineal
(`COB_DEFAULT_DURATION_USED`); si tiene alguno, los que faltan cuentan como 0.

### Cómo cambia la curva (60 g de hidratos)

Gramos que quedan, según los minutos desde la comida. Cálculo de la fórmula de
arriba con datos sintéticos:

| Comida | 30 | 60 | 90 | 120 | 180 | 240 | 300 | 360 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Lineal actual (4 h) | 52,5 | 45,0 | 37,5 | 30,0 | 15,0 | 0 | 0 | 0 |
| Sin grasa ni fibra | 52,5 | 38,5 | 26,2 | 17,1 | 6,5 | 1,5 | 0 | 0 |
| 12 g de fibra | 53,7 | 41,4 | 29,9 | 20,9 | 8,9 | 2,2 | 0 | 0 |
| 20 g de grasa y 20 g de proteína | 55,0 | 45,1 | 35,9 | 28,3 | 17,3 | 9,7 | 4,2 | 0 |
| 40 g de grasa y 40 g de proteína | 56,6 | 49,5 | 42,4 | 35,9 | 24,8 | 15,3 | 7,1 | 0 |

Una comida sin grasa se vacía **antes** que con la línea actual; una comida
grasa, más tarde y con una cola de hasta 6 h. La gráfica pasa de una recta a
una curva que empieza suave, cae más deprisa en la primera hora o dos y se
alarga con la grasa.

## Decisión

1. **Regla.** `CandidateCob` gana un segundo modelo,
   `legacy-cob-carbcurves-candidate-v1`, que reimplementa la variante A tal
   cual: mismos literales, pasos de 5 min, mismo orden de suma. Paridad bit a
   bit en 15 vectores capturados de Legacy con
   `scripts/legacy-vectors/capture_cob_curve_vectors.py` (total, parámetros y
   gramos de cada comida), que `verify_legacy_vectors.py` reproduce desde el SHA
   fijado. Validación `pending`, `usableForTreatment = false`. La versión del
   motor no cambia: el modelo lineal no se toca.
2. **Interruptor.** Ajustes → Cálculo, «Curva de absorción según la comida».
   Apagado o sin elegir, el COB, la gráfica, la huella y la auditoría son los
   de antes, byte a byte (`legacy-cob-linear-candidate-v1`). Nunca se activa
   por defecto; solo se guarda con «Guardar» (ADR 0034). Es el campo
   `carb_curve_enabled` del esquema de contenido 12, `0` o `1`
   (`CarbCurveSettings`); una versión anterior lo tiene desconocido y calcula
   en recta. Un valor que no se puede leer deja el COB sin dato con
   `profile.carb_curve_enabled.invalid`, nunca un modelo supuesto. Va en la
   tarjeta «Fibra y grasa/proteína (Warsaw)», tras la estrategia Warsaw.
3. **Dónde se ve.** Con el interruptor encendido usan la curva la celda COB de
   Inicio, la gráfica «Lo que queda por actuar» y la de «¿Y si…?». La gráfica
   cambia sola porque dibuja el COB del motor en cada instante (ADR 0040). La
   comida hipotética de «¿Y si…?» solo tiene hidratos, así que va en recta.
4. **Macronutrientes desconocidos, nunca 0** (divergencia declarada). Una
   comida usa la curva solo si su fibra, su grasa y su proteína se conocen. Un
   campo en blanco del formulario manual de Bolo es `0` conocido (ADR 0039).
   Una comida con alguno desconocido sigue con la recta de 4 h, **solo esa
   comida**, y su contribución lleva el código
   `cob.curve.macros_unknown_linear`. Legacy pasa todo el COB a lineal o
   cuenta lo que falta como 0; ninguna de las dos cosas cabe en «ausente no es
   cero». El resultado lleva el código en la advertencia y en la comida.
5. **Ventana.** Con la curva una comida puede durar hasta 360 min. Por eso el
   COB pide un historial de 6 h en lugar de 4. Si el registro es más reciente,
   calcula con lo que hay y deja `cob.history.shorter_than_window`, como ahora
   (ADR 0055).
6. **Lo que no cambia.** Ni el bolo, ni Warsaw, ni el dual, ni el IOB. Tampoco
   Autosens, que sigue con su triángulo propio, igual que Legacy (ADR 0071), ni
   el recorrido de la última comida de «Glucosa futura» (ADR 0093), que no usa
   el COB. La variante B no se porta: no tiene final y habría que inventar
   dónde cortarla.
7. **Pantalla.** Sin textos nuevos fuera de Ajustes y Diagnóstico. La tarjeta
   bajo la gráfica dice solo la cifra (decisión del 2026-12-05). En
   Diagnóstico → «Cálculo de Bolo», bajo «Hidratos por absorber (COB)», van el
   modelo, cada comida por absorber con su curva (parte rápida, picos y
   duración) o «recta de 4 h: sin anotar …», y reglas, referencia y huella
   (`CobDiagnosticText`).

## Fuera de esta propuesta

- **Índice glucémico.** Ni el catálogo de alimentos ni MyFitnessPal lo dan, y
  las tablas publicadas varían mucho según la cocción y la persona. Sumarlo a
  la grasa contaría dos veces el mismo efecto. Si interesa, el siguiente paso
  sería que la foto o el plato guardado den un perfil (rápido, medio o lento)
  elegido por la persona, como el `carb_profile` manual de Legacy, y no una
  cifra de IG.
- **Curva aprendida por plato** a partir de la glucosa real
  (`meal_learning_service.py` en Legacy, no auditado). Sería otro ADR.

## Respuestas del propietario

Se le preguntó si portar la variante A con un interruptor apagado por defecto o
sustituir la recta, y si una comida con un nutriente desconocido iba en recta
sola o con todo el COB, como Legacy. A la propuesta tal cual respondió «Ok».

## Riesgos y límites

- La duración del COB de una comida grasa llega a 6 h: con el interruptor
  marcado la celda de Inicio puede tener hidratos cuando la recta ya diría 0.

- La regla nunca estuvo en uso en `bolus_ai`: no hay historial que diga si
  describe mejor la glucosa real que la recta. Se puede medir después en el
  banco de «Glucosa futura» (ADR 0063), comparando el COB con lo que pasó.
- Los literales (0,7; 40; 90; 1,5 min/g; 0,5 de la proteína; 5 g de fibra)
  no tienen fuente publicada en Legacy: son reglas heurísticas suyas.
- La fibra resta en proporción a los hidratos: 30 g de fibra para 30 g de
  hidratos dejan f en el suelo de 0,2.
- La cola se corta en 3·tL y renormaliza: el último tramo cae a 0 de golpe.

## iOS

Todo en `shared/bolus-engine` (común), sin API de plataforma. El interruptor es
un ajuste del perfil como los demás.

## Pruebas

- `CandidateCobCurveTest` (motor): los 15 vectores de Legacy bit a bit (sin
  nutrientes, fibra por debajo, en y por encima de 5 g, fibra igual a los
  hidratos, grasa y proteína en y por encima del umbral, límites de f y tL,
  duración de 270 y 360 min, al instante, en el final y un segundo antes,
  decimales y tres comidas desordenadas); comida con cada nutriente
  desconocido en recta y distinta de contarlo como `0`; ventana de 6 h; modelo
  lineal byte a byte; huella con el modelo y cada nutriente.
- `CandidateCobTest` y `ActivityLaneTest` sin cambios y una prueba nueva de la
  gráfica con la curva.
- `ProfileCarbCurveTest` (perfil): esquema 12, lector, rechazo y
  migración desde el 11.
- `CarbCurveAppTest` (JVM): nutrientes del registro, petición de antes byte a
  byte apagado, Inicio y gráfica con la curva, interruptor ilegible,
  Diagnóstico y casilla.
- `ClinicalProfileCarbCurveDeviceTest` (teléfono): el campo en
  `clinical-profile.db` v6 sin migración y la fila falsificada en una versión
  del esquema 11.

## Reversión

Apagar el interruptor devuelve el COB lineal. Revertir los commits quita el
modelo; los registros de comidas no cambian de esquema.
