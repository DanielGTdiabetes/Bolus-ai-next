# Respuesta a las comidas y pronóstico que cuente la dosis (LF-015)

Fecha: 2026-12-07. Consulta exclusivamente de lectura.
Legacy fijado: `DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`,
resuelto hoy con `git ls-remote`: `main` no ha cambiado desde la
[medición del 2026-12-05](legacy-forecast-candidates-2026-12-05-e48c4ab8.md).

Continúa esa medición. Todo lo que sigue es **comportamiento observado** en el
historial de una persona, no una regla clínica, y no es utilizable para
tratamiento.

## 1. Por qué se midió

El aviso de hipoglucemia prevista tras la dosis (ADR 0087, decisión 5) y la
línea de glucosa «con este bolo» (ADR 0068) están parados porque ninguna
fórmula que cuente la dosis acierta más que «la glucosa se queda igual». La
medición del 2026-12-03 apuntó una causa: la insulina puesta supera a la que
corresponde a los hidratos anotados y la glucosa no baja. Quedaba por
comprobar si un ratio «observado» (el que describe lo que pasó de verdad en
cada franja) arregla la fórmula, y de paso si de ahí sale una sugerencia de
ratio fiable.

El propietario lo autorizó el 2026-12-07. Preguntado «¿Empiezo por el análisis
de la respuesta a las comidas, midiendo contra el historial de `bolus_ai` en
solo lectura?»: «Sí, empieza». Como la base estaba parada por el relevo de la
escritura externa (ADR 0092), preguntado «¿Arranco solo `bolus_db`, mido en
solo lectura y lo vuelvo a parar?»: «Sí, arráncala».

## 2. Cómo se hizo

- Se arrancó **solo** el contenedor `bolus_db` del NAS (06:09 UTC) y se paró al
  terminar (06:12 UTC, salida 0). El backend y el contenedor de copias
  siguieron parados todo el tiempo: `bolus_ai` no escribió en ningún sitio.
- Cinco consultas, todas `SELECT`, sin terminal, con
  `psql -X -A -t -P pager=off … </dev/null` y
  `PGOPTIONS=-c default_transaction_read_only=on -c statement_timeout=120000`:
  columnas de dos tablas, recuentos por tipo de evento, nombres de las claves
  de `calculation_trace`, y las dos de
  [`scripts/shadow/meal_response.sql`](../../scripts/shadow/meal_response.sql).
- **Todo el cálculo se hizo dentro de la base y solo salieron agregados.**
  Ratio, sensibilidad y objetivo se usaron dentro y no se sacaron; el ratio
  solo sale como cociente frente a sí mismo. Ninguna lectura, tratamiento,
  nota ni ajuste se copió a este equipo ni al repositorio.
- **Incidencia.** La comprobación de que el contenedor había parado
  (`GET /containers/bolus_db/json`) devuelve la configuración del contenedor,
  que incluye sus variables de entorno. No se buscaba, no se ha usado ni
  copiado a ningún archivo. En adelante esa comprobación se hace con la lista
  de contenedores, que solo da el estado.

### 2.1 Datos

- **Comida:** tratamiento con insulina e hidratos del 2026-08-09 al 2026-12-06
  cuya traza guarda el ratio, la sensibilidad, el objetivo y el IOB que
  `bolus_ai` usó en ese cálculo (`calculation_trace.applied_ratios` y
  `.context`). A diferencia de las mediciones anteriores, cada comida se mide
  con **los ajustes de su momento**.
- **Aislada:** sin otra insulina ni otros hidratos en las 4 h siguientes y sin
  otros hidratos en las 4 h anteriores (la insulina anterior es el IOB
  guardado). Quedan 300 comidas: 103 de desayuno (05–11 h, `Europe/Madrid`), 87
  de comida (11–17 h) y 110 de cena (resto).
- **Glucosa:** la lectura aceptada del tramo de cinco minutos de la comida y la
  de 4 h después. Sin una de las dos, la comida no entra; no se rellena.
- **Insulina que habría dejado la glucosa donde estaba:** dosis + IOB + cambio
  real / sensibilidad. A 4 h se toma la insulina como actuada y los hidratos
  como absorbidos.
- **Ajuste y medida separados:** periodo A hasta el 2026-11-05 (225 comidas) y
  periodo B desde el 2026-11-06 (75 comidas), que el ajuste no ve.

