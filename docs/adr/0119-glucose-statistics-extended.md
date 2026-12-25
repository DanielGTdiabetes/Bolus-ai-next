# ADR 0119: «Estadísticas» con tiempo por debajo de 54, variabilidad, HbA1c estimada y horas del día

- Estado: **aceptado e implementado el 2026-12-25** (pruebas del módulo y JVM en verde; prueba de dispositivo escrita, sin
  ejecutar en el Pixel)
- Fecha: 2026-12-25
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, que tras leer la lista de propuestas pidió «prepara para hacerlas todas» y había
  descartado los informes; Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Son cifras sobre lecturas pasadas con definiciones publicadas; no entran en
  ningún cálculo, dosis, aviso ni predicción (`candidate_rule_not_treatment_authority`, `usableForTreatment = false`)
- Amplía: ADR 0060, cuyas cifras, textos, límites y 23 vectores no cambian

## Fuentes

Comprobadas el 2026-12-25 en PubMed y en el texto completo de PMC:

- **Consenso internacional**: Battelino y otros, *Diabetes Care* 2019;42(8):1593-1603,
  <https://doi.org/10.2337/dci19-0028>, tabla 2. Hipoglucemia de nivel 2: menos de 54 mg/dL. Coeficiente de variación: 36 % o
  menos. Periodo suficiente: 14 días con el 70 % de los datos.
- **GMI**: Bergenstal y otros, *Diabetes Care* 2018;41(11):2275-2280, <https://doi.org/10.2337/dc18-1581>.
  GMI (%) = 3,31 + 0,02392 × glucosa media en mg/dL. El artículo pide al menos 10 días y prefiere 14 o más, sin fijar
  cobertura; los 14 días con el 70 % son del consenso, la condición más exigente.

## Decisión

Para los periodos que ya había (24 h, 7, 14 y 30 días) y solo en pantalla: sin informe, PDF, CSV, exportación ni envío.

1. **Por debajo de 54 mg/dL**: porcentaje y número de lecturas. 54 es una definición del consenso, no un límite de la
   persona: se muestra siempre y no rellena ningún límite. Los límites declarados siguen igual y los que faltan lo dicen.
2. **Variabilidad (CV)** = desviación típica ÷ media × 100, con un decimal. La desviación es la **muestral (n − 1)**: las
   lecturas son una muestra de la glucosa del periodo, y con una sola lectura no existe, así que la cifra dice «hace falta
   más de una lectura» y no un 0 % que parecería estabilidad. El consenso no fija cuál; con las 288 lecturas de un día la
   diferencia con la poblacional es de 0,06 puntos en un 36 %. La referencia («36 % o menos») va en la misma línea y solo en un
   periodo suficiente, porque es la del consenso para ese periodo.
3. **HbA1c estimada (GMI)**, con un decimal, desde la media sin redondear. Solo con 14 días o más y el 70 % del periodo
   cubierto; si no, la causa: «hacen falta 14 días con el 70 % de lecturas; hay N %», o de cuánto es el periodo. La
   cobertura es la del ADR 0060 (tiempo fuera de los huecos de más de 7 minutos), redondeada hacia abajo.
4. **Por horas del día**: cuatro tramos fijos en hora local, 0–6, 6–12, 12–18 y 18–24 h. Son constantes de presentación, no
   parámetros clínicos. Cada uno con media, en rango y por encima si hay rango declarado, por debajo del límite de la persona
   y de 54, número de lecturas y cobertura del tiempo de ese tramo. Un tramo sin lecturas lo dice y no enseña ninguna cifra.
   - La zona es la que ya usa la pantalla. El día del cambio de hora el tramo 0–6 dura 5 o 7 horas y su cobertura se mide
     sobre esa duración; la hora repetida es toda de la noche.
   - Una lectura de las 06:00 en punto es del tramo 6–12.
5. **Barra de rangos**, de menos a más: menos de 54, de 54 al rango, en rango, por encima y muy altas. Una grande del periodo
   con su leyenda y una pequeña por tramo. Usa los colores de la gráfica (rojo, verde y naranja); los dos extremos van
   rayados, de modo que el orden, el rayado y el texto dicen lo mismo que el color. Las partes no se solapan:
   - con un rango que empieza en 54 o menos, todo lo que queda por debajo es una sola parte;
   - un límite de «muy altas» sin declarar, o dentro del rango, no tiene parte propia;
   - sin rango declarado no hay barra: se dice la causa;
   - una parte con lecturas nunca es más fina que 4 dp, para que se vea; la cifra exacta es la del texto.
6. Solo resultados: sin patrones, consejos ni cambios sugeridos de ratio, sensibilidad o basal.

## Técnica

- `ComputeGlucoseStatsDetail` (`shared/dexcom-g7-payload`, `GlucoseStatisticsDetail.kt`): funciones puras nuevas, sin reloj ni
  zona; `ComputeGlucoseStatistics` no cambia. Cuenta las mismas lecturas (repetidas y en conflicto quedan fuera). El GMI y las
  sumas de la desviación se hacen con enteros; los porcentajes usan el redondeo a la décima del ADR 0060, empates al par.
- La plataforma da los tramos con su zona (`DayBlockSpans`, `java.time`): cubren el periodo entero, en orden y sin huecos; si
  no, la regla los rechaza. iOS dará los suyos.
- `GlucoseStatsDetailText` compone los textos, `RangeShareBar` y `GlucoseStatsDetailViews` dibujan. Los tramos van en una
  columna, o en dos desde 600 dp de ancho (Pixel desplegado) salvo con letra grande.
- Las cifras se calculan una vez por lectura del registro o cambio de límites (`GlucoseStatsModel.figures`), no en cada
  repintado. La lectura del registro sigue donde estaba.
- Lector de pantalla: la barra del periodo dice todas sus cifras y su leyenda calla; las barras pequeñas callan porque sus
  cifras siguen en texto; «0–6 h» se lee «De 0 a 6 horas».
- Nada se guarda ni se envía.

## Límites

- El GMI estima por la media; puede no coincidir con la HbA1c del laboratorio.
- 14 días completos no llegan al 70 % de 30: en ese caso la cifra está en «14 días».
- El tiempo por debajo o en rango es la proporción de lecturas, como en el ADR 0060, no de minutos.

## Pruebas

- **Módulo** (`GlucoseStatisticsDetailTest`): límite estricto de 54, empates de redondeo, desviación muestral, lecturas
  iguales, una sola lectura, la tabla del artículo del GMI y sus empates, el 70 % exacto y un milisegundo menos, partes que
  suman todas las lecturas con cualquier límite, tramos con huecos y sin lecturas, repetidas fuera. `GlucoseStatisticsTest`
  sigue con sus 23 vectores.
- **JVM** (`GlucoseStatsDetailScreenTest`): textos y causas, líneas anteriores intactas, días de 23 y 25 horas en Madrid,
  tramos en seis zonas, anchos de la barra, columnas, cálculo único por lectura y 8.640 lecturas de 30 días.
- **Dispositivo** (`GlucoseStatsDeviceTest`): cifras, barra y tramos con y sin rango, HbA1c en 14 días y la barra dibujada en
  tema claro y oscuro. Compilada, sin ejecutar.
