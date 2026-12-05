# Medición de dos candidatos para la curva de glucosa futura (LF-015)

Fecha: 2026-12-05. Consulta exclusivamente de lectura.
Legacy fijado: `DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`,
resuelto hoy con `git ls-remote`: `main` no ha cambiado desde la
[revisión del 2026-12-03](legacy-forecast-review-2026-12-03-e48c4ab8.md).

Continúa el §7 de esa revisión. Todo lo que sigue es **comportamiento
observado** en el historial de una persona, no una regla clínica, y no es
utilizable para tratamiento.

## 1. Por qué se midió

El propietario preguntó el 2026-12-05 si hay un cálculo fiable para una curva
de predicción, porque la banda «lo que suele pasar»
([ADR 0057](../adr/0057-forecast-band-what-usually-happens.md)) «no es muy
útil»: solo distingue tres situaciones y casi siempre dibuja el mismo abanico.
Quedaban dos métodos serios sin medir:

1. **Fórmula corregida con lo observado.** La fórmula de los ajustes más la
   diferencia entre lo que esa fórmula decía para la última media hora y lo que
   pasó, llevada hacia delante (la idea de la corrección retrospectiva de Loop,
   simplificada; no es un porte de Loop ni de AndroidAPS).
2. **Modelo ajustado con su historial.** Una regresión lineal que aprende de
   sus datos cuánto cambia la glucosa según el nivel, la pendiente, la insulina
   y los hidratos.

Se le propuso medirlos ya contra los cuatro meses de `bolus_ai`, en lugar de
esperar a tener 60 días de Next, con dos cambios en el criterio de la decisión
7 del [plan](../FORECAST_CHART_PLAN.md): aceptar el historial de `bolus_ai`
como base de medida y dibujar una línea solo hasta el plazo en el que gane.
Preguntado «¿Lanzo esa medición contra el NAS con esos dos cambios en el
criterio?», respondió: «Sí, lánzala».

## 2. Cómo se hizo

Lectura de la base del NAS a través de Portainer, dentro del contenedor
`bolus_db`, sin terminal, con `psql -X -A -t -P pager=off … </dev/null` y
`PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=120000`.
Cinco consultas, todas `SELECT`: columnas de tres tablas, recuentos por estado
y tipo, y las tres de
[`scripts/shadow/forecast_personal_model.sql`](../../scripts/shadow/forecast_personal_model.sql).
No se leyó ninguna credencial ni la configuración del contenedor. **Todo el
cálculo se hizo dentro de la base y solo salieron agregados**: ninguna lectura,
tratamiento, nota ni ajuste se copió a este equipo ni al repositorio. No quedó
ningún proceso colgado.

El ajuste se hizo fuera de la base con
[`scripts/shadow/forecast_personal_fit.py`](../../scripts/shadow/forecast_personal_fit.py),
a partir de medias, desviaciones y correlaciones de unos 25.000 puntos. Ni
esos momentos ni los coeficientes están en el repositorio. Las consultas se
lanzaron una a una con los valores fijos; el archivo consolidado, tal cual, aún
no se ha ejecutado.

### 2.1 Datos

- **Lecturas:** `glucose_readings` aceptadas, una por tramo de cinco minutos
  (media de las repetidas), del 2026-08-09 al 2026-12-05.
- **Eventos:** `treatments` con insulina o hidratos mayores que cero, con
  `created_at` leído como UTC, igual que en la medición del 2026-12-03.
- **Punto de medida:** cada tramo de cinco minutos que tiene lectura 15 y 30
  min antes y lectura en el horizonte. Un hueco no se rellena.
- **Insulina e hidratos:** la tabla de actividad «Fiasp» de `curves.py`
  estirada a la duración de la insulina de los últimos ajustes guardados (leída
  dentro de la base, sin sacarla) e hidratos lineales a 4 h, como en la
  medición anterior. Solo cuentan los eventos anotados hasta el punto.
- **Contextos:** los de la banda. «Tras evento» = último evento hace 15 min o
  menos; «con evento» = entre 15 min y 3 h; «tranquilo» = ninguno en 3 h.

### 2.2 Ajuste y medida separados

- **Periodo de ajuste:** del 2026-08-09 al 2026-11-05 (25.435 puntos a 30 min).
- **Periodo de medida:** del 2026-11-06 al 2026-12-05 (8.433 puntos a 30 min),
  que el ajuste no vio.

### 2.3 Modelos

Cada modelo predice el cambio de la glucosa a 30, 60 y 120 min como una suma
de términos, con un coeficiente por término y plazo:

| Modelo | Términos |
|---|---|
| A | nivel de glucosa de ahora |
| B | A + cambio de los últimos 15 y 30 min |
| C | B + hora del día (seno y coseno, zona `Europe/Madrid`) |
| D | B + insulina que actuará e hidratos que se absorberán hasta el plazo |
| E | D + insulina que actuó e hidratos absorbidos en los últimos 30 min |
| F | E + hora del día |

