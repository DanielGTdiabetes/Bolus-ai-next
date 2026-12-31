# Curva de absorción de hidratos (COB): modelos, evidencia y simulación

Fecha: 2026-12-27. Código auditado: `main` `ac05d21`. Regla de origen: `DanielGTdiabetes/bolus_ai`
`e48c4ab896751091f323379b17c6211aff793487`, comprobado hoy con `git ls-remote`.

Estudio **solo informativo**. No cambia la app, el motor, los ajustes, las dosis ni los registros. Los prototipos
están en `scripts/research/cob/` y ningún código de la app los usa. Las comidas, los ajustes y las glucosas de las
simulaciones son **sintéticos**. La comparación con el historial real (§9) se hizo en solo lectura, con permiso del
propietario, y solo salieron agregados.

## 1. Resumen

**Recomendación: no cambiar el algoritmo del COB ahora.** Se mantienen la recta de 4 h por defecto y la curva según
la comida como opción.

1. **El COB no entra en ninguna dosis.** Un error suyo cambia una cifra y una gráfica, no la insulina.
2. **Para una comida mixta normal, la recta basta.** Se aparta 17 min de media de los tiempos medidos con trazador en
   diabetes tipo 1, y en la simulación falla 3,6 g de 60, como los demás modelos.
3. **Para una comida lenta, la recta se queda corta y la curva actual mejora bastante.** El error simulado baja de
   9,2 g a 4,5 g. La curva tiene defectos reales: se satura, corta la cola y sus coeficientes no tienen fuente publicada.
4. **El modelo de Hovorka (C) es el mejor candidato, pero su mejora no está demostrada.** Describe las curvas medidas
   con un solo parámetro. Solo gana si se sabe de antemano la velocidad de cada comida, y no hay coeficientes
   publicados para deducirla de la grasa, la proteína y la fibra. Con una sola velocidad para todas, **pierde** frente
   a la curva actual en comidas rápidas (12,9 g frente a 6,8 g) y lentas (6,6 g frente a 4,5 g).
5. **Ningún modelo predice una digestión que empieza horas tarde.** Dos comidas con la misma composición pueden tener
   retrasos distintos. Solo un dato observado después puede mostrarlo.
6. **Una subida tardía no significa hidratos por absorber.** Buena parte se debe al efecto propio de la grasa y la
   proteína. Alargar el COB para explicarla contaría dos veces lo que ya tratan Warsaw y el bolo dual.

7. **El historial real no resuelve la duda.** C cumplió el criterio fijado de antemano, pero una comprobación posterior
   mostró que la prueba mide la curva de insulina que se resta, no la absorción (§9). No cuenta como mejora demostrada.

**Con esto se cierra la propuesta de cambiar el algoritmo.** Solo se reabriría con datos de trazador publicados que den
la velocidad según la composición, no con más historial del sensor.

## 2. Tres cosas distintas

| Magnitud | Qué es | Unidad |
|---|---|---|
| **COB** | Hidratos de la comida que aún no se han absorbido | g |
| **Velocidad de aparición** | Ritmo al que la glucosa de esos hidratos llega a la sangre: `Ra(t) = −dCOB/dt` | g/h |
| **Efecto de grasa y proteína** | Subida adicional por resistencia a la insulina, glucagón y glucosa nueva del hígado | mg/dL o insulina |

La grasa tiene **dos** efectos: retrasa la salida del estómago, que cambia la *forma* del COB, y sube la glucosa horas
después, que **no** es COB. En los prototipos la grasa y la proteína pueden cambiar la forma, pero nunca añaden gramos.

Hovorka y Dalla Man multiplican por una fracción de aprovechamiento (0,8 y 0,9). Aquí no se aplica: el COB de la app
cuenta gramos anotados y el ratio de la persona ya incluye ese aprovechamiento.

## 3. Auditoría del modelo actual

Fuente: [`CandidateCob.kt`](../../shared/bolus-engine/src/commonMain/kotlin/org/bolusai/engine/cob/CandidateCob.kt) y
[ADR 0095](../adr/0095-carb-absorption-curve-by-meal.md). El prototipo B reproduce **bit a bit** los vectores de esa curva que hay en el repositorio.

### 3.1 Fórmulas

**A, por defecto:** `COB(t) = D · (1 − t/240)` hasta 240 min y `0` después.