## 3. Resultados

### 3.1 Qué pasa de verdad a las 4 h

| Franja | Comidas | Cambio mediano (mg/dL) | 8 de cada 10 veces | Dosis / insulina de los hidratos | Grasa + proteína por gramo de hidratos |
|---|---:|---:|---|---:|---:|
| Desayuno | 103 | −22 | −45…−6 | 1,54 | 6,2 |
| Comida | 87 | +34 | +2…+65 | 1,04 | 2,2 |
| Cena | 110 | +10 | −23…+42 | 1,21 | 3,5 |

«Insulina de los hidratos» es hidratos / ratio configurado. Las dos últimas
columnas son medianas (la última, del periodo A). **Las comidas llevan varias
veces más grasa y proteína que hidratos**, y buena parte de la dosis no
corresponde a los hidratos.

### 3.2 Ratio observado

Hidratos / ratio configurado, dividido por la insulina que habría dejado la
glucosa donde estaba. Menos de 1: los hidratos «gastaron» más insulina de la
que les da el ratio.

| Franja | Periodo A | Periodo B | Por comida, mitad central |
|---|---:|---:|---|
| Desayuno | 0,73 | 0,73 | 0,66–0,80 |
| Comida | 0,84 | 0,87 | 0,78–0,92 |
| Cena | 0,77 | 0,77 | 0,72–0,86 |

Es estable de un periodo a otro, pero **no es un ratio de hidratos**: atribuye
a los hidratos toda la insulina, también la de la grasa y la proteína. Con
ellas en la cuenta (mínimos cuadrados sin término independiente, periodo A):

| Franja | Parte de la insulina de los hidratos que hizo falta | 1 g de grasa + proteína cuenta como |
|---|---:|---:|
| Desayuno | 0,79 | 0,08 g de hidratos |
| Comida | 0,93 | 0,12 g |
| Cena | 0,99 | 0,10 g |

En comida y cena el ratio configurado describe lo que pasa una vez contadas la
grasa y la proteína. En el desayuno los hidratos necesitaron algo menos de lo
que dice el ratio y el resto lo explican la grasa y la proteína.

### 3.3 La fórmula con dosis, a 4 h, en el periodo que el ajuste no vio

Error absoluto medio en mg/dL sobre las 75 comidas del periodo B:

| Predicción | Desayuno (25) | Comida (21) | Cena (29) | Todas | Hipos anunciadas que no ocurrieron |
|---|---:|---:|---:|---:|---:|
| Se queda igual | 21,8 | 45,1 | 14,0 | 25,3 | — |
| Fórmula con los ajustes | 86,2 | 63,0 | 53,5 | 67,0 | 47 de 75 |
| Fórmula con el ratio observado de la franja | 38,0 | 48,3 | 42,8 | 42,8 | 11 de 75 |
| Fórmula con hidratos, grasa y proteína ajustados | 33,2 | 40,5 | 30,3 | 34,1 | 12 de 75 |
| Cambio medio de la franja | 13,0 | 23,7 | 15,7 | 17,0 | — |
| Vuelve al objetivo | 14,2 | 27,2 | 13,2 | 17,4 | — |
| Recta sobre el nivel respecto al objetivo, por franja | **12,2** | **19,5** | 15,2 | **15,4** | — |

- Sesgo de la fórmula con los ajustes: −64 mg/dL (−86 en el desayuno). Con el
  ratio observado, +5; con grasa y proteína, −1. **Quitar el sesgo no basta:**
  el error sigue siendo mayor que el de «se queda igual».
- En esas 75 comidas la glucosa real no bajó de 70 mg/dL ninguna vez.
- Lo que la recta sobre el nivel deja sin explicar no guarda relación estable
  con la dosis de más, los hidratos ni la grasa y proteína: las correlaciones
  cambian de signo entre el periodo A y el B (dosis de más: −0,12, 0,03 y 0,04
  en A; 0,16, 0,22 y 0,26 en B).

## 4. Conclusiones

1. **La causa del sesgo de la fórmula está identificada.** No es la curva ni un
   ratio mal puesto: es que la fórmula solo ve los hidratos y las comidas del
   propietario llevan sobre todo grasa y proteína, que también piden insulina.
