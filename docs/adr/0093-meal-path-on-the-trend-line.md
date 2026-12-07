# ADR 0093: «Glucosa futura» — recorrido de la última comida sobre la línea de tendencia

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase y criterio de aceptación: fase 4 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md) (un modelo que mejora la
  línea en el periodo que su ajuste no ve pasa a dibujarse); LF-015
- Responsables de decisión: el propietario, con las respuestas que se citan
  abajo. Claude lo técnico (delegación de 2026-11-28)
- Evidencia: [respuesta a las comidas](../audit/legacy-meal-response-2026-12-07-e48c4ab8.md),
  §6 a §9, sobre el historial de `bolus_ai`
- Evidencia clínica requerida: ninguna regla de dosis. El recorrido es
  informativo (`MealPathRules.VALIDATION = "pending"`,
  `usableForTreatment = false`, reglas `meal-path-v1`) y no entra en ningún
  cálculo
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura. Este
  cambio no lee la base de producción; la siembra se calculó en la medición y
  llega como archivo de agregados que no está en el repositorio

## Contexto

La línea de tendencia (ADR 0076) solo mira las lecturas: el nivel de ahora y el
cambio de los últimos 15 y 30 min. La segunda medición del 2026-12-07 (§6 del
informe) vio que, una hora después de una comida, falla más que «se queda
igual», y que sumarle el recorrido típico de la franja de la comida la mejora.

Preguntado «¿Lo aplico a la gráfica sembrando los recorridos desde `bolus_ai`,
o espero a tener tres semanas de registros de Next?», el propietario respondió:
«Sí, siembra».

Antes de construirlo, al ver que el recorrido era el mismo para cualquier
comida de la franja, objetó: «me da la sensación que estamos haciendo una
predicción postiza y falsa, para nada real del momento, le da igual que
desayune un vaso de leche como si me como un plato de espaguetis». La cuarta
lectura (§8) midió si la subida depende de los hidratos de esa comida, y a la
pregunta «¿Hago esa última medición y lo construyo con los hidratos de la
comida, o lo dejamos como está?» respondió: «Sí, constrúyelo».

### Evidencia

Ajuste con el periodo A (2026-08-09…2026-11-05) y medida en el periodo B, desde
el 2026-11-06 (92 comidas). Error absoluto medio en mg/dL:

| Plazo | Se queda igual | Línea | + recorrido | + hidratos |
|---|---:|---:|---:|---:|
| 30 min | 10,4 | 9,8 | 8,9 | 8,9 |
| 60 min | 16,1 | 14,6 | 12,4 | 12,2 |
| 120 min | 24,2 | 19,8 | 17,5 | 17,1 |

Solo comidas de 40 g o más (11 en el periodo B), línea / + recorrido /
+ hidratos:

| Plazo | Línea | + recorrido | + hidratos |
|---|---:|---:|---:|
| 30 min | 19,7 | 18,1 | 17,5 |
| 60 min | 26,6 | 23,4 | 21,1 |
| 120 min | 29,3 | 29,1 | 26,7 |

- En la primera media hora tras una comida de 40 g o más, a 60 min: 41,3 la
  línea, 26,7 con el recorrido y 19,7 con los hidratos.
- En las comidas de menos de 20 g el término de hidratos no cambia nada (9,6 →
  9,7).
- Pendiente por cada 10 g a 60 min, por tramo desde la comida: +4,1, −0,3,
  −3,7, −1,7, +1,5 y +2,3 mg/dL. Con todos los tramos juntos sale +0,4: **no se
  puede juntar por tramos**, porque con más hidratos la glucosa sube más al
  principio y baja más después.

## Decisión

### 1. El recorrido

`engine.forecast.MealPath` (reglas `meal-path-v1`) agrupa cada lectura que
tiene una comida con hidratos anotados en las 3 h anteriores por:

- **franja** de la comida según su hora local: desayuno de 5 a 11 h, comida de
  11 a 17 h y cena el resto (`MealSlot`);
- **tramo** desde la comida, de 30 en 30 min: 0, 30, 60, 90, 120 y 150 min;
- **plazo**: 30, 60, 90 y 120 min, los de la línea.