B solo usa lecturas del sensor. D, E y F necesitan además el registro de dosis
y comidas.

## 3. Resultados del modelo ajustado

### 3.1 Error absoluto medio (mg/dL), periodo de medida

| Plazo | Contexto | Puntos | Se queda igual | A | B | D | E |
|---|---|---:|---:|---:|---:|---:|---:|
| 30 min | todo | 8.433 | 8,7 | 8,6 | 8,2 | 8,1 | **8,0** |
| 30 min | tras evento | 280 | 13,3 | 12,3 | 12,1 | **11,5** | 11,6 |
| 30 min | con evento | 3.002 | 10,7 | 10,3 | 9,9 | **9,8** | **9,8** |
| 30 min | tranquilo | 5.151 | 7,3 | 7,4 | 7,0 | 6,9 | **6,8** |
| 1 h | todo | 8.419 | 13,9 | 13,1 | 12,6 | 12,4 | **12,3** |
| 1 h | tras evento | 280 | 21,1 | 18,0 | 17,9 | 17,0 | **16,1** |
| 1 h | con evento | 3.002 | 16,5 | 15,3 | 14,5 | 14,4 | **14,3** |
| 1 h | tranquilo | 5.137 | 11,9 | 11,6 | 11,2 | 10,9 | **10,8** |
| 2 h | todo | 8.397 | 20,7 | 17,4 | 17,2 | **17,0** | **17,0** |
| 2 h | tras evento | 280 | 26,8 | 20,3 | **19,6** | 19,7 | **19,6** |
| 2 h | con evento | 3.000 | 25,4 | 20,8 | 19,9 | **19,7** | 19,8 |
| 2 h | tranquilo | 5.117 | 17,6 | 15,3 | 15,4 | **15,2** | **15,2** |

C no mejora a B en ninguna fila y F queda a 0,3 mg/dL o menos de E: la hora
del día no aporta. B, D y E mejoran a «se queda igual» en los tres plazos y en los tres
contextos. A no llega a 30 min en tramo tranquilo.

La mejora se mantiene fuera del periodo de ajuste. Error cuadrático medio de
«se queda igual» y de B: 11,0 y 9,9 a 30 min, 17,5 y 15,0 a 1 h, 26,8 y 20,2 a
2 h en el ajuste; 12,8 y 11,9, 19,9 y 17,6, 28,6 y 22,7 en la medida.

### 3.2 Margen de 8 de cada 10 veces

Percentiles 10 y 90, en mg/dL, del cambio real (lo que dibuja hoy la banda) y
de lo que el modelo B deja sin explicar (real menos predicho):

| Plazo | Contexto | Cambio real | Alrededor de B |
|---|---|---|---|
| 30 min | todo | −13…+13 | −12…+12 |
| 1 h | todo | −22…+21 | −20…+17 |
| 1 h | tras evento | −15…+50 | −11…+39 |
| 1 h | con evento | −25…+26 | −21…+22 |
| 1 h | tranquilo | −20…+17 | −19…+12 |
| 2 h | todo | −34…+32 | −28…+22 |
| 2 h | tras evento | −21…+58 | −23…+33 |
| 2 h | con evento | −41…+40 | −33…+28 |
| 2 h | tranquilo | −28…+25 | −27…+17 |

A 2 h el margen pasa de 66 a 50 mg/dL de ancho en el conjunto, y de 79 a 56
tras un evento.

### 3.3 Sesgo e hipoglucemias

- **Sesgo de B a 2 h:** +4,7 mg/dL en el conjunto (+6,0 en tramo tranquilo,
  −5,1 tras un evento). El modelo tira hacia el nivel habitual del periodo de
  ajuste y en el mes medido la glucosa estuvo algo más baja.
- **Hipoglucemias:** la glucosa real estuvo por debajo de 70 mg/dL en 19 de
  unos 8.400 puntos de cada plazo (0,2 %). B anunció 21 a 30 min (ocurrió 1),
  13 a 1 h (ninguna) y 4 a 2 h (ninguna): menos del 0,3 % de los pronósticos
  es una hipo que no ocurre. **No anunció 18 de las 19 reales a 30 min ni
  ninguna a 1 y 2 h.** Los demás modelos, parecido.

## 4. Resultados de la fórmula corregida

Solo los puntos del 2026-11-14 al 2026-12-05, que tienen la sensibilidad y el
ratio que `bolus_ai` guardó en cada momento (`ml_training_data_v2.active_params`).
Error absoluto medio en mg/dL:

| Plazo | Contexto | Puntos | Se queda igual | Fórmula | Fórmula corregida | B | E |
|---|---|---:|---:|---:|---:|---:|---:|
| 30 min | todo | 6.112 | 8,9 | 13,6 | 12,2 | 8,4 | **8,1** |
| 30 min | tras evento | 208 | 14,1 | 21,7 | 17,8 | 12,8 | **12,1** |
| 30 min | con evento | 2.231 | 10,9 | 21,9 | 16,8 | 10,1 | **9,9** |
| 30 min | tranquilo | 3.673 | 7,4 | 8,0 | 9,0 | 7,1 | **6,8** |
| 1 h | todo | 6.105 | 14,4 | 23,6 | 22,3 | 13,1 | **12,7** |
| 1 h | tras evento | 208 | 22,1 | 22,7 | 20,3 | 18,8 | **16,4** |
| 1 h | con evento | 2.231 | 16,9 | 41,1 | 35,2 | 14,7 | **14,5** |
| 1 h | tranquilo | 3.666 | 12,4 | 12,9 | 14,5 | 11,7 | **11,4** |
| 2 h | todo | 6.093 | 21,3 | 37,4 | 37,5 | 17,9 | **17,8** |
| 2 h | tras evento | 208 | 28,0 | 56,7 | 63,3 | 20,0 | **19,9** |
| 2 h | con evento | 2.231 | 26,2 | 66,0 | 64,0 | **20,3** | **20,3** |
| 2 h | tranquilo | 3.654 | 17,9 | 18,8 | 19,8 | 16,3 | **16,1** |

- La corrección ayuda a la fórmula a 30 min (13,6 → 12,2) y nada a 2 h. Sigue
  por detrás de «se queda igual» salvo a 1 h justo después de un evento.
- Sesgo a 2 h con un evento en 3 h: −47 mg/dL la fórmula, −36 la corregida.
- Hipos anunciadas que no ocurrieron a 2 h: 1.067 de 6.093 pronósticos
  (17,5 %) la fórmula y 1.019 (16,7 %) la corregida; a 1 h, 8,8 % y 8,5 %.
- La corrección sola, sin fórmula, tampoco: 14,4, 21,2 y 27,3 mg/dL.

## 5. Conclusiones

1. **La fórmula corregida se descarta.** Corregirla con lo observado no arregla
   que anuncia bajadas que no llegan.
2. **El modelo ajustado gana a «se queda igual»** en los tres plazos y los tres
   contextos, con datos que no vio. La mejora es modesta: unos 0,5 mg/dL de
   error medio a 30 min (6 %), 1,3 a 1 h (9 %) y 3,5 a 2 h (17 %) con el modelo
   B; tras un evento, 3 mg/dL a 1 h y 7 a 2 h.
3. **Casi toda la mejora sale de las lecturas del sensor.** Dos cosas: la
   pendiente reciente se mantiene un rato, y la glucosa tiende a volver a su
   nivel habitual (a 2 h, el nivel de ahora explica por sí solo algo más de un
   tercio de la variación del cambio). El registro de dosis y comidas añade
   poco: entre 0,2 y 0,3 mg/dL en el conjunto, y hasta 1,8 a 1 h justo después
   de un evento.
4. **No sirve para simular un bolo.** Los coeficientes de la insulina y de los
   hidratos no son su efecto: en este historial la insulina y los hidratos van
   juntos y se compensan, y la insulina pasada y la futura están correlacionadas
   (hasta 0,9 a 30 min). La decisión 8 del plan no cambia.
5. **No predice hipoglucemias.** Casi nunca anuncia una y se le escapan las
   reales. Cumple el corte de hipos falsas de la decisión 7 porque casi no
   anuncia ninguna, no porque las acierte.

## 6. Límites

- Una sola persona, cuatro meses, con buen control y un 0,2 % de puntos por
  debajo de 70 mg/dL.
- Los puntos de cinco minutos consecutivos no son independientes: la muestra
  efectiva es del orden de los días y las comidas, no de los 8.400 puntos.
- Un mes de medida. El sesgo de +4,7 mg/dL a 2 h indica que el nivel habitual
  se mueve: un modelo en el teléfono tendría que reajustarse con datos
  recientes.
- La duración de la insulina es la de los últimos ajustes para todo el periodo.
- El ajuste minimiza el error cuadrático y la medida es el error absoluto.
- «Se queda igual» falla aquí menos que en la medición del 2026-12-03 (8,7,
  13,9 y 20,7 frente a 11, 16 y 23 mg/dL). No son los mismos puntos: aquella
  partía de la glucosa que `bolus_ai` tenía guardada en cada pronóstico
  (`ml_training_data_v2.bg_mgdl`) y esta de la lectura del propio tramo, con
  lecturas 15 y 30 min antes. La diferencia no se ha investigado.
- Un evento anotado más tarde con una hora anterior cuenta como sabido en su
  momento. No afecta a B, que no usa eventos.

## 7. Qué queda por decidir

Dibujar la línea de un modelo como B exige su propio ADR (decisión 7 del plan)
y resolver, entre otras cosas, de dónde salen los coeficientes en el teléfono
(sembrados desde `bolus_ai` una vez, o ajustados con los registros de Next) y
cómo se reajustan. Esta medición no dibuja nada ni cambia el motor.

Resuelto el mismo día en el [ADR 0076](../adr/0076-glucose-trend-line.md): se
ajustan en el teléfono con los registros de Next y se reajustan con cada
lectura del historial; de esta medición no se copió ningún coeficiente.