2. **No sale una sugerencia de ratio.** Contadas la grasa y la proteína, el
   ratio configurado describe lo observado en comida y cena. El desayuno
   apunta a algo menos de insulina para los hidratos, con 78 comidas y sin
   separar grasa de proteína: no es base para proponer un cambio.
3. **Ninguna fórmula que cuente la dosis gana a «se queda igual»,** ni
   corregida con el ratio observado ni con grasa y proteína. La mejor falla
   34 mg/dL a 4 h frente a 25, y anuncia hipos que no ocurren en una de cada
   seis comidas.
4. **Lo que sí predice es sencillo:** cuatro horas después de una comida la
   glucosa está cerca del objetivo (error de 15 a 17 mg/dL). El bolo se
   calcula para eso y lo consigue.
5. **Límite de fondo.** En este historial la dosis es siempre la calculada
   para la comida. No hay casos con «la misma comida y otra dosis», así que
   los datos no pueden decir qué pasaría con otra dosis, con ninguna fórmula:
   tampoco con la de Loop o la de OpenAPS, que parten del mismo término
   «sensibilidad × insulina».

Consecuencia para Next: la línea de glucosa «con este bolo» y el aviso de
hipoglucemia prevista tras la dosis **siguen parados**. La decisión 8 del
[plan](../FORECAST_CHART_PLAN.md) no cambia. Esta medición no dibuja nada ni
cambia el motor.

## 5. Límites

- Una sola persona, cuatro meses, 300 comidas aisladas; 75 en el periodo de
  medida y entre 21 y 29 por franja.
- A 4 h puede quedar insulina por actuar y, sobre todo, grasa y proteína por
  notarse: lo que «cuenta» un gramo de grasa y proteína es lo visto hasta las
  4 h, no su efecto total.
- Grasa y proteína van sumadas; no se han separado.
- La sensibilidad es la que `bolus_ai` usó en cada cálculo y se da por buena;
  un error en ella se traslada al ratio observado.
- Solo se ha medido el punto de las 4 h, no la curva. Si la fórmula no acierta
  dónde acaba la glucosa, no se ha buscado si acierta el camino.
- Las comidas con otra dosis o más hidratos en las 4 h siguientes quedan
  fuera: el resultado no describe esos casos.
- El IOB guardado es el de `bolus_ai`, con sus reglas.

## 6. Recorrido típico tras cada comida (segunda medición del día)

El propietario, al ver los resultados: «la predicción de ahora siempre es
"positiva", no predice nunca subidas ni bajadas». Preguntado «¿Mido el
recorrido típico tras cada comida a 30, 60 y 120 minutos, arrancando otra vez
solo `bolus_db` en solo lectura?»: «Sí, mídelo». `bolus_db` se arrancó solo y
se volvió a parar (comprobado con la lista de contenedores: ninguno del
proyecto en marcha). Dos consultas `SELECT` más, con las mismas condiciones
del §2: los agregados para ajustar la línea actual y la tercera de
`scripts/shadow/meal_response.sql`.

### 6.1 Qué se comparó

- **Puntos:** la hora de cada comida anotada (hidratos mayores que cero) y 30
  y 60 min después, mientras no haya otra comida anotada entre medias. Aquí
  **no** se exige que la comida esté aislada: es el caso real de la gráfica.
  Ajuste con el periodo A (unas 270 comidas, entre 86 y 93 por franja) y
  medida con el B (92 a 94 comidas, entre 28 y 34 por franja).
- **Línea actual:** el modelo B del 2026-12-05 (nivel y cambio de los últimos
  15 y 30 min), ajustado con todas las lecturas del periodo A. Sus
  coeficientes no están en el repositorio.
- **Recorrido de la franja:** el cambio medio en el periodo A para esa franja,
  ese tiempo desde la comida y ese plazo.
- **Línea más recorrido:** la línea actual más lo que, de media en el periodo
  A, la glucosa se apartó de ella en esa franja, tiempo desde la comida y
  plazo.

### 6.2 Recorrido típico desde la hora de la comida (periodo A, mg/dL)

| Franja | A 30 min | A 1 h | A 2 h |
|---|---:|---:|---:|
| Desayuno | −3 | +2 | +14 |
| Comida | +4 | +23 | +31 |
| Cena | −3 | +2 | −4 |