En cada celda suma lo que la línea necesita para medirse contra lo que pasó:
lecturas, comidas, cambio real, nivel, cambio de 15 y de 30 min, hidratos, su
cuadrado y sus productos con el cambio, el nivel y los dos cambios recientes.
Con esas sumas y la línea que el teléfono ajustó:

```text
recorrido de la celda = media de (cambio real − lo que la línea decía)
pendiente del tramo y plazo = Σ covarianza(hidratos, residuo) / Σ varianza(hidratos)
                              (sumadas sobre las tres franjas)
se suma = recorrido + pendiente × (hidratos de esta comida − hidratos habituales de la celda)
```

La pendiente va **por tramo y plazo, con las franjas juntas**, como en la
medición (§9.1), y solo con las celdas que tienen 20 comidas o más. Los
hidratos habituales de la celda son la media de los de sus lecturas.

### 2. Cuándo se suma

Solo con la línea dibujada (ADR 0076) y cuando la **última comida** anotada
antes de la lectura actual cumple todo:

- es de las últimas 3 h y el registro de comidas lo cubre;
- sus hidratos se leen y son más de 0 g;
- no hay otra comida anotada a la misma hora;
- se conoce su hora local con la zona horaria de los ajustes (la del motor del
  bolo, nunca la del teléfono por defecto);
- su celda tiene 20 comidas o más (decisión 4 del plan) en **los cuatro
  plazos**, y los hidratos de las celdas varían lo bastante para la pendiente.

Si algo falta, la línea es la de antes, sin cambio, y Diagnóstico dice la
causa. Nunca se suma un recorrido parcial ni se suponen 0 g o los hidratos
habituales.

### 3. La siembra

Como la banda (ADR 0057), se siembra una vez con agregados del historial de
`bolus_ai` («Sí, siembra»):

- Archivo `meal-path-seed.txt`, fuera del repositorio, copiado a los archivos
  de la app. Cabecera `bolus-ai-next-meal-path-seed 1`, líneas `origin`,
  `source`, `period`, una línea `path` por celda (franja, tramo, plazo,
  comidas, lecturas y las diez sumas, todas enteras) y una línea `check` con el
  número de celdas y las sumas de tres columnas. Un archivo alterado, con una
  línea de más o sin `check` se rechaza con su código y su línea y se queda
  donde está.
- Se importa al abrir Inicio, Predicción o Diagnóstico a `meal-path-seed.db`
  v1 y se borra. La base no admite otra siembra ni cambiar o borrar la que
  tiene (disparadores), `synchronous=FULL` y una transacción. Entra en la copia
  local (ADR 0070); el archivo de entrada no.
- Las lecturas propias **hasta el final del periodo de la siembra** no se
  cuentan, para que ningún momento cuente dos veces. Diagnóstico separa las
  comidas de Next de las importadas.
- En pantalla, el origen se enseña como dato: «origen X · ref. …» con su
  periodo (ADR 0078).

### 4. Pantalla

La tarjeta «Glucosa futura» no cambia de texto: sigue diciendo «Hacia dónde
va: a las 2 h, alrededor de N mg/dL.» (ADR 0076 y 0077). Solo se mueve la
línea, y con ella N. El margen dibujado es el de la línea, **recentrado** en la
línea movida.

Las celdas se calculan fuera del hilo principal, una vez por lectura del
historial, estado de los dos registros y ajustes, y se guardan hasta la
siguiente; mientras llega la primera, la línea es la de antes.

### 5. Diagnóstico

Al final del banco, tras la línea de tendencia:

- qué hace y qué no hace el recorrido;
- la siembra: origen, referencia, periodo y fecha de importación, o que no
  hay, o por qué no se pudo leer, y si un archivo en espera se importó o se
  rechazó;
- comidas de Next y su periodo, tramos con 20 comidas o más y cuántos lo
  tienen ya con la siembra sola; lo que no se cuenta y por qué;
- **«Recorrido ahora»**: si se suma, con franja, tramo, comidas (de Next e
  importadas), hidratos de la comida frente a los habituales y lo que suma a
  2 h; o «no se suma» y la causa real en palabras;
- la línea con el recorrido **medida en el último cuarto del periodo**, que su
  ajuste no ve, junto a «se queda igual» (candidato
  `trend_meal_path_holdout`); antes del final de la siembra mide la línea sin
  recorrido, para no darse ventaja;
- reglas y huella.

