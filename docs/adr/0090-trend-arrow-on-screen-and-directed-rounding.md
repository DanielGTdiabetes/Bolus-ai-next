# ADR 0090: flecha de tendencia en pantalla y redondeo según la flecha

- Estado: **aceptado e implementado el 2026-12-06** (pruebas de dispositivo
  ejecutadas en el Pixel, 34 de 34). **Decisión del propietario
  (2026-12-06):** el múltiplo exacto que baja un paso con la flecha bajando se
  deja «como bolus_ai» (ver «Decisión del propietario: un múltiplo exacto que
  baja un paso»)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario; Claude lo técnico. Citas literales:
  - «La flecha de tendencia creo que nos hemos olvidado de ella??»
  - «Debe de verse en pantalla y sí que debería de tener impacto, en bolus ai lo
    que hacíamos era cambiar el redondeo, es decir redondear hacia abajo el
    valor calculado»
  - A la pregunta «¿Lo quieres igual que bolus_ai (abajo si baja, arriba si sube
    salvo por debajo de 100), o solo hacia abajo cuando baja?»: «si la flecha iba
    hacia abajo redondeo negativo, si subía redondeo hacia arriba» y «además que
    se muestre en la pantalla en el valor de la glucosa».
- Modifica:
  - **ADR 0023, B5** («no mostrarla en la vista principal»): la flecha se
    muestra junto al valor de la glucosa actual en Inicio, Bolo y el widget. El
    literal sigue íntegro en el detalle técnico.
  - **ADR 0082, «Observado y no cambiado»** y **ADR 0085, punto 1** («el
    redondeo es al paso más cercano»): sigue siéndolo con la casilla nueva
    desmarcada o sin elegir; marcada, la parte de ahora sigue la flecha.
  - **Inventario LF-006** («Sin autosens propio ni Techne»).
- Evidencia clínica requerida: la regla es candidata
  (`legacy-techne-rounding-candidate-v1`, validación `pending`,
  `usableForTreatment = false`). Nunca se activa por defecto.

## Fuente

Legacy `DanielGTdiabetes/bolus_ai` `main`
`e48c4ab896751091f323379b17c6211aff793487` (resuelto con `git ls-remote` el
2026-12-06), «Redondeo Inteligente (Techne)»:

| Ruta:líneas | Qué sustenta |
|---|---|
| `backend/app/services/bolus_engine.py:32-35` | `_round_step`: `round(value / step) * step` (redondeo normal) |
| `backend/app/services/bolus_engine.py:74-136` | `_smart_round`: flechas que suben/bajan, guarda `bg < 100` solo al subir (114), plana = normal (119), `ceil`/`floor`, `abs(proposed - value) > max_change + 0.001` = normal (128), `abs(proposed - standard) > 0.001` = dirigido (132) |
| `backend/app/services/bolus_engine.py:353-359` | se aplica solo si `techne_enabled and not alcohol_mode and bg_trend`, solo a la parte de ahora; la de después siempre `_round_step`; después la suma, el bolo máximo (363-373) y la parada por hipo |
| `backend/app/services/bolus_engine.py:465-466, 494-495` | `techne_enabled` y `techne_max_step` salen de `settings.techne` |
| `backend/app/models/settings.py:163-166, 314` | `TechneRoundingConfig(enabled=False, max_step_change=0.5, safety_iob_threshold=1.5)` |
| `frontend/src/pages/SettingsPage.jsx:685, 994-1020` | valores de partida de la web y la tarjeta «Redondeo Inteligente (Techne)» |
| `backend/app/services/bolus_calc_service.py:227, 247, 269, 291, 497` | la tendencia es la de la lectura elegida (Dexcom o Nightscout); sin lectura, `None` |
| `backend/app/api/integrations.py:626-659` | `DEXCOM_TO_NIGHTSCOUT_TREND` y `_nightscout_direction` (normalización del literal) |
| `backend/app/services/glucose_source_service.py:35-46` | `TREND_ARROWS`: ↑↑ ↑ ↗ → ↘ ↓ ↓↓, y `---` sin dirección |
| `backend/app/models/enums.py` (`Trend`) | nombres `DoubleUp` … `DoubleDown`, `NOT COMPUTABLE`, `RATE OUT OF RANGE`, `NONE` |

`safety_iob_threshold` **no se porta**: solo se declara en `settings.py:166` y en
la web; ningún código de Legacy lo lee.

## Decisión

### 1. La flecha en pantalla

- Inicio («Glucosa actual»), la tarjeta «Glucosa» de Bolo y el widget (ADR 0083)
  muestran la flecha tras el número: «142 mg/dL ↘», «Dexcom · 142 mg/dL ↘ · hace
  3 min». Un lector de pantalla dice «142 mg/dL, bajando despacio».
- Solo con número: una lectura caducada, retenida o sin dirección
  (`NOT COMPUTABLE`, `RATE OUT OF RANGE`, `NONE` o un nombre desconocido) no
  muestra flecha, nunca una supuesta. Glifos de Legacy; palabras: subiendo
  rápido, subiendo, subiendo despacio, estable, bajando despacio, bajando,
  bajando rápido.
