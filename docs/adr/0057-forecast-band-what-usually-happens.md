# ADR 0057: «Glucosa futura» — banda «lo que suele pasar», banco de medida y siembra desde bolus_ai

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase y criterio de aceptación: fases 2 y 3 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md); cobertura parcial de
  LF-015
- Responsables de decisión: el propietario, decisiones 3 a 6 del §5 del plan
  (véase «Decisiones del propietario»); Claude lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. La banda es estadística
  descriptiva de lecturas ya ocurridas, informativa, con validación pendiente
  (`GlucoseOutcomeRules.VALIDATION = "pending"`, `usableForTreatment = false`)
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura

## Contexto

La medición del 2026-12-03
([revisión](../audit/legacy-forecast-review-2026-12-03-e48c4ab8.md), §7) mostró
que el pronóstico de `bolus_ai` falla más que suponer que la glucosa se queda
igual, y que lo estable es lo que de verdad le pasa a la glucosa del
propietario en situaciones parecidas. El plan decidió no dibujar una línea de
fórmula y enseñar, en su lugar, ese margen real. La fase 1 (ADR 0040) dejó en
Inicio y Predicción el carril de insulina e hidratos; la tarjeta «Glucosa
futura» solo tenía un texto.

## Decisiones del propietario

| N.º | Decisión | Fecha | Palabras del propietario |
|---:|---|---|---|
| 3 | Percentiles 10 y 90, con la mediana | 2026-12-05 | «10–90 con mediana (Recomendado)» |
| 4 | Mínimo de 20 casos por contexto para dibujar | 2026-12-05 | «20 casos y siembra desde bolus_ai» |
| 5 | Horizonte de 2 horas | 2026-12-05 | «2 horas (Recomendado)» |
| 6 | Sembrar una vez desde el historial de `bolus_ai`, en solo lectura y marcando el origen; después solo datos de Next | 2026-12-05 | «20 casos y siembra desde bolus_ai» |

Siguen en vigor las decisiones 1, 2 y 8: no se dibuja una línea de fórmula ni
se reproduce la curva de `bolus_ai`. La 7 (criterio para promover una fórmula)
sigue pendiente y no la necesita esta entrega.

## Decisión

### 1. Qué es un caso

Un caso es una lectura guardada (el anclaje) y la lectura guardada más cercana
al anclaje + horizonte, a no más de 150 s (la mitad de los cinco minutos entre
lecturas; constante técnica). Su valor es la diferencia entre las dos, en
mg/dL. No hay ninguna otra aritmética: ni tendencia, ni insulina, ni hidratos.

- Horizontes de la banda: +30, +60, +90 y +120 min. Del banco: +30, +60 y +120.
- Un hueco no se rellena: el horizonte sin lectura no da caso y se cuenta.
- Dos lecturas con la misma hora no se usan (ninguna de las dos) y una lectura
  con hora posterior al instante del cálculo tampoco; las dos se cuentan.
- Cada lectura es un anclaje, como en la medición. Los casos de anclajes
  consecutivos se solapan y no son independientes: el número de casos mide
  cuánta historia hay, no cuántas situaciones distintas.

### 2. Contextos

Los de la medición (§7.1), por las dosis y comidas anotadas antes del instante:

| Contexto | Regla | Texto en pantalla |
|---|---|---|
| `just_after_event` | una dosis o una comida en los últimos 15 min | «justo después de una dosis o una comida» |
| `event_within_3h` | la última, entre 15 min y 3 h antes | «con una dosis o una comida en las últimas 3 h» |
| `quiet` | ninguna en 3 h | «en un tramo tranquilo, sin dosis ni comidas en 3 h» |

El plan llamaba al primero «tras un bolo con comida»; la medición lo calculó
como «último evento hace 15 min o menos», y así queda. Un evento visto en los
últimos 15 min fija el contexto. Para los otros dos hacen falta los dos
registros (dosis y comidas) y que cubran el tramo que descartan: un tramo que
un registro no cubre nunca se lee como «sin eventos»
(`outcomes.context.history_shorter_than_window`). La decisión del ADR 0055
(registro recién empezado) es del IOB y el COB y no se extiende aquí por
analogía.