Sin avisos de política ni nombres del proyecto en los textos.

## Lo que no hace

- **No cuenta la dosis, la grasa ni la proteína.** La medición del día (§3)
  vio que la fórmula con dosis no se puede validar con un historial en el que
  la dosis es siempre la calculada para la comida.
- **No anuncia hipoglucemias** ni enciende ningún aviso: el aviso de
  hipoglucemia prevista tras la dosis (ADR 0087) sigue parado.
- **No simula un bolo** ni otra comida: la decisión 8 del plan no cambia.
- No entra en el bolo, el IOB, el COB ni la huella de ningún cálculo.

## Límites

- 24 comidas de 40 g o más en cuatro meses (11 en el mes de medida), casi
  todas al mediodía. La mejora de contar los hidratos descansa en ellas.
- Algunas celdas por franja empeoran: cada franja tiene unas 30 comidas.
- El plazo de 90 min no se midió; se dibuja con la misma regla que los demás.
- Una sola persona.
- **Extrapolación:** una comida mucho mayor o menor que las del historial
  mueve la línea en proporción con la pendiente medida, fuera de lo observado.
  No se recorta: el motor no redondea ni recorta (ADR 0076) y la pantalla corta
  en 40–400 mg/dL y lo marca.
- **Margen recentrado:** el margen se midió para la línea sin recorrido; con
  él se desplaza, no se vuelve a medir.
- Las sumas de la siembra se redondearon a enteros en la consulta; eso puede
  añadir una varianza de hidratos mínima que no existía.
- El recuento de comidas de una celda que junta siembra y registros propios
  puede contar dos veces una comida cuyas lecturas quedan a los dos lados del
  final del periodo de la siembra. Solo afecta al recuento que se muestra y
  al mínimo de 20; no a las sumas.
- Las franjas por hora fija (5, 11 y 17 h) son las de la medición, no una
  regla clínica.

## Consecuencias

- La versión del motor no cambia: se añade un resultado informativo; ningún
  cálculo, huella ni auditoría existente cambia. `TrendOutcome.Drawn` gana dos
  campos opcionales (`mealPath`, `mealPathCause`); sin recorrido, la línea es
  byte a byte la de antes.
- Persistencia nueva: `meal-path-seed.db` v1, en la copia local, en Estado y
  en la guarda de instrumentación (`MealPathSeedGuard`).
- `scripts/verify.ps1` exige en `MealPath.kt` las marcas de resultado
  informativo y lista la nueva prueba de dispositivo.

## iOS

Todo el cálculo está en `shared/bolus-engine` (común). Un cliente iOS da sus
lecturas guardadas, el registro de comidas, la hora local de los ajustes y la
siembra leída de su propio almacén, y dibuja la línea que devuelve el motor. El
formato del archivo de siembra es texto plano y no depende de Android; el
almacén SQLite se reescribiría con el mismo esquema.

## Pruebas

- `MealPathTest` (motor): celdas, recorrido y pendiente por tramo y plazo con
  datos sintéticos, siembra y periodo excluido, cada causa de no sumar, el
  candidato del banco y la huella; `GlucoseTrendTest` sin cambios.
- `MealPathSeedFileTest` (JVM): el archivo válido, cada rechazo con su línea,
  la comprobación, la importación única, el archivo rechazado que se queda y
  las sumas enteras.
- `ForecastBandBlockTest` (JVM): la línea movida con la tarjeta diciendo lo
  mismo, sin zona horaria o con hidratos ilegibles no se suma, la lectura de
  los hidratos y las líneas de Diagnóstico con sus causas.
- `LocalBackupStoresTest` y `BackupRegistryCoverageTest`: el almacén nuevo en la
  copia y el archivo de entrada fuera.
- `SqliteMealPathSeedStoreDeviceTest` y `ForecastBandDeviceTest` (teléfono):
  el almacén sobre un archivo sintético, sus disparadores, la guarda, y el
  recorrido en Diagnóstico con una siembra sintética inyectada.

## Reversión

Revertir los commits devuelve la línea de tendencia del ADR 0076 sin cambios.
`meal-path-seed.db` queda en el teléfono sin que nada lo lea; se puede borrar
con los datos de la app o dejarlo. La siembra no se reimporta sola: haría falta
volver a copiar el archivo.