- Normalización única en el motor (`SensorTrends.fromLiteral`, tabla de
  `_nightscout_direction`); el aviso de espera antes de comer (ADR 0069) usa la
  misma (`PreBolusTrend.direction` delega en ella, mismos conjuntos).

### 2. Redondeo según la flecha

Ajustes → Cálculo, tarjeta «Límites del cálculo», bajo el paso de redondeo:
casilla **«Redondeo según la flecha»** y campo **«Cambio máximo por la flecha»**
(U). Al marcarla se escriben 0,5 U en el campo vacío (Legacy `settings.py:165`,
`SettingsPage.jsx:685`, patrón del ADR 0072); solo se guarda con «Guardar».

Con la casilla marcada, el paso `rounding` del motor decide la parte de ahora
(la de después sigue al más cercano, como Legacy), en este orden:

| # | Caso | Parte de ahora | Código |
|---|---|---|---|
| 0 | Casilla desmarcada, sin elegir o perfil anterior al esquema 11 | al más cercano; resultado, huella y auditoría idénticos byte a byte | (ninguno) |
| 1 | Casilla marcada sin cambio máximo legible | al más cercano | `trend_rounding.settings_unavailable` + causa |
| 2 | Modo alcohol activo (ADR 0079) | al más cercano | `trend_rounding.alcohol_mode` |
| 3 | Sin flecha: glucosa escrita a mano, lectura ausente o caducada, lectura cambiada, sin dirección o desconocida | al más cercano | `trend_rounding.trend_unavailable` + `trend.manual_entry`, `trend.reading_unavailable`, `trend.reading_changed`, `trend.no_direction`, `trend.unrecognized` |
| 4 | Flecha plana → | al más cercano | `trend_rounding.flat` |
| 5 | Flecha con la glucosa no disponible en mg/dL (p. ej. mmol/L) | al más cercano | `trend_rounding.glucose_unavailable` + causa |
| 6 | Flecha hacia arriba con glucosa < 100 mg/dL | al más cercano | `trend_rounding.rising_with_glucose_below_100` |
| 7 | `|dirigido − sin redondear| > cambio máximo + 0,001` | al más cercano | `trend_rounding.change_above_max` |
| 8 | Dirigido = más cercano (mismo número de pasos) | el mismo | `trend_rounding.same_as_nearest` |
| 9 | ↗ ↑ ↑↑ | hacia arriba (`ceil`) | `trend_rounding.applied_up` |
| 10 | ↘ ↓ ↓↓ | hacia abajo (`floor`) | `trend_rounding.applied_down` |

Después, sin cambios: suma con la parte de después, bolo máximo (ADR 0085) y
parada por hipo. Nada bloquea por la flecha: una ausencia solo deja el redondeo
normal con su causa.

Literales trazados de Legacy (no valores de Next): 100 mg/dL
(`TrendRoundingRules.LEGACY_RISING_GUARD_BELOW_MG_DL`, `:114`) y 0,001 U
(`LEGACY_MAX_CHANGE_TOLERANCE_U`, `:128`).

### 3. Bolo

- Si la flecha movió la dosis, una línea bajo el resultado: «Redondeado hacia
  abajo por la flecha ↓: 7,5 U en vez de 8 U».
- En los detalles plegados, siempre que la casilla está marcada: qué decidió y
  por qué, con su código («Redondeo según la flecha: flecha estable → (estable),
  redondeo normal.»), y los hechos del paso `rounding`
  (`trend_rounding_nearest_upfront_u`, `_max_change_u`, `_direction` ±1/0,
  `_proposed_upfront_u`, `_applied`).
- Ningún texto nombra Techne ni `bolus_ai`; `verify.ps1` añade «Techne» a la
  comprobación del ADR 0078.

## Diferencias con Legacy declaradas

1. **Glucosa necesaria.** Legacy pasa la tendencia de una lectura caducada con
   `bg = None` y la guarda de 100 no actúa: sube aunque no sepa la glucosa. Next
   exige la glucosa en mg/dL de la misma lectura; caducada, a mano o en mmol/L,
   redondeo normal (fallo seguro, como la parada de 70 mg/dL).
2. **Igualdad exacta.** `abs(proposed - standard) > 0.001` se sustituye por
   comparar números enteros de pasos. Solo difiere con un paso de 0,001 U o
   menor; con los pasos reales (0,05, 0,1, 0,5, 1) el resultado es idéntico.
3. **Tolerancia del máximo.** `max_change + 0.001` se conserva literal: el valor
   sin redondear es un `double` del cálculo, no una cantidad canónica, y
   cambiarlo movería resultados en el borde.
4. **Alcohol.** En Next es el modo del ADR 0079, que además retiene la
   corrección positiva; para el redondeo actúa igual que Legacy.

## Decisión del propietario: un múltiplo exacto que baja un paso (se deja como Legacy)