### 3. Estadística y banda

- Percentiles 10, 50 y 90 del cambio, lineales entre rangos (como
  `percentile_cont` de PostgreSQL, que es con lo que se midió).
- Con menos de 20 casos en algún horizonte del contexto no hay percentiles ni
  banda: el resultado dice cuántos faltan. Nunca una banda de anchura cero.
- La banda sale de la glucosa actual y suma los percentiles a cada horizonte.
  El motor no redondea ni recorta; el dibujo la corta donde cruza 40 o 400
  mg/dL, marca el corte y lo dice («más de 400», «menos de 40»).
- La glucosa actual es la lectura vigente de «Glucosa actual» (hasta 10 min,
  decisión del 2026-11-28). Una lectura caducada no es glucosa actual: no hay
  banda y la tarjeta dice la causa con su antigüedad.
- Bloquea, con su causa real y sin cero: lecturas guardadas ilegibles, registro
  de dosis o de comidas sin empezar, sin leer o ilegible, siembra ilegible,
  contexto desconocido.

### 4. Banco de medida (Diagnóstico)

`GlucoseOutcomes.bench` mide un `ForecastCandidate` contra lo que pasó, por
horizonte y contexto, junto a «se queda igual» sobre los mismos casos: error
medio absoluto, sesgo y número de casos. Lee solo los registros locales (la
siembra no tiene anclajes a los que preguntar). Hoy mide dos: «se queda igual»
y la mediana de la banda; esta última incluye en su estadística los mismos
casos sobre los que se mide, así que su error es optimista y así se anota.
Sin casos, el error es desconocido, nunca `0`. Medir un candidato no dibuja
nada: la promoción sigue al criterio 7 del plan.

### 5. Siembra desde bolus_ai

Lectura única del 2026-12-05, avisada al propietario antes de hacerla.

- **Qué se leyó:** tablas `glucose_readings` y `treatments` de la base de
  `bolus_ai` en el NAS (contenedor `bolus_db`), con `exec` sin terminal,
  `psql -X -A -t -P pager=off … </dev/null` y
  `PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=120000`.
  Solo `SELECT`. Ninguna escritura, migración ni llamada con efectos.
- **Qué salió de la base:** doce líneas, una por contexto y horizonte, con
  cuántos casos hubo de cada cambio de glucosa. Ni lecturas ni tratamientos.
  Periodo 2026-08-09 a 2026-12-05 (UTC); a +2 h, 1.100 casos justo después de
  un evento, 11.829 con evento en 3 h y 20.845 en tramo tranquilo.
- **Cómo se calculó:** lecturas con `validation_status = 'accepted'`, una por
  tramo de cinco minutos (media de las repetidas); eventos, los tratamientos
  con insulina o hidratos mayores que cero; el mismo emparejamiento a ±150 s y
  los mismos contextos que el motor.
- **Cómo llega al móvil sin pasar por el repositorio:** el resultado se guarda
  como archivo de texto `forecast-seed.txt` fuera del repositorio y se copia
  por `adb` a la carpeta privada de la app (`files/`), donde solo escribe quien
  tiene el teléfono y la compilación de depuración. La app lo importa una vez
  al abrir Inicio, Predicción o Diagnóstico, lo guarda en `forecast-seed.db` y
  borra el archivo. Cada línea lleva su total y la suma de sus cambios: una
  línea alterada se rechaza (`forecast_seed.file_check_failed`) y el archivo
  rechazado se queda donde está, con su causa en Diagnóstico.
- **Una sola vez:** `forecast-seed.db` v1 no admite una segunda siembra, ni
  cambiar o borrar la que hay (disparadores). Lleva origen `bolus_ai`, el SHA
  de `main` y el periodo, y el estado `informative_not_treatment`.
- **Sin contar dos veces:** los anclajes de Next anteriores al final del
  periodo sembrado no se cuentan; la siembra ya cubre esos momentos.
