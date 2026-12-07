# Plan de la gráfica de pronóstico de Next (LF-015)

Fecha: 2026-12-03. Pedido por el propietario tras la medición del pronóstico de
bolus_ai. Estado: el 2026-12-04 el propietario pidió prepararla «nueva»
(decisiones 1 y 2 del §5); **fase 1 implementada** en el
[ADR 0040](adr/0040-forecast-chart-activity-lane.md). El 2026-12-05 aceptó las
decisiones 3 a 6 y se implementaron las **fases 2 y 3** en el
[ADR 0057](adr/0057-forecast-band-what-usually-happens.md). El mismo día pidió
las fases 4 y 5: la **fase 4** está hecha en el
[ADR 0063](adr/0063-forecast-formula-candidates.md) (las fórmulas se miden y no
se dibujan; la decisión 7 la fijó el propietario el 2026-12-05) y de la **fase 5**, la parte que no
necesita fórmula ([ADR 0068](adr/0068-forecast-what-if-lane.md)); su línea de
glucosa sigue como propuesta. El 2026-12-05 el propietario aceptó también la
**decisión 8**: Next no reproduce la simulación de glucosa de `bolus_ai`.
Ese mismo día preguntó si hay un cálculo fiable para la curva, porque la banda
«no es muy útil», y autorizó medir dos candidatos más contra el historial de
`bolus_ai` con la decisión 7 revisada (§5, **decisión 9**):
[medición](audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md). Un modelo
ajustado con sus lecturas supera a «se queda igual» en todos los plazos y
contextos. Pidió aplicarlo («Apliquemos lo en la app») y se dibuja desde el
2026-12-05: [ADR 0076](adr/0076-glucose-trend-line.md).

Base: [revisión crítica y medición](audit/legacy-forecast-review-2026-12-03-e48c4ab8.md)
(Legacy `e48c4ab896751091f323379b17c6211aff793487`).

## 1. De dónde partimos

La medición contra 19 días reales (§7 de la revisión) dice tres cosas:

1. El pronóstico de bolus_ai falla más que suponer «la glucosa se queda como
   está» en todos los horizontes: 18 frente a 11 mg/dL a 30 min, 43 frente a 23
   a 2 h, 64 frente a 27 a 4 h. Anuncia una hipoglucemia que no ocurre en el
   26 % de los pronósticos a 2 h con una comida reciente.
2. Quitarle los parches no lo arregla: el núcleo «glucosa − insulina +
   hidratos» falla parecido y anuncia todavía más hipos falsas.
3. Lo que sí es estable es lo que le pasa de verdad al propietario: tras un
   bolo la glucosa cambia, a 2 h, entre −29 y +51 mg/dL en el 80 % de los casos.

Conclusión: **no se mejora la gráfica de bolus_ai, se hace otra desde cero.**
Next no dibuja una línea de glucosa futura calculada por fórmula hasta que una
fórmula demuestre, con datos, que acierta más que una línea plana.

## 2. Principios

- **Solo se dibuja lo que se puede sostener.** O es un hecho calculado con
  reglas ya trazadas (insulina e hidratos que quedan), o es lo que ha pasado de
  verdad (banda con sus propios datos y su número de casos).
- **Informativa.** Nunca entra en una dosis ni ofrece una acción de tratamiento.
- **Fail-closed.** Sin glucosa vigente, con IOB o COB desconocidos o con pocos
  casos, la parte afectada no se dibuja y se dice la causa real.
- **Un único motor.** Todo el cálculo vive en `shared/bolus-engine`; Android
  solo pinta. Sin literales clínicos nuevos.
- **Local.** Funciona sin red, con los registros del propio dispositivo.

## 3. Qué verá el propietario en Inicio

Una sola gráfica, de las últimas 3 h a las próximas 2 h:

1. **Pasado:** las lecturas reales (ya existe), con marcas en la hora de cada
   dosis y cada comida registradas.