**B, con el interruptor encendido:**

```text
r(t) = f·h(t, 40) + (1 − f)·h(t, tL)        h(t, T) = t/T² · e^(−t/T)

inicio:            f = 0,7    tL = 90 min
fibra ≥ 5 g:       f −= fibra / hidratos
u = grasa + 0,5·proteína;  si u > 10:   f −= u/100   y   tL += 1,5·u
límites:           0,2 ≤ f ≤ 0,9     60 ≤ tL ≤ 240 min
duración:          3·tL, entre 120 y 360 min
COB(t) = D · (1 − área hasta t / área total)     pasos de 5 min, rectángulo izquierdo
```

### 3.2 Lo que está bien

- Empieza en el 100 %, acaba exactamente en 0, no crece nunca, no da negativos y conserva la masa.
- Un nutriente desconocido no cuenta como `0`: esa comida va en recta y queda marcada con
  `cob.curve.macros_unknown_linear`.
- Un historial incoherente, futuro o duplicado bloquea con su causa.
- El COB no entra en el bolo, el IOB, Autosens ni «Glucosa futura».

### 3.3 Problemas encontrados

| # | Hallazgo | Medida |
|---|---|---|
| 1 | **Ningún coeficiente tiene fuente publicada.** Vienen del código de origen, como ya reconoce el ADR | 0,7 · 40 · 90 · 5 g · 0,5 · 10 g · /100 · 1,5 · 0,2 · 6 h |
| 2 | **Se satura.** Desde `u ≈ 50–60 g`, más grasa apenas cambia la curva | Mitad absorbida, como muy tarde, a los 151 min; 75 %, a los 246 |
| 3 | **Corta la cola y la reparte antes.** `3·tL` se limita a 6 h en cuanto `tL` pasa de 120 min | Se corta el 6,6 % de la curva sin grasa, el 32,5 % con `u = 60` y el 44,7 % con `u ≥ 100` |
| 4 | **Al final, más grasa la acelera un poco** | 25 % absorbido: 79 min con `u = 60`, 75 min con `u = 100` |
| 5 | **Saltos en los umbrales** | De `u = 10` a 10,01, la mitad pasa de 80 a 88 min; de 4,9 a 5 g de fibra, de 80 a 84 |
| 6 | **No tiene retardo.** Siempre queda un 20 % o más en la parte rápida | No puede representar una digestión que empieza tarde |
| 7 | **Sin grasa, proteína ni fibra es rápida** | Mitad a los 80 min; la más rápida de las dos comidas medidas en §4.1, 100 min |

![Con mucha grasa la curva actual se satura](cob-absorption-2026-12-27/fig3-saturacion-curva-actual.png)

Una precisión sobre el ADR 0095: dice que el último tramo cae a 0 de golpe. El **COB** llega a 0 de forma continua. Lo
que cae de golpe es la **velocidad**, que con 60 g pasa de unos 2,5–7,3 g/h a 0.

La saturación importa en este caso. Según la [auditoría del 2026-12-07](../audit/legacy-meal-response-2026-12-07-e48c4ab8.md),
las comidas del historial llevan de mediana entre 2,2 y 6,2 g de grasa y proteína por gramo de hidratos. Muchas caen
cerca o dentro de la zona saturada.

## 4. Qué dice la evidencia

Artículos localizados con PubMed, salvo donde se indica otra fuente.

### 4.1 Absorción medida en diabetes tipo 1