- **Origen a la vista:** la tarjeta dice cuántos casos son de `bolus_ai` y
  cuántos de Next, con su periodo; Diagnóstico los lista por contexto.

Límites de la siembra, aceptados: son casos según el registro de tratamientos
de `bolus_ai` (un evento que no se anotó allí cuenta como tramo tranquilo), y
los horarios de `treatments` se leen como UTC, igual que en la medición. La
siembra no caduca; a medida que Next acumule historia su peso relativo baja.
Retirarla exigiría una decisión del propietario y una versión nueva del
almacén.

### 6. Pantallas

- **Inicio y Predicción**, tarjeta «Glucosa futura» (sustituye al texto
  anterior), entre la gráfica de lecturas y «Lo que queda por actuar»: zona
  sombreada de ahora a +2 h, mediana como línea fina, y debajo el margen a 2 h,
  «Basado en N situaciones parecidas» con el reparto por origen y la frase «Es
  el margen en el que ha caído 8 de cada 10 veces, no una predicción de una
  cifra.» Sin etiqueta de confianza ni «Predicción IA», y sin avisos de
  política.
- Sin banda, la tarjeta dice por qué: «faltan N situaciones parecidas…» con
  cuántas hay y de dónde, o la causa del dato que falta.
- **Diagnóstico**, tarjeta «Banco de medida de la glucosa futura»: estado de la
  siembra, casos por contexto, tabla de errores, lo que se dejó sin contar,
  identidad del motor, reglas y huella.

## Arquitectura

- Motor único: `shared/bolus-engine`, `org.bolusai.engine.forecast.GlucoseOutcomes`
  (`collect`, `band`, `bench`), puro y determinista, reglas
  `glucose-outcomes-v1`. La versión del motor no cambia (`0.11.0-candidate`):
  ningún cálculo de dosis cambia. `scripts/verify.ps1` exige que siga con
  `usableForTreatment = false` y validación pendiente.
- Android: `ui/ForecastBandBlock.kt` (texto y geometría puros),
  `forecast/OutcomeSeedFile.kt` y `forecast/SqliteOutcomeSeedStore.kt`. La
  banda lee las lecturas guardadas por la presentación de la gráfica, como
  Inicio; no añade ningún consumidor del registro de Dexcom fuera de la lista
  de `verify.ps1`.
- Local: sin red. Nada se guarda al calcular la banda y nada se envía.
- Instrumentación: `OutcomeSeedGuard` impide abrir `forecast-seed.db` o tocar
  un archivo de siembra de la app durante las pruebas.
- **iOS:** el motor y el formato del archivo son comunes. El almacén está tras
  `OutcomeSeedStore`; la vía de entrada del archivo en iOS (carpeta de
  documentos de la app o importación desde Archivos) queda pendiente de
  decidir cuando exista ese cliente.

## Pruebas

- Motor, `GlucoseOutcomesTest` (19): percentiles conocidos, contexto de cada
  caso y sus límites, umbral en 19 y 20 casos, huecos, lecturas duplicadas y
  futuras, siembra y casos propios contados aparte y sin doble cuenta, banda
  fuera de escala, bloqueos por dato desconocido, banco con errores conocidos.
- Android JVM, `ForecastBandBlockTest` (10) y `OutcomeSeedFileTest` (6):
  textos, geometría y corte en 40–400, «faltan N», lectura caducada, causas,
  reparto por origen, líneas del banco, formato y comprobación del archivo,
  entrada única.
- Dispositivo, `ForecastBandDeviceTest` y `SqliteOutcomeSeedStoreDeviceTest`,
  con lecturas, siembra y registros sintéticos; nunca los de la app.
- Todos los datos de prueba son sintéticos. Ningún dato real, fila ni secreto
  está en el repositorio, en los fixtures ni en los registros.

## Reversión

Revertir el commit devuelve la tarjeta a su texto. `forecast-seed.db` queda en
el teléfono sin uso; se puede borrar con los datos de la app o dejarlo. No hay
migración de ninguna otra base ni cambio en lo que guarda un cálculo.