Solo la comida del mediodía tiene una subida clara. Tras el desayuno y la cena
la glucosa, de media, casi no se mueve en dos horas.

### 6.3 Error absoluto medio en el periodo B (mg/dL), todas las franjas

| Desde | Plazo | Se queda igual | Línea actual | Recorrido de la franja | Línea más recorrido |
|---|---|---:|---:|---:|---:|
| la comida | 30 min | 7,8 | 6,6 | 6,9 | **6,1** |
| la comida | 1 h | 19,9 | 16,8 | 14,7 | **13,6** |
| la comida | 2 h | 25,0 | 19,0 | 17,5 | **16,2** |
| 30 min después | 30 min | 15,3 | 13,2 | **10,4** | 10,5 |
| 30 min después | 1 h | 17,2 | 13,0 | **11,8** | 11,9 |
| 30 min después | 2 h | 23,6 | 17,2 | **15,5** | 16,0 |
| 1 h después | 30 min | 9,1 | 10,5 | **8,2** | 8,8 |
| 1 h después | 1 h | 14,3 | 15,1 | **12,4** | 12,5 |
| 1 h después | 2 h | 16,5 | 17,6 | **16,3** | 16,9 |

- «Línea más recorrido» mejora a la línea actual en las nueve filas (entre un
  4 % y un 20 %) y a «se queda igual» en ocho; en la última queda 0,4 mg/dL
  por detrás.
- **La línea actual falla más que «se queda igual» una hora después de una
  comida**, en los tres plazos. Hasta ahora no se había medido ese punto.
- Casi toda la mejora viene del mediodía: a 1 h desde la comida, 42,2 «se
  queda igual», 33,5 la línea y 22,2 con el recorrido. En desayuno y cena hay
  filas donde el recorrido empeora algo a la línea (desayuno, 30 min después,
  a 2 h: 16,1 → 17,2) y filas de la cena donde «se queda igual» sigue siendo
  lo mejor (1 h después, a 2 h: 8,0 frente a 13,8).
- En estas comidas la glucosa real no bajó de 70 mg/dL ninguna vez; la «línea
  más recorrido» anunció una que no ocurrió.

### 6.4 Conclusión y límites

Añadir a la línea el recorrido típico de la franja la mejora después de una
comida, sobre todo al mediodía, y corrige el punto en que la línea es peor que
no decir nada. La mejora fuera del mediodía es del tamaño del ruido: unas 30
comidas por franja en el periodo de medida. No cuenta la dosis ni los
hidratos de la comida concreta, no anuncia hipoglucemias y no sirve para
simular un bolo. Dibujarla exige su propio ADR y decidir de dónde salen los
recorridos en el teléfono (registros de Next o siembra de agregados).

## 7. El diseño tal como se aplica y la siembra (tercera lectura del día)

Preguntado «¿Lo aplico a la gráfica sembrando los recorridos desde `bolus_ai`,
o espero a tener tres semanas de registros de Next?», el propietario
respondió: «Sí, siembra». `bolus_db` se arrancó solo y se volvió a parar
(ningún contenedor del proyecto en marcha al terminar). Dos consultas `SELECT`
con las condiciones del §2: la cuarta y la quinta de
`scripts/shadow/meal_response.sql`.

### 7.1 Medida del diseño exacto

El §6 midió tres puntos sueltos (la comida, 30 y 60 min después). La gráfica
necesita cualquier momento, así que se midió lo que se va a aplicar: **cada
lectura de cinco minutos** con una comida anotada en las 3 h anteriores,
agrupada por la franja de esa comida y por tramos de 30 min desde ella
(0–30 … 150–180). El recorrido de cada grupo es, con el periodo A, el cambio
medio menos lo que la línea dice para la lectura media del grupo. Periodo B:
92 comidas, unas 540 lecturas por tramo.

Error absoluto medio en mg/dL, periodo B, todas las franjas y tramos:

| Plazo | Se queda igual | Línea actual | Línea más recorrido |
|---|---:|---:|---:|
| 30 min | 10,4 | 9,8 | **8,9** |
| 1 h | 16,1 | 14,6 | **12,4** |
| 2 h | 24,2 | 19,8 | **17,5** |

- Tomando todas las franjas, «línea más recorrido» mejora a la línea y a «se
  queda igual» en las 18 combinaciones de tramo y plazo.