2. **Ahora → +2 h, banda «lo que suele pasar»:** una zona sombreada que sale de
   la glucosa actual y se abre hasta los percentiles 10 y 90 del cambio real de
   su glucosa en situaciones parecidas, con la mediana como línea fina. Debajo,
   el texto «basado en N situaciones parecidas». No es una predicción de una
   cifra: es el margen en el que ha caído 8 de cada 10 veces.
3. **Carril inferior, «lo que queda por actuar»:** dos curvas descendentes, la
   insulina activa y los hidratos por absorber, hora a hora hasta que se agotan,
   con las mismas reglas que ya dan el IOB y el COB de Inicio. Responde a
   «¿cuánta insulina me queda y hasta cuándo?» sin inventar una glucosa.

No lleva etiqueta de «confianza», ni el nombre «Predicción IA», ni valores
recortados. Si la banda se sale de 40–400 mg/dL se corta y se marca.

## 4. Fases

Cada fase es una entrega completa, con sus pruebas y `scripts/verify.ps1`.

### Fase 1 — Carril de insulina e hidratos que quedan y marcas de eventos

**Hecha el 2026-12-04** ([ADR 0040](adr/0040-forecast-chart-activity-lane.md)):
`engine.forecast.CandidateActivityLane`, tarjeta «Lo que queda por actuar» en
Inicio y en Predicción, y marcas de dosis y comidas en la gráfica.

- Motor: función pura que, dado el registro de dosis, el de comidas, el perfil
  y un instante, devuelve la serie futura de IOB y de COB cada 5 min hasta
  cero. Reutiliza las reglas candidatas de ADR 0026/0028 (IOB) y ADR 0037 (COB);
  ninguna fórmula nueva. Estados explícitos cuando el IOB o el COB son
  desconocidos.
- Pruebas: los vectores de IOB y COB ya capturados de Legacy deben coincidir
  punto a punto con la serie; bolo dual (ADR 0038) contado una vez y solo la
  parte puesta.
- Android: carril bajo la gráfica de glucosa y marcas de dosis y comidas.
- No depende de ninguna decisión clínica nueva. **Se puede empezar ya.**

### Fase 2 — Banco de medida dentro de Next

**Hecha el 2026-12-05** ([ADR 0057](adr/0057-forecast-band-what-usually-happens.md)):
`engine.forecast.GlucoseOutcomes.bench` y la tarjeta «Banco de medida de la
glucosa futura» de Diagnóstico. Mide «se queda igual» y la mediana de la banda.

- Motor: caso de uso que recorre los registros locales (lecturas, dosis,
  comidas) y calcula, para cualquier modelo candidato, el error frente a lo que
  pasó a 30, 60 y 120 min, por contexto, junto al de «se queda igual». Es la
  medición del §7 de la revisión, pero con los datos de Next y repetible.
- Salida solo en Diagnóstico: tabla de errores y número de casos.
- Pruebas con registros sintéticos de resultado conocido.
- Sirve para todo lo que venga después: nada se dibuja sin pasar por aquí.

### Fase 3 — Banda «lo que suele pasar»

**Hecha el 2026-12-05** ([ADR 0057](adr/0057-forecast-band-what-usually-happens.md)):
`engine.forecast.GlucoseOutcomes.collect` y `band`, tarjeta «Glucosa futura» en
Inicio y en Predicción, y siembra única desde bolus_ai (solo agregados, con su
origen y periodo). El primer contexto quedó como en la medición: una dosis o
una comida en los últimos 15 min.

- Motor: a partir de los registros locales, percentiles 10, 50 y 90 del cambio
  de glucosa a +30, +60, +90 y +120 min, por contexto. Contextos iniciales, los
  mismos de la medición: tras un bolo con comida, con evento en las últimas 3 h,
  y tramo tranquilo. Cada resultado lleva su número de casos y el periodo.
- Sin casos suficientes no hay banda y se dice cuántos faltan.
- Android: zona sombreada y texto con el número de casos.
- Arranque: sembrado una vez con el historial de bolus_ai en solo lectura
  (decisión 6, 2026-12-05); desde ahí, solo datos de Next.

### Fase 4 — Modelos de fórmula, solo como candidatos

