# ADR 0076: «Glucosa futura» — línea de tendencia ajustada con las lecturas del teléfono

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase y criterio de aceptación: fase 4 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md) (un modelo que cumple
  el criterio pasa a dibujarse); LF-015
- Responsables de decisión: el propietario. Preguntó si hay un cálculo fiable
  para la curva porque la banda «no es muy útil», autorizó la medición («Sí,
  lánzala», decisión 9 del plan) y, vistos los resultados, pidió: «Apliquemos lo
  en la app». Claude lo técnico (delegación de 2026-11-28)
- Evidencia: [medición del 2026-12-05](../audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md)
  sobre cuatro meses de `bolus_ai`, modelo B
- Evidencia clínica requerida: ninguna regla de dosis. La línea es informativa
  (`GlucoseTrendRules.VALIDATION = "pending"`, `usableForTreatment = false`) y
  no entra en ningún cálculo
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura. Para
  este cambio no se leyó la base de datos de producción ni se copió de ella
  ningún coeficiente

## Contexto

La banda «lo que suele pasar» (ADR 0057) enseña el margen histórico alrededor
de la glucosa de ahora y su mediana apenas se mueve de «se queda igual». Las
fórmulas de insulina e hidratos fallan más que no decir nada (ADR 0063) y
corregirlas con lo observado tampoco ayuda. La medición del 2026-12-05 encontró
un único candidato que gana a «se queda igual» a 30, 60 y 120 min en los tres
contextos, con un mes que su ajuste no vio: una recta por plazo sobre tres datos
que la propia lectura ya trae, el nivel de ahora y el cambio de los últimos 15 y
30 min. Con la decisión 9 cumple el criterio para dibujarse.

## Decisión

### 1. La línea

`engine.forecast.GlucoseTrend` (reglas `glucose-trend-v1`) ajusta, para cada
plazo de 30, 60, 90 y 120 min:

```text
cambio de glucosa = constante + a × glucosa de ahora
                  + b × cambio de los últimos 15 min
                  + c × cambio de los últimos 30 min
```

por mínimos cuadrados. Recoge dos cosas: que el cambio reciente continúa un
rato y que la glucosa tiende a volver a su nivel habitual. La línea se dibuja
desde la lectura actual, en su propia hora, con el margen en el que ha caído 8
de cada 10 veces lo que de verdad pasó respecto a lo que la línea decía.

### 2. Se ajusta en el teléfono, con sus lecturas

Los coeficientes no se copian de `bolus_ai` ni se guardan en el repositorio:
el motor los calcula con las lecturas que el teléfono ya tiene guardadas. Así
no depende de NAS ni de Render, no hace falta otra lectura de la base de
producción, ningún dato personal entra en el código y la línea sigue al
propietario si su nivel habitual cambia (la medición vio que se desplaza de un
mes a otro). La siembra de la banda no interviene: guarda cambios agregados, no
lecturas.

- **Ventana:** las lecturas de los últimos 90 días
  (`GlucoseTrendRules.FIT_WINDOW_MS`). La medición ajustó con 88 días y midió
  los 30 siguientes.
- **Mínimo:** 2.016 casos en cada plazo, una semana de lecturas cada 5 min
  (`MIN_CASES`). Con menos no hay línea y la tarjeta dice cuántos días hay.
- **Margen:** percentiles 10 y 90 (decisión 3 del plan) de lo que pasó menos lo
  que la línea decía. El del contexto de ahora (justo después de una dosis o
  comida, con una en 3 h, tramo tranquilo) cuando ese contexto tiene al menos
  20 casos (decisión 4) en los cuatro plazos; si no, o si los registros no
  permiten saber el contexto, el de todos los casos. Diagnóstico enseña el
  margen de cada situación.
- Las lecturas con hora repetida o futura, las anteriores a la ventana, las
  anclas sin lectura 15 o 30 min antes y los plazos sin lectura se cuentan y
  no se usan. Un hueco no se rellena.

La ventana de 90 días y el mínimo de una semana son umbrales estadísticos que
fija Claude, no reglas clínicas, y el propietario puede revisarlos.

### 3. Nada se inventa

- Sin glucosa actual vigente, sin la lectura de hace 15 o de hace 30 min, sin
  lecturas legibles o con lecturas que no varían lo bastante para ajustar, no
  hay línea: la tarjeta muestra la banda de antes y la causa real.
- Los coeficientes son estadística descriptiva de las lecturas. No entra
  ninguna dosis, comida, sensibilidad ni ratio, y la línea no entra en el
  bolo, en el IOB ni en ningún aviso.