- Por franja hay celdas donde empeora (cena, de 90 a 180 min después, a 1 y
  2 h; mediodía, de 120 a 150 min, a 2 h), con unas 30 comidas por franja.
- Lo más claro fuera del mediodía: entre 1,5 y 3 h después del desayuno la
  glucosa baja de media unos 20 mg/dL en las 2 h siguientes; ahí la línea
  falla entre 25 y 30 mg/dL y con el recorrido, 15.
- El plazo de 90 min no se midió.

### 7.2 Siembra

Para cada franja, tramo y plazo (30, 60, 90 y 120 min), del 2026-08-09 al
2026-12-06: número de comidas y de lecturas y las sumas del cambio, del nivel
y del cambio de los últimos 15 y 30 min. 72 filas de agregados, entre 114 y
124 comidas por celda. Con esas sumas el teléfono calcula el recorrido
respecto a **su propia** línea, sin copiar ningún coeficiente. El archivo de
siembra no está en el repositorio.

**Incidencia.** La primera versión de la consulta de siembra redirigía su
salida a un archivo temporal dentro del contenedor. Se detectó antes de
lanzarla y no se ejecutó: no se escribió nada en el contenedor.

## 8. ¿La subida depende de los hidratos de esa comida? (cuarta lectura del día)

El propietario, sobre el recorrido por franja: «me da la sensación que estamos
haciendo una predicción postiza y falsa, para nada real del momento, le da
igual que desayune un vaso de leche como si me como un plato de espaguetis».
La implementación del §7 se paró sin integrar nada. Preguntado «¿Mido si el
pico tras la comida depende de los hidratos de esa comida, o dejamos la
gráfica como está?»: «Sí, mide el pico». `bolus_db` se arrancó solo y se
volvió a parar (ningún contenedor del proyecto en marcha al terminar). Dos
consultas `SELECT` con las condiciones del §2: la sexta y la séptima de
`scripts/shadow/meal_response.sql`.

### 8.1 Qué se midió

333 comidas (hidratos mayores que cero) sin otra comida anotada en las 2 h
anteriores ni en las 3 h siguientes, con lectura en la comida, 1 h y 2 h
después y al menos 30 lecturas en esas 3 h. Subida máxima: la lectura más alta
de las 3 h menos la de la comida.

### 8.2 Por cantidad de hidratos

| Hidratos | Comidas | Cambio a 1 h | Cambio a 2 h | Subida máxima | 8 de cada 10 veces |
|---|---:|---:|---:|---:|---|
| menos de 10 g | 65 | +7 | +14 | +21 | −1…+41 |
| 10–20 g | 74 | −2 | +12 | +17 | −1…+32 |
| 20–40 g | 170 | +8 | +8 | +26 | 0…+71 |
| 40–60 g | 17 | +48 | +26 | +55 | +26…+83 |
| 60 g o más | 7 | +51 | +74 | +81 | +49…+118 |

Medianas en mg/dL. **Por debajo de 40 g la cantidad no se nota; por encima,
sí, y mucho.** Pero solo 24 de las 333 comidas pasan de 40 g, y casi todas son
del mediodía: el desayuno no pasa de 20 g (salvo una vez) y la cena está casi
siempre entre 20 y 40 g. Con los mismos 20–40 g, la subida máxima mediana es
+57 al mediodía (82 comidas) y +9 en la cena (87): la franja pesa más que los
gramos.

### 8.3 ¿Predice en el mes que el ajuste no vio?

Ajuste con el periodo A y medida con las 85 comidas del periodo B (27 del
mediodía; 10 con 40 g o más, todas del mediodía). Base: por franja, una recta
sobre la glucosa de la comida. Se le añade un término por los hidratos de más
o de menos respecto a lo habitual de la franja. Error absoluto medio, mg/dL:

| Qué se predice | Se queda igual | Franja y nivel | Más los hidratos | Solo comidas de 40 g o más: sin / con hidratos |
|---|---:|---:|---:|---|
| Cambio a 1 h | 19,9 | 13,7 | **13,1** | 28,1 / **22,4** |
| Cambio a 2 h | 25,9 | 15,4 | 15,4 | 28,2 / 28,5 |
| Subida máxima | 31,5 | 13,6 | 13,6 | 26,2 / 24,6 |