**Hecha el 2026-12-05** ([ADR 0063](adr/0063-forecast-formula-candidates.md)):
`engine.forecast.FormulaCandidates` y sus filas en el banco de Diagnóstico. Se
miden el núcleo con hidratos lineales, el término de insulina solo y el núcleo
con cada curva de insulina, y el banco cuenta las hipos anunciadas que no
ocurren. Quedan fuera el tratamiento de grasa y proteína (no hay regla trazada
y la medición no vio que cambiara nada) y el «bolo neutro» (Next no enlaza una
dosis con su comida). El porqué de las bajadas que no llegan se podrá leer en
el banco cuando Next tenga semanas de registros; hoy tiene días.

- Se implementan en el motor como candidatos **no dibujados** y se evalúan en
  el banco de medida: el núcleo con hidratos lineales, variantes de la curva de
  insulina, tratamiento de grasa y proteína.
- Primero hay que entender por qué el núcleo predice bajadas que no llegan
  (§7.4 de la revisión): reparto en el tiempo de la insulina, sensibilidad que
  no describe las correcciones, o insulina puesta por grasa y proteína que el
  modelo no ve. Puede acabar en una sugerencia de revisar ajustes, que decide
  el propietario; Next no cambia ningún ajuste solo.
- Un candidato pasa a dibujarse (como línea dentro de la banda) únicamente si
  cumple el criterio del §5, y entonces con su ADR y sus vectores.

### Fase 5 — «Con este bolo» y sustituto de `/whatif`

- Solo si la fase 4 da un modelo que pase el criterio. Junto al cálculo del
  bolo, la gráfica pesa en la decisión de la dosis: no se pone una curva que
  hoy se sabe que falla más que no poner nada.
- Mientras tanto, junto al bolo se puede enseñar el carril de la fase 1 con la
  dosis propuesta añadida: es un hecho, no una predicción.

**Hecho el 2026-12-05** ([ADR 0068](adr/0068-forecast-what-if-lane.md)), solo
el carril:

- Motor: `CandidateActivityLane.calculate(iob, cob, hypothetical)` añade un
  bolo y unos hidratos en el instante del cálculo y pregunta a los mismos
  calculadores de IOB y COB. Ninguna fórmula nueva.
- Bolo: tarjeta «Con este bolo» bajo el resultado, con lo ya anotado, la dosis
  propuesta y los hidratos de la comida. Del bolo dual, solo la parte de ahora.
- Predicción: formulario «¿Y si…?» (hidratos e insulina) que dibuja «Lo que
  quedaría por actuar». No guarda ni anota nada.

**Sigue pendiente:**

- La línea de glucosa «con este bolo» y la respuesta «a cuánto llegará» de
  `/whatif`: dependen de que un modelo de la fase 4 pase el criterio de la
  decisión 7. El propietario fijó ese criterio el 2026-12-05 (§5) y en la
  primera lectura del banco, ese mismo día, ninguna fórmula lo cumple.

**Decisión 8, aceptada por el propietario el 2026-12-05:** no reproducir esa
simulación es una diferencia funcional con `bolus_ai`. Preguntado por ella,
respondió: «Si la diferencia soporta más que una curva errónea y no fiable, adelante». `/whatif` queda cubierto
por «¿Y si…?» con esa diferencia aceptada. La aceptación no aprueba ninguna
regla clínica ni cambia la decisión 7.

**Decisión 7, fijada por el propietario el 2026-12-05:** una fórmula solo se
dibuja si su error medio es menor que el de «se queda igual» a 30, 60 y 120 min
en los tres contextos y anuncia menos de un 5 % de hipos que no ocurren, sobre
al menos 60 días de registros de Next. Sus palabras, al ver la primera lectura
del banco: «Sí, probaremos de momento así y en un futuro veremos si encontramos una mejor forma». Es un
criterio de presentación, revisable por él; no aprueba ninguna fórmula ni regla
clínica. Primera lectura (2026-12-05, dos días de registros de Next): ninguna
candidata mejora a «se queda igual» en el conjunto y ninguna hipo anunciada
ocurrió, así que no se dibuja ninguna. El banco se vuelve a leer cuando haya 60
días de registros (hacia febrero de 2027).