- Nada se redondea ni se recorta en el motor; la pantalla corta en 40–400
  mg/dL y lo dice.

### 4. Lo que la línea no hace

- **No anuncia hipoglucemias.** En la medición anunció muy pocas y dejó sin
  anunciar casi todas las que ocurrieron. Lo dice Diagnóstico; la tarjeta no
  (§5).
- **No sirve para simular un bolo.** No cuenta dosis ni comidas; los
  coeficientes que la medición probó para ellas no son causales. La decisión 8
  del plan no cambia: «¿Y si…?» y «Con este bolo» siguen enseñando lo que
  queda por actuar, no glucosa.
- La mejora es modesta: en la medición, un 6 % menos de error a 30 min, un 9 %
  a 1 h y un 17 % a 2 h, con el margen a 2 h un cuarto más estrecho.

### 5. Pantalla

La tarjeta «Glucosa futura» de Inicio y de Predicción dibuja la línea con su
margen cuando la hay y debajo dice solo la estimación: «Hacia dónde va: a las
2 h, alrededor de N mg/dL; 8 de cada 10 veces ha quedado entre A y B.»

Decisión del propietario del 2026-12-05, al verla en el Pixel: «Sobra la
mayoria de texto que hay debajo de la grafica, conq ue diga la estimacion el
resto sobra». La primera versión añadía de qué situaciones es el margen, con
cuántas lecturas se ajustó y que no cuenta dosis ni comidas ni anuncia
hipoglucemias; todo eso pasa a Diagnóstico. Un corte por salirse de la escala
se marca en la propia gráfica. Es una decisión de presentación: no cambia el
motor ni lo que la línea es.

Decisión del propietario del 2026-12-06 (ADR 0077): tampoco se dice el margen
(«8 de cada 10 veces ha quedado entre A y B… no aporta nada»). El texto queda
en «Hacia dónde va: a las 2 h, alrededor de N mg/dL.»; el margen sigue
dibujado y en Diagnóstico.

Cuando no la hay, la tarjeta es la banda del ADR 0057, sin cambios, más una
línea con la causa («Sin línea de tendencia: …»). La causa no se repite si la
banda ya la nombra. Sin avisos de política (decisión del 2026-11-28).

El ajuste recorre hasta 90 días de lecturas: se calcula fuera del hilo
principal, una vez por lectura del historial, y mientras llega el primero la
tarjeta es la banda.

### 6. Diagnóstico

El banco de medida añade al final qué usa y qué no hace la línea (no usa
dosis, comidas ni ajustes y no anuncia hipoglucemias), el ajuste de cada plazo
(casos, constante, a, b, c y margen), el margen a 2 h de cada situación y la
misma línea **medida donde su ajuste no ve**: se ajusta
sin el último cuarto del periodo (`HOLDOUT_PERCENT`) y se mide en ese cuarto
junto a «se queda igual», con el mismo formato que las fórmulas candidatas. Es
la comprobación permanente del criterio de la decisión 7 con los datos de Next:
si la línea deja de ganar, se ve ahí.

## Consecuencias

- La versión del motor no cambia (`0.11.0-candidate`): se añade un resultado
  informativo; ningún cálculo, huella ni auditoría existente cambia.
- No hay persistencia nueva: el ajuste se recalcula a partir de las lecturas.
- iOS: todo está en `shared/bolus-engine` (común); un cliente iOS solo tiene
  que darle sus lecturas guardadas y dibujar el resultado.
- `scripts/verify.ps1` exige en `GlucoseTrend.kt` las marcas de resultado
  informativo, como en el resto de reglas del pronóstico.

## Pruebas

- `GlucoseTrendTest` (motor, 9): una serie sintética con respuesta exacta en
  los cuatro plazos, propiedades de mínimos cuadrados con una serie sin
  respuesta exacta, un caso por debajo del mínimo, lecturas que no varían o
  ilegibles, ventana y exclusiones, la línea y su margen por contexto, cada
  bloqueo de la línea, el candidato del banco y la huella.
- `ForecastBandBlockTest` (JVM): la tarjeta con la línea y solo la
  estimación, la banda con la causa cuando no hay línea y las líneas de
  Diagnóstico.
- `ForecastBandDeviceTest` (teléfono): la línea en Inicio y en Predicción y su
  ajuste en Diagnóstico con una semana de lecturas sintéticas; con pocas
  lecturas, la banda de antes y la causa.

## Pendiente

- Releer en Diagnóstico la medida con las lecturas de Next cuando haya varias
  semanas: la evidencia de hoy es del historial de `bolus_ai`.
- Un aviso de hipoglucemia necesita otro modelo; este no lo es.