| Estudio | Qué midió | Resultado |
|---|---|---|
| [Elleri 2013](https://doi.org/10.1007/s00125-013-2852-x) | Trazador, 121 g, 8 personas por comida | Carga glucémica alta: 25/50/75 % a los 56±12 / 100±25 / 153±39 min. Baja: 88±21 / 175±39 / 270±54 |
| [Laxminarayan 2015](https://doi.org/10.1089/dia.2015.0118) | 7 personas, cena de 97 g con 10 o 60 g de grasa, modelo ajustado a la glucosa | Tiempo al pico de 71 y 102 min (p = 0,02). Sensibilidad a la insulina un 17 % menor con mucha grasa |
| [Lodefalk 2008](https://doi.org/10.1111/j.1464-5491.2008.02530.x) | 7 personas, 2 o 38 g de grasa, paracetamol como marcador | Pico del marcador de 60 a 120 min (p = 0,051, no concluyente) |

Los dos primeros usan métodos distintos y dan cifras parecidas. La mejor τ del modelo C para las curvas de Elleri es
57 y 100 min, con un error medio de 2,0 y 5,3 min.

### 4.2 Efecto añadido de grasa, proteína y fibra

- [Wolpert 2013](https://doi.org/10.2337/dc12-0092): con mucha grasa hizo falta un 42 % más de insulina de media, con
  personas entre −17 % y +108 %.
- [Smart 2013](https://doi.org/10.2337/dc13-1195): en 33 niños, grasa y proteína subieron la glucosa desde las
  3–3,5 h hasta las 5 h, y sus efectos se sumaron.
- [Paterson 2016](https://doi.org/10.1111/dme.13011): **sin hidratos**, 75 g o más de proteína subieron la glucosa
  entre las 3 y las 5 h.
- [Bell 2020](https://doi.org/10.2337/dc19-0687): más grasa dio menos subida en las 2 primeras horas y más entre las
  2 y las 5. [Bell 2015](https://doi.org/10.2337/dc15-0100) y [Smith 2021](https://doi.org/10.1111/dme.14641) son
  revisiones en la misma línea.
- [Harray 2022](https://doi.org/10.1210/clinem/dgab614): grasa y proteína elevan GLP-1, GIP y glucagón.
- [Bozzetto 2019](https://doi.org/10.1016/j.clnu.2018.11.015): el tipo de grasa importa; aceite de oliva y mantequilla
  no se comportan igual.
- [Bozzetto 2022](https://doi.org/10.1016/j.diabres.2022.110089): en 61 personas, la fibra fue el único nutriente
  con efecto significativo, y lo que más pesó fue la propia persona.

El caso de Paterson es el más claro: hay subida tardía **sin ningún hidrato que absorber**.

### 4.3 Respaldado y heurístico

| Parámetro | Estado |
|---|---|
| Forma de dos compartimentos (C) | **Respaldada**: Hovorka 2004; usada en DM1 por Laxminarayan |
| τ de 71 y 102 min con 10 y 60 g de grasa | **Respaldada como media de grupo**, con 7 personas; no como regla individual |
| τ de 40 min | **Publicada** en Hovorka 2004, medida en ayunas; más rápida que las comidas mixtas de §4.1 |
| Parámetros de Dalla Man | **Publicados**, ajustados en personas sanas y con tipo 2 |
| Que la grasa retrasa y sube tarde la glucosa | **Respaldado** en dirección; tamaño muy variable |
| τ intermedia según los gramos de grasa | **Heurística**: sería una línea entre dos medias |
| Coeficiente de τ para proteína o fibra | **No encontrado** |
| Retardo fijo de varias horas | **No encontrado** |
| Todos los coeficientes de B; la recta de 4 h | **Heurísticos** |
| Mínimo de absorción de Loop, 1,5 veces la duración | **Regla de ingeniería** documentada, no fisiológica |

## 5. Modelos candidatos

### A. Lineal

`COB = D·(1 − t/240)`. Un parámetro, sin composición. Velocidad constante de 15 g/h para 60 g.

### B. Dos componentes

La de §3.1. Usa fibra, grasa y proteína conocidas.

### C. Hovorka con retardo

Dos compartimentos iguales en serie ([Hovorka 2004](https://doi.org/10.1088/0967-3334/25/4/010)):

```text
D1' = −D1/τ              x = max(0, t − lag) / τ
D2' = (D1 − D2)/τ        COB(t) = D · (1 + x) · e^(−x)
Ra  = D2/τ               Ra(t) = D · x/τ · e^(−x)
```

`τ` es el tiempo hasta el pico **contado desde que empieza la absorción** y `lag` es el retardo, independiente de `τ`.
La mitad se absorbe en `lag + 1,678·τ`. El retardo es un añadido de este estudio y nace en 0.

### D. Dalla Man simplificado

Estómago sólido, estómago triturado e intestino ([Dalla Man 2006](https://doi.org/10.1109/TBME.2006.883792),
[2007](https://doi.org/10.1109/TBME.2007.893506)):

```text
Qs1' = −kgri·Qs1                        COB = Qs1 + Qs2 + Qi
Qs2' = kgri·Qs1 − kempt(Q)·Qs2          Ra  = f · kabs · Qi
Qi'  = kempt(Q)·Qs2 − kabs·Qi           Q   = Qs1 + Qs2

kempt(Q) = kmin + (kmax − kmin)/2 · [tanh(α(Q − bD)) − tanh(β(Q − cD)) + 2]
α = 5 / (2D(1 − b))     β = 5 / (2Dc)
```

Valores usados: `kmax = kgri = 0,0465`, `kmin = 0,0076`, `kabs = 0,023` min⁻¹, `b = 0,69`, `c = 0,17`, de la tabla A.1
de [Ritschel y colaboradores](https://arxiv.org/abs/2307.16444). El modelo **no tiene términos de grasa, proteína ni
fibra**. Para una comida tomada de una vez, la fracción absorbida tampoco depende del tamaño.

### E. Adaptativo inspirado en Loop

Según [LoopDocs](https://loopkit.github.io/loopdocs/operation/algorithm/prediction/):

```text
ICE = cambio de glucosa observado − cambio esperado por la insulina
absorbido = Σ ICE · ratio / sensibilidad
mínimo = hidratos / (1,5 · duración), tras 10 min
COB = D − max(absorbido, mínimo), entre 0 y D
```

El prototipo es una versión lineal y para una sola comida. No es el código de Loop, que desde la versión 2 usa además
una curva no lineal que esa página no detalla. De OpenAPS se leyó el código `cob.js` de oref0, que usa la misma idea.

## 6. Resultados

### 6.1 Frente a la absorción medida con trazador

![Los modelos frente a los tiempos medidos](cob-absorption-2026-12-27/fig1-modelos-frente-a-trazador.png)

| Modelo | 25/50/75 % absorbido (min) | Queda a 2/4/6/8 h (%) | Error, carga alta (min) | Error, carga baja (min) |
|---|---|---|---:|---:|
| A lineal | 60 / 120 / 180 | 50 / 0 / 0 / 0 | 17 | 58 |
| B sin grasa, proteína ni fibra | 46 / 80 / 129 | 29 / 3 / 0 / 0 | 18 | 93 |
| B 10 g grasa, 25 prot., 5 fibra | 61 / 113 / 194 | 47 / 16 / 0 / 0 | 20 | 55 |
| B 40 g grasa, 30 prot., 8 fibra | 79 / 150 / 241 | 60 / 25 / 0 / 0 | 54 | 21 |
| C τ 40 | 38 / 67 / 108 | 20 / 2 / 0 / 0 | 32 | 107 |
| C τ 71 | 68 / 119 / 191 | 50 / 15 / 4 / 1 | 23 | 52 |
| C τ 102 | 98 / 171 / 275 | 67 / 32 / 13 / 5 | 78 | **6** |
| D | 57 / 110 / 184 | 46 / 9 / 1 / 0 | **14** | 61 |

El error es la media de las diferencias en los tres tiempos. La composición asignada a B es supuesta, porque el resumen
de Elleri no la da. Con 8 personas por comida, 5 o 10 min de diferencia no distinguen un modelo de otro. Los diez
adultos virtuales de D van de 55 a 164 min hasta la mitad: la variación entre personas es mayor que la que hay entre
modelos.

### 6.2 Mismos hidratos, cuatro digestiones

![Cuatro digestiones sintéticas de 60 g](cob-absorption-2026-12-27/fig2-perfiles-sinteticos.png)

La referencia sintética (línea de puntos) usa a propósito una forma distinta de la de los cinco modelos. «Normal» y
«lenta» reproducen los tiempos de Elleri. «Rápida» es el doble de rápida que «normal» y «retrasada» es la lenta con
150 min de espera: **las dos son supuestos de este estudio**. Lenta y retrasada son la misma comida, así que A, B, C y D
dan la misma curva para ambas.

### 6.3 Error con sensor ruidoso y ajustes imperfectos

![Error simulado de cada modelo](cob-absorption-2026-12-27/fig4-error-simulado.png)

Error del COB en 10 h (g, mediana de 2000 comidas de 60 g):

| Escenario | A | B | C, τ según la comida | C, τ 71 para todas | D | E | E sin mínimo |
|---|---:|---:|---:|---:|---:|---:|---:|
| Rápida | 11,8 | 6,8 | 4,4 | 12,9 | 11,4 | 3,2 | 4,0 |
| Normal | 3,6 | 3,8 | 4,1 | 4,1 | 3,2 | 3,5 | 4,8 |
| Lenta | 9,2 | 4,5 | 3,3 | 6,6 | 8,5 | 4,7 | 6,5 |
| Retrasada | 25,9 | 20,4 | 16,5 | 23,4 | 25,3 | 17,0 | 7,7 |
| Lenta + 40 mg/dL tardíos | 9,2 | 4,6 | 3,4 | 6,6 | 8,5 | 5,6 | 6,3 |
| Retrasada + 40 mg/dL tardíos | 25,9 | 20,4 | 16,5 | 23,4 | 25,3 | 17,1 | 8,2 |
| Normal + 30 % de subida ajena | 3,7 | 3,8 | 4,0 | 4,0 | 3,3 | 4,8 | 5,4 |
| Lenta + 30 % de subida ajena | 9,3 | 4,5 | 3,3 | 6,7 | 8,6 | 9,0 | 9,2 |

- **C según la comida parte con ventaja.** Recibe la τ correcta de cada tipo, dato que la app no tiene. La columna
  «τ 71 para todas» enseña qué queda sin esa ayuda.
- **B también tiene algo de ventaja**, porque aquí la comida grasa es siempre la lenta. En la vida real no siempre lo es.
- **Con el retardo sabido, C baja de 16,5 a 5,7 g** en la comida retrasada. El problema no es la fórmula: falta el dato.
- **E falla justo donde haría falta.** Su mínimo vacía el COB antes de que empiece la digestión retrasada (17,0 g). Sin
  mínimo mejora ahí (7,7 g), pero deja de caducar y empeora en las demás.
- **E confunde causas.** Con un 30 % de la subida ajena a los hidratos, su error en la comida lenta sube de 4,7 a 9,0 g.

### 6.4 Comprobaciones numéricas

| | Masa | Negativos | COB continuo | Mayor salto de velocidad (g/h) | Menos de 0,5 g de 60 |
|---|---|---|---|---:|---|
| A | exacta | no | sí | 15 | 238 min |
| B | exacta | no | sí | 5–8 | 259–356 min |
| C | error ≤ 10⁻¹⁶ | no | sí | ≤ 1,1 | τ 40: 274; τ 71: 487; τ 102: 699 min |
| D | error ≤ 2·10⁻¹⁵ | no | sí | 0,5 | 345 min |

A las 24 h, C con τ 102 y 150 min de retardo conserva 0,003 g. Nunca llega a 0 exacto, y la gráfica «Lo que queda por
actuar» lo exige: habría que definir un corte técnico.

### 6.5 ¿Se puede aprender la velocidad con el sensor?

Se simuló el ajuste de τ y retardo a la glucosa de 6 h, con ruido, deriva y ajustes imperfectos. La tabla da la mitad
absorbida que se recupera (min, mediana y 8 de cada 10 casos):

| Comida real | Verdad | Con una comida | Mediana de cinco comidas iguales |
|---|---:|---|---|
| 60 g, τ 71 | 119 | 119 (89–185) | 119 (102–151) |
| 60 g, τ 102 | 171 | 176 (122–260) | 176 (141–218) |
| 30 g, τ 71 | 119 | 126 (79–252) | 119 (95–185) |
| 30 g, τ 102 | 171 | 172 (104–357) | 175 (127–244) |

Con una sola comida de 30 g no se distingue una digestión normal de una lenta. En el historial, solo 24 de 333 comidas
pasan de 40 g. Además, una subida tardía de 40 mg/dL ajena a los hidratos hace aparecer un **retardo falso** de 30 min
con 60 g y de 50 min con 30 g.

## 7. Qué se sabe ya del historial real

Agregados que ya estaban publicados en el repositorio antes de este estudio. La comparación nueva está en §9.

- **La glucosa atribuye a los hidratos más de lo que se comió.** El ratio observado es 0,73, 0,84 y 0,77 veces el
  configurado en desayuno, comida y cena. Un estimador como E daría por absorbido alrededor del 137 %, 119 % y 130 % de
  los hidratos anotados a las 4 h. Contada la grasa y la proteína, el ratio de comida y cena cuadra.
- **La subida tardía de la cena crece con la grasa y la proteína:** 8 %, 44 % y 79 % por tercios
  ([medición de hoy](../audit/legacy-meal-review-2026-12-27-e48c4ab8.md)). Encaja con §4.2, pero no permite separar
  hidratos lentos de efecto propio.
- **Ya hubo un intento de aprender curvas por plato** (ADR 0111 y 0112), retirado un día después (commit `7aeabbc`).

## 8. Comparación y recomendación

| | Parámetros | Personalización posible | Coste | Android/Kotlin |
|---|---|---|---|---|
| A | Duración | Duración | Una operación | Ya está |
| B | 15 coeficientes | Mala: actúan mezclados y con límites | Hasta 72 pasos por comida e instante | Ya está |
| C | τ, retardo | Buena: dos números con sentido propio | Una exponencial | Muy sencillo; código compartido con iOS |
| D | 6 | Difícil: no se distinguen con un sensor | Unos 1440 pasos por comida, o tabla | Viable con caché |
| E | Ratio, sensibilidad, insulina, duración, mínimo | Se adapta solo, también a errores ajenos | Todo el historial de sensor e insulina | Viable; frágil con huecos y comidas seguidas |

| | A favor | En contra |
|---|---|---|
| A | Simple, estable, buena en comidas normales | Da 0 a las 4 h, cuando en una comida lenta puede quedar un tercio |
| B | Distingue comidas; mejor que A en rápidas y lentas | Heurística, se satura, corta la cola |
| C | Publicada, un parámetro, suave, sin saltos | No hay regla para elegir τ; cola larga |
| D | Fisiología más detallada | Sin composición; más complejo y sin ventaja aquí |
| E | Único que reacciona a lo que pasa | Atribuye a los hidratos grasa, proteína, ejercicio y ajustes |

**Recomendación:**

1. **Mantener A por defecto y B como opción.** Es suficiente para una cifra informativa. Cambiar B por C sustituiría
   una heurística por otra: la forma sería mejor, pero la regla que elige la velocidad seguiría siendo inventada.
2. **C sería el candidato preferente si apareciera una regla publicada para τ.** Es el más simple con respaldo. El
   historial propio no puede darla (§9).
3. **No usar D ni E para el COB.** E solo tendría sentido como diagnóstico posterior, sin llamarlo COB.
4. **No añadir un retardo automático por grasa.** No hay cifra publicada y se confunde con el efecto tardío.
5. **La subida tardía se sigue tratando donde ya está:** «Cómo fue», Warsaw y bolo dual. Este estudio no propone
   cambiar ninguno.

**Incertidumbre.** Los estudios con trazador son de 7–8 personas y con comidas de 97–121 g, mucho mayores que las
habituales aquí. Las referencias sintéticas salen de Elleri, así que la simulación comprueba coherencia y sensibilidad
a errores; **no es una validación clínica**.

## 9. Comparación con el historial real

### 9.1 Cómo se hizo

Autorizado por el propietario el 2026-12-27: «Sí, arráncala». Se arrancó solo `bolus_db`, en sesión de solo lectura, y se
paró al terminar. El backend y las copias siguieron parados. Todo se calculó dentro de la base y no salió ninguna
lectura, comida, dosis ni ajuste.

El protocolo se escribió en [`history.sql`](../../scripts/research/cob/history.sql) **después de ver solo recuentos y
antes de calcular ningún error**:

- **Comidas:** con insulina, del 2026-08-09 al 2026-12-06, sin otros hidratos 4 h antes ni otra dosis o comida 5 h
  después, y con el 90 % de las lecturas. La idea inicial era 6 h, pero dejaba 2 desayunos y 3 comidas para validar.
- **Reparto:** 188 comidas para calibrar, hasta el 5 de noviembre, y 61 para validar, desde el 6.
- **Medida:** subida de la comida = cambio de glucosa menos el efecto calculado de la insulina. Cada modelo pone la
  forma; la altura es libre.
- **Fibra:** desde julio consta como 0, así que B la cuenta como 0. En la app, una fibra sin anotar iría en recta.
- **Criterio para C:** error mediano al menos un 10 % menor que A y que B en validación, intervalo del 95 % sin el 0, y
  sin empeorar en ninguna franja ni en las comidas con poca grasa. El 10 % es una propuesta de este informe.

### 9.2 Resultado: el criterio se cumple

Error mediano por comida, en mg/dL, en el periodo de validación:

| | Comidas | A | B | C, una τ (80 min) | C, dos τ según la grasa |
|---|---:|---:|---:|---:|---:|
| Todas | 61 | 23,8 | 25,4 | 19,1 | **17,7** |
| Desayuno | 14 | 25,1 | 24,6 | 19,2 | 19,2 |
| Comida | 18 | 24,7 | 28,1 | 19,2 | 19,2 |
| Cena | 29 | 21,0 | 23,8 | 17,3 | 13,1 |
| Poca grasa | 26 | 21,9 | 26,3 | 18,9 | 13,7 |

C con dos τ falla un 26 % menos que A (intervalo de la diferencia: −7,6 a −4,4) y un 30 % menos que B (−9,3 a −5,5).
Se mantiene con 4 h, con las cenas a 6 h y con la sensibilidad un 15 % mayor o menor. Una recta con la duración
calibrada (225 min) no mejora a A.

### 9.3 Por qué no vale como prueba

Dos señales no encajaban. Las comidas con **poca** grasa salían más **lentas** (τ 115) que las grasas (τ 80), al revés
de lo publicado. Y la glucosa apenas se movía: una mediana de 4 a 10 mg/dL en cada hora mirada, mientras que el efecto
calculado de la insulina era entre 7 y 50 veces mayor. Es lo normal cuando la dosis compensa la comida, pero significa
que la «subida de la comida» es casi toda la curva de insulina que se ha restado, cambiada de signo.

Se comprobó con [`history_insulin_check.sql`](../../scripts/research/cob/history_insulin_check.sql), **añadido después
de ver el resultado**. Repite el cálculo con otras curvas de insulina y añade una forma I que copia esa misma curva, sin
ningún modelo de digestión:

| Curva de insulina supuesta | Mejor τ de C (calibración) | Error de A | Error de C | Error de I |
|---|---:|---:|---:|---:|
| Tabla Fiasp de origen (prueba principal) | 80 | 23,8 | 18,9 | **12,4** |
| Exponencial, pico de 55 min | 50 | 28,8 | 12,6 | **12,0** |
| Exponencial, pico de 75 min | 65 | 19,0 | 12,2 | 12,4 |

Errores en validación, con la mejor τ de ese periodo para C, lo que incluso le favorece.

- **La τ sigue a la curva de insulina:** 80, 50 o 65 min con las mismas comidas y las mismas glucosas.
- **Copiar la insulina acierta más que C en la prueba principal y casi igual en las otras dos**, sin saber nada de la
  comida.
- **Dentro de cada franja la grasa no cambia la τ** de forma apreciable: con poca y con mucha grasa, 75 y 75 min en
  desayuno, 70 y 80 en comida, 105 y 100 en cena. La diferencia entre poca y mucha grasa venía de mezclar cenas con el resto.

**Conclusión:** el historial no permite saber qué curva describe mejor la absorción. Tampoco demuestra que la actual sea
mejor. Elegir τ con él fijaría en el COB el supuesto sobre la insulina, no la digestión.

Repetirlo con más meses no lo arregla: el problema es el diseño, no la cantidad de datos. Harían falta comidas sin
insulina o dosis deliberadamente distintas, que **no se proponen** por seguridad, o un trazador en un laboratorio.

## 10. Borrador de ADR condicionado

No hay mejora demostrable, así que **no se propone para aprobación** ni se crea en `docs/adr/`. Queda como punto de
partida si algún día hay una regla publicada para τ.

> **ADR (sin número): curva de dos compartimentos para el COB opcional**
>
> - **Estado:** borrador; condicionado a una fuente publicada para τ y a la aprobación expresa del propietario.
> - **Modificaría:** ADR 0095, solo con el interruptor encendido.
> - **Decisión:** el COB opcional usa `D·(1 + x)·e^(−x)`. La recta sigue por defecto y para comidas con nutrientes
>   desconocidos.
> - **τ:** regla y cifras de una fuente publicada, con su procedencia. Sin ellas no hay ADR.
> - **Retardo:** 0. No se deduce de la grasa ni se pide con un botón.
> - **Cola:** corte técnico declarado para llegar a 0 exacto; la ventana de historial se amplía hasta cubrirlo.
> - **No cambia:** bolo, IOB, Warsaw, dual, Autosens, «Glucosa futura» ni envíos. `usableForTreatment = false`.
> - **Vuelta atrás:** apagar el interruptor.

**Pruebas que exigiría:**

- motor: inicio en 100 %, masa, sin negativos, siempre decreciente, cero exacto al final y τ no válida bloqueada;
- nutriente desconocido en recta y con su código; varias comidas a la vez; cambio de hora;
- con el interruptor apagado, COB, huella y gráfica iguales byte a byte;
- bolo, huella y auditoría iguales con el interruptor encendido o apagado;
- «Lo que queda por actuar» sin `lane.horizon_exceeded`;
- periodo de comparación con la curva nueva calculada solo en Diagnóstico, antes de verla en Inicio.

## 11. Reproducir

Con Python, `numpy` y `matplotlib`, desde `scripts/research/cob`:

```powershell
python run_study.py --out ..\..\..\docs\research\cob-absorption-2026-12-27
```

```powershell
python -m unittest test_cob_models
```

Tarda unos segundos y no usa red. La semilla es `20261227`. Todas las cifras están en
[`results.json`](cob-absorption-2026-12-27/results.json) y los supuestos sintéticos, comentados en
[`run_study.py`](../../scripts/research/cob/run_study.py).

Las dos consultas de §9 necesitan la base de datos y permiso expreso cada vez. Sus salidas no se guardan en el
repositorio.

## 12. Fuentes que no se pudieron leer completas

- **Elleri 2013:** solo el resumen; la web del editor falló. No se conoce la grasa ni la fibra de sus comidas.
- **[Faggionato 2026](https://doi.org/10.1016/j.cmpb.2026.109703):** solo el resumen. Compara cuatro modelos de absorción
  con trazador en 43 adultos y concluye que todos describen bien comidas mixtas. Sus parámetros serían la fuente más
  útil para fijar τ: conviene conseguir el artículo antes de cualquier ADR.
- **Hovorka 2004 y Dalla Man 2006/2007:** ecuaciones y parámetros comprobados en Ritschel y colaboradores, no en los
  artículos originales.
- **Documentación de OpenAPS:** la página del COB no existe ya; se leyó el código.

## 13. Añadido el 31-12-2026: comidas reales con poca y con mucha grasa

**No cambia la recomendación.** Se revisó otra propuesta, el modelo digestivo de MI-OMM (rama `research/inicio-cob-gi`,
commit `09ca3c4`, solo un documento y una prueba, sin integrar). Se detiene en lo mismo que §8: no hay una regla
publicada para elegir los parámetros antes de comer.

Su fuente más reciente sí se pudo leer completa, a través de PubMed: Faggionato y colaboradores, 2026
([10.1177/19322968261440943](https://doi.org/10.1177/19322968261440943), PMC13109242). Es otro artículo que el del
trazador citado en §12. Analiza 353 comidas de personas con diabetes tipo 1 y bomba automática.

Parte de los hidratos absorbida a las 2 h:

| Comida | Estudio, mediana [cuartiles] | Recta de 4 h | Curva actual |
|---|---|---|---|
| Menos de 20 g de grasa | 51 % [39–65] | 50 % | 61 % |
| 20 g de grasa o más | 40 % [33–53] | 50 % | 48 % |

La curva actual se calcula con las dos comidas de ejemplo del artículo (100 g de hidratos, 8 de grasa y 16 de proteína;
85, 26 y 24), sin fibra porque el artículo no la da. Las medianas son de todas las comidas de cada grupo, así que la
comparación es orientativa.

- La recta coincide con las comidas de poca grasa. La curva se frena con la grasa, en la dirección correcta, pero va por
  encima de la mediana en las dos; en ambos casos dentro de los cuartiles.
- **El estudio estima la absorción a partir del sensor y de la insulina, no la mide con trazador.** Tiene, por tanto, un
  límite parecido al de §9.3.
- **No da una fórmula** de la grasa y la proteína a la velocidad: compara grupos ya hechos. Grasa y proteína van juntas
  (ρ = 0,73) y los autores no separan sus efectos.
- Participantes jóvenes (15,5 ± 11,5 años) y solo 4 h de datos tras cada comida.

No se usa para ajustar coeficientes. La condición para reabrir la propuesta sigue siendo la de §1.