**Decisión 9, del propietario, 2026-12-05 (revisa la 7):** se acepta el
historial de `bolus_ai` como base de medida, sin esperar a 60 días de Next, y
una línea se dibuja solo hasta el plazo en el que gane a «se queda igual».
Preguntado «¿Lanzo esa medición contra el NAS con esos dos cambios en el
criterio?», respondió: «Sí, lánzala». Sigue siendo un criterio de presentación
y no aprueba ninguna regla clínica.

[Medición del 2026-12-05](audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md),
ajustando con los tres primeros meses y midiendo con el último:

- **Fórmula corregida con lo observado** (la idea de la corrección
  retrospectiva de Loop): descartada. A 2 h falla 37 mg/dL frente a 21 de «se
  queda igual» y anuncia un 17 % de hipos que no ocurren.
- **Modelo ajustado con sus lecturas** (nivel de ahora y cambio de los últimos
  15 y 30 min): gana en los tres plazos y los tres contextos. Error medio de
  8,2 frente a 8,7 mg/dL a 30 min, 12,6 frente a 13,9 a 1 h y 17,2 frente a
  20,7 a 2 h; el margen de 8 de cada 10 veces a 2 h pasa de 66 a 50 mg/dL de
  ancho. Añadir el registro de dosis y comidas apenas mejora.
- No predice hipoglucemias ni sirve para simular un bolo: la decisión 8 no
  cambia.

Con la decisión 9 ese modelo cumple el criterio.

**Hecho el 2026-12-05** ([ADR 0076](adr/0076-glucose-trend-line.md)), a
petición del propietario («Apliquemos lo en la app»):

- Motor: `GlucoseTrend` ajusta la recta de cada plazo en el teléfono, con las
  lecturas guardadas de los últimos 90 días y un mínimo de una semana. No se
  copia ningún coeficiente de `bolus_ai`.
- Inicio y Predicción: la tarjeta «Glucosa futura» dibuja la línea desde la
  lectura actual con el margen de 8 de cada 10 veces y debajo dice solo la
  estimación (el propietario, al verla: «con que diga la estimación el resto
  sobra»; desde el 2026-12-06, ADR 0077, sin las cifras del margen). Sin
  línea, la banda de la fase 3 y la causa.
- Diagnóstico: el ajuste de cada plazo y la línea medida en el último cuarto
  del periodo, que su ajuste no ve, junto a «se queda igual».
- No anuncia hipoglucemias ni simula un bolo: la decisión 8 no cambia.

**Medición del 2026-12-07**
([respuesta a las comidas](audit/legacy-meal-response-2026-12-07-e48c4ab8.md)),
pedida por el propietario para estudiar un pronóstico que cuente la dosis:

- La fórmula predice bajadas que no llegan porque solo ve los hidratos y sus
  comidas llevan sobre todo grasa y proteína, que también piden insulina.
- Corregida con el ratio observado de cada franja, o con grasa y proteína
  ajustadas, sigue fallando más que «se queda igual» a 4 h (43 y 34 frente a
  25 mg/dL) y anuncia hipos que no ocurren en una de cada seis comidas.
- En su historial la dosis es siempre la calculada para la comida: los datos
  no pueden validar qué pasaría con otra dosis, con ninguna fórmula.
- La línea «con este bolo» y el aviso de hipoglucemia prevista tras la dosis
  (ADR 0087) siguen parados. La decisión 8 no cambia.
- Segunda medición del día (§6 del informe): la línea actual falla más que
  «se queda igual» una hora después de una comida. Sumarle el recorrido típico
  de la franja (desayuno, comida, cena) la mejora tras una comida, sobre todo
  al mediodía (a 1 h, 22 frente a 34 mg/dL). No está dibujado: necesita su ADR.

**Hecho el 2026-12-07** ([ADR 0093](adr/0093-meal-path-on-the-trend-line.md)),
con «Sí, siembra» y «Sí, constrúyelo»:

- Motor: `MealPath` suma a la línea, tras una comida con hidratos anotados,
  el recorrido de su franja y tramo de 30 min, movido por los hidratos de esa
  comida frente a los habituales (pendiente por tramo y plazo). Con 20
  comidas o más por celda; si falta algo, la línea de antes.
- Siembra única de agregados en `meal-path-seed.db`; las lecturas propias
  hasta el final de su periodo no cuentan dos veces.
- La tarjeta dice lo mismo; solo se mueve la línea. Diagnóstico dice si se
  suma ahora o por qué no, la siembra y la medida en el último cuarto.
- No cuenta dosis, grasa ni proteína, no anuncia hipoglucemias ni simula un
  bolo: la decisión 8 no cambia.

## 5. Decisiones del propietario

| N.º | Decisión | Recomendación | Motivo |
|---:|---|---|---|
| 1 | Aceptar que Next no dibuja una línea de fórmula hasta que supere a «se queda igual» | **Sí** — aceptada el 2026-12-04 («se decidió hacerla nueva») | Es lo que dicen sus datos; dibujarla hoy sería enseñar algo peor que nada |
| 2 | Empezar por la fase 1 (carril de insulina e hidratos, marcas) | **Sí, ya** — aceptada el 2026-12-04 («prepara la gráfica de pronóstico») | No necesita decisiones clínicas nuevas y es útil desde el primer día |
| 3 | Percentiles de la banda | **10–90, con mediana** — aceptada el 2026-12-05 («10–90 con mediana (Recomendado)») | Es el margen de 8 de cada 10 veces; un 5–95 sería demasiado ancho para informar |
| 4 | Casos mínimos para dibujar la banda | **20 por contexto** — fijada por el propietario el 2026-12-05 («20 casos y siembra desde bolus_ai») | Con menos, los percentiles 10 y 90 bailan. Es un umbral estadístico, no clínico, pero lo decide él |
| 5 | Horizonte | **2 h** — aceptada el 2026-12-05 («2 horas (Recomendado)») | A 4 h el margen real tras un bolo va de −44 a +69 mg/dL |
| 6 | Arranque de la banda | **Sembrar una vez desde bolus_ai**, en solo lectura y con su autorización, marcando el origen; después solo datos de Next — aceptada el 2026-12-05 («20 casos y siembra desde bolus_ai»); siembra hecha ese día | Sin siembra la banda tardaría semanas en aparecer. Alternativa: esperar |
| 7 | Criterio para promover una fórmula a línea dibujada | **Error medio menor que «se queda igual» a 30, 60 y 120 min en los tres contextos, y menos de un 5 % de hipos anunciadas que no ocurren**, medido sobre al menos 60 días — fijada por el propietario el 2026-12-05: «Sí, probaremos de momento así y en un futuro veremos si encontramos una mejor forma» | Evita repetir el caso de bolus_ai. Revisable por el propietario |
| 8 | Paridad con la gráfica de bolus_ai | **No se reproduce** — aceptada por el propietario el 2026-12-05: «Si la diferencia soporta más que una curva errónea y no fiable, adelante» | El inventario exige cubrir el caso de uso (ver adónde va la glucosa), no copiar una curva que falla. Era una diferencia funcional con Legacy y requería su visto bueno expreso |
| 9 | Base de medida y alcance de la línea (revisa la 7) | **Historial de bolus_ai como base de medida y línea solo hasta el plazo en el que gane** — aceptada el 2026-12-05 («Sí, lánzala») | Con 60 días de Next la respuesta llegaba en febrero de 2027; los cuatro meses de bolus_ai la dan ya, con un mes de medida que el ajuste no ve |

## 6. Qué no se hace

- No se portan a Next la amortiguación «anti-pánico», el auto-ajuste por bolo,
  el multiplicador por franja, la deriva basal, las reglas por notas, el patrón
  nocturno ni el aprendizaje automático de bolus_ai.
- No se modifica bolus_ai. El fallo del bolo dividido (§3.3 de la revisión) es
  de Legacy; corregirlo allí exigiría una petición aparte del propietario.
- No se guarda en el repositorio ningún dato real: solo agregados.