- El término ajustado: **+5,9 mg/dL a 1 h por cada 10 g más de hidratos**
  (+7,5 al mediodía), +1,6 a 2 h y +3,3 en la subida máxima.
- A 1 h los hidratos de la comida sí ayudan: un 4 % en el conjunto, un 13 % al
  mediodía (19,1 → 16,6) y un 20 % en las comidas de 40 g o más.
- A 2 h no añaden nada.

### 8.4 Conclusión y límites

La objeción del propietario está fundada y los datos la confirman a medias: a
1 h, una comida con muchos hidratos sube bastante más que una con pocos, y
contarlo mejora la predicción; a 2 h ya no se distingue. La base es estrecha:
24 comidas de 40 g o más en cuatro meses y 10 en el mes de medida. Solo se
midió desde la hora de la comida, no en cada momento posterior, ni a 30 o
90 min. No cuenta la dosis, la grasa ni la proteína, ni si la insulina se puso
antes de comer.

## 9. El diseño con los hidratos de la comida y su siembra (quinta lectura del día)

Preguntado «¿Hago esa última medición y lo construyo con los hidratos de la
comida, o lo dejamos como está?», el propietario respondió: «Sí, constrúyelo».
`bolus_db` se arrancó solo y se volvió a parar (ningún contenedor del proyecto
en marcha al terminar). Dos consultas `SELECT` con las condiciones del §2: la
octava y la novena de `scripts/shadow/meal_response.sql`. Sustituye a la
siembra del §7.2, que no llevaba hidratos y no llegó a usarse.

### 9.1 Qué se midió

Los mismos puntos del §7.1 (cada lectura con una comida anotada en las 3 h
anteriores, por franja y tramo de 30 min). A «línea más recorrido» se le suma
un término por los hidratos de esa comida de más o de menos respecto a los
habituales de su franja y tramo. La pendiente de ese término se ajusta con el
periodo A, por tramo y plazo, con todas las franjas juntas.

### 9.2 Error absoluto medio en el periodo B (mg/dL)

| Plazo | Se queda igual | Línea actual | Más recorrido | Más recorrido e hidratos |
|---|---:|---:|---:|---:|
| 30 min | 10,4 | 9,8 | 8,9 | 8,9 |
| 1 h | 16,1 | 14,6 | 12,4 | **12,2** |
| 2 h | 24,2 | 19,8 | 17,5 | **17,1** |

Solo las comidas de 40 g o más (11 en el periodo B):

| Plazo | Línea actual | Más recorrido | Más recorrido e hidratos |
|---|---:|---:|---:|
| 30 min | 19,7 | 18,1 | **17,5** |
| 1 h | 26,6 | 23,4 | **21,1** |
| 2 h | 29,3 | 29,1 | **26,7** |

- En la primera media hora tras una comida de 40 g o más, a 1 h: 41,3 la
  línea, 26,7 con el recorrido y 19,7 con los hidratos.
- En las comidas de menos de 20 g el término no cambia nada (a 1 h, 9,6 y
  9,7).
- **La pendiente cambia de signo según el tramo**, y por eso va por tramo y
  plazo. A 1 h, por cada 10 g más: +4,1 mg/dL recién comido, −0,3 y −3,7 entre
  media hora y hora y media después, −1,7, y +1,5 y +2,3 al final. Con más
  hidratos la glucosa sube más al principio y baja más después. Con todos los
  tramos juntos sale casi cero (+0,4).
- El plazo de 90 min sigue sin medirse.

### 9.3 Siembra

Como la del §7.2, con seis sumas más por celda (hidratos, su cuadrado y sus
productos con el cambio, el nivel y los dos cambios recientes), para que el
teléfono calcule recorrido y pendiente respecto a su propia línea. 72 filas de
agregados; el archivo no está en el repositorio. Calculados desde esas sumas
con la línea del periodo A, el recorrido y la pendiente reproducen los de la
medición (a 1 h recién comido, +4,3 por 10 g frente a +4,1).

### 9.4 Límites

Los del §8.4. La mejora de contar los hidratos descansa en 11 comidas grandes
del mes de medida y en 24 del historial. Fuera de ellas el término apenas se
mueve. Una comida mucho mayor que las del historial queda fuera de lo medido.