Con la flecha hacia abajo, un valor sin redondear que ya es un múltiplo exacto
puede bajar un paso por la representación binaria, igual en Legacy: 2,4 / 0,1 =
23,999… y `floor` da 2,3 U. Con paso 0,1 afecta a 0,3, 0,6, 0,7, 1,2, 1,4, 1,9,
2,3, 2,4…; con 0,05 a 0,15, 0,3…; con 0,5 a ninguno; nunca hacia arriba. Se
conserva por paridad y la prueba lo fija
(`CandidateTrendRoundingTest`). Preguntado si corregirlo con aritmética decimal
exacta, el propietario decidió el 2026-12-06: «Múltiplo exacto con flecha
bajando: dejarlo como bolus_ai». No se corrige; cambiarlo exigiría una nueva
decisión suya.

## Versiones

- Motor `0.13.0-candidate` y reglas v7 **sin cambios**: con la casilla
  desmarcada nada cambia (criterio del ADR 0085, como Autosens en el ADR 0071 y
  los modos en el 0079). Con ella marcada la huella lleva
  `trend_rounding=on:rule_set=legacy-techne-rounding-candidate-v1:max_change=…`
  y `trend_rounding.trend=…` (o `~causa`); la regla tiene su propio
  identificador.
- Perfil: esquema de contenido **11** = 10 + `trend_rounding_enabled` (0/1) y
  `trend_rounding_max_change` (U). Dos filas más de `profile_limits`:
  `clinical-profile.db` sigue en v6, sin migración SQLite. Un perfil de esquema
  ≤ 10 se lee como redondeo normal; una de esas filas en él es corrupción.
  Validación: interruptor 0 o 1; marcado, cambio máximo obligatorio y > 0; sin
  rango inventado. El primer «Guardar» escribe esquema 11, que una app anterior
  no lee: copiar `clinical-profile.db` antes de instalar.
- Auditoría: resultado **v7** solo con la casilla marcada, con el bloque
  `trend_rounding.*` (regla, validación, decisión, causa, flecha, máximo, más
  cercano, propuesto, aplicado) al final, detrás del bloque `entry.*` del
  ADR 0088 cuando lo hay. La v6 conserva el significado que le dio el ADR 0088
  (solo `entry.*`), de modo que los registros ya escritos por esa versión no
  cambian de lectura. Desmarcada, v3/v4/v5 o la v6 del ADR 0088, como antes,
  byte a byte. La versión dice el último bloque opcional que puede llevar el
  registro; los bloques se identifican por su prefijo.
- Sombra: la traza de Legacy lleva `techne_enabled` y `trend` pero no
  `techne_max_step` ni el modo alcohol; un registro con Techne y flecha sigue
  `NOT_COMPARABLE` (`legacy.techne_rounding_possible`) y la repetición corre con
  la regla apagada. No se fabrica ninguna coincidencia.

## Vectores de Legacy

`scripts/legacy-vectors/capture_trend_rounding_vectors.py` ejecuta el código de
Legacy en `e48c4ab` (copia de solo lectura): 39 casos de `_smart_round`
(comparados bit a bit) y 23 de `_calculate_core` con Techne activo, dual
apagado y encendido, y apagado (más cercano). Generado
`CandidateTrendRoundingLegacyVectors.kt`; `verify_legacy_vectors.py` lo
reproduce desde GitHub.

## iOS

Todo lo clínico está en `shared/bolus-engine` (`SensorTrends`, `TrendRounding`,
`DirectedRounding`) y `shared/clinical-profile` (`TrendRoundingSettings`,
`TrendRoundingFormStart`, validación de `ClinicalProfiles.save`). iOS dibuja la
casilla, el campo y la flecha (glifos y palabras de `TrendArrows`, Kotlin sin
dependencias de Android, movible al módulo compartido) y llama a esas funciones.

## Pruebas

- Motor: `CandidateTrendRoundingTest` (desmarcada byte a byte con los hashes
  dorados del ADR 0079, cada rama, 99/99,9/100 mg/dL, borde del máximo con su
  tolerancia, pasos 0,05/0,1/0,5/1, artefacto binario, alcohol, mmol/L, ajustes
  ilegibles, parte de después, bolo máximo e hipo después, huella, invariantes,
  vectores), `SensorTrendsTest`, `ShadowReplayTest`.
- Perfil: `ProfileTrendRoundingTest`; esquema 11 en `ProfileAutosensTest`,
  `ProfileDualAutoTest`, `ProfileDualDeliveryTest`, `ProfileWarsawStrategyTest`.
- App: `TrendRoundingAppTest` (petición, causas, auditoría v3/v4/v5/v6/v7, pregunta
  de más de 12 U sobre el total ya redondeado, líneas de Bolo con los avisos de
  seguridad, flecha junto a «Glucosa bajando rápido»; líneas de
  Bolo, flecha en Inicio, Bolo y widget, casilla de Ajustes).
- Dispositivo (compiladas, no ejecutadas): `ClinicalProfileTrendRoundingDeviceTest`
  y `ClinicalProfileDeviceTest.trendRoundingProposesItsMaximumOnlyAsTextAndStoresItWithGuardar`,
  más el ajuste de `ClinicalProfileDeviceTest` que comprueba las casillas
  desmarcadas.
