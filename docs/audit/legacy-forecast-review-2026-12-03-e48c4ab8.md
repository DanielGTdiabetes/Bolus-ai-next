# Revisión crítica del pronóstico de bolus_ai (LF-015) y hoja de decisiones

Fecha: 2026-12-03. Consulta exclusivamente de lectura.
Legacy fijado: `DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`,
resuelto de nuevo hoy con `git ls-remote`: `main` **no ha cambiado** desde la
auditoría del 2026-11-28, así que `backend/app/api/forecast.py`,
`services/forecast_engine.py`, `forecast_params_resolver.py`,
`services/math/curves.py` y `math/basal.py` son los mismos archivos.

Este documento completa
[la auditoría del 2026-11-28](legacy-forecast-2026-11-28-e48c4ab8.md): aquella
describe qué hace el código; esta explica, con números, dónde la curva es
probablemente engañosa y qué tiene que decidir el propietario. La auditoría se
ha vuelto a contrastar línea a línea con el código y se mantiene; lo que esta
revisión añade o corrige está en el §6.

Cómo se hizo: copia temporal de un solo commit fuera del repositorio, con el
push en `DISABLED`. No se ejecutó ninguna ruta, servicio, migración ni test de
Legacy, ni se tocó NAS o Render, ni se leyó ningún dato personal. Lo único
ejecutado son las funciones puras del motor con datos sintéticos
(`scripts/legacy-vectors/forecast_review_cases.py`, mismo método que los 101
vectores). Los casos que imitan lo que construiría la ruta `/current` están
montados a mano a partir de la lectura del código; la ruta no se ejecutó.

Todo lo que sigue es **comportamiento observado**, no regla aprobada. No se ha
escrito ningún motor de pronóstico en Next.

Salvo que se diga otra cosa, los ejemplos usan sensibilidad 50 mg/dL por U,
ratio 10 g/U, duración de la insulina 4 h y curva `walsh` con pico a 75 min
(los mismos valores sintéticos de los vectores, no los del propietario).

## 1. En una frase

El pronóstico de bolus_ai tiene un núcleo sencillo y razonable (glucosa de
ahora, menos lo que baja la insulina, más lo que suben los hidratos) rodeado de
una docena de parches que se añadieron para tapar los defectos del núcleo, que
no tienen procedencia y que en varios casos se contradicen o cuentan dos veces
lo mismo. El resultado depende más de qué parche se dispara que de la
fisiología.

## 2. Cómo calcula, paso a paso

Parte de la glucosa actual y avanza de 5 en 5 minutos durante 5 horas. En cada
paso suma cinco cosas:

1. **Insulina.** Cada bolo baja la glucosa `unidades × sensibilidad`, repartido
   en el tiempo según la curva de la insulina. Es la misma idea que el IOB.
2. **Hidratos.** Cada comida sube la glucosa `gramos × sensibilidad / ratio`,
   repartido según una curva de absorción con tres perfiles (rápido, medio,
   lento) cuyos números están escritos a mano en el código.
3. **Basal.** Compara la basal inyectada con una «referencia» y, si no
   coinciden, inclina toda la curva hacia arriba o hacia abajo.
4. **Tendencia.** Mira la pendiente de las últimas lecturas, le resta lo que el
   modelo ya explica y prolonga la diferencia, apagándola en unos 30 min.
5. **Amortiguación «anti-pánico».** Durante la primera hora u hora y media
   multiplica el efecto de la insulina por un factor entre 0,35 y 1 para que la
   curva no dibuje una bajada al principio.

Antes de eso retoca los hidratos (fibra, grasa y proteína «Warsaw», y un
«auto-ajuste» que inventa hidratos si el bolo parece demasiado grande) y, en el
servidor, cambia parámetros según palabras escritas en las notas, la franja
horaria, el modo enfermo, etc. Al final recorta el resultado a 20–600 mg/dL.
Después, si existen, se aplican el patrón nocturno y el modelo de aprendizaje
automático.

## 3. Dónde la curva es probablemente engañosa

Glucosa en mg/dL. «Calidad» es la etiqueta que Legacy enseña como «Confianza».

### 3.1 Un bolo exacto para la comida predice una hipoglucemia

Comida de 45 g con su bolo exacto (4,5 U) a 110 mg/dL. Por definición del ratio
y la sensibilidad, el resultado final esperado es volver a ~110.

| Caso | 30 min | 1 h | 2 h | 3 h | 5 h | Mínimo | Calidad |
|---|---:|---:|---:|---:|---:|---:|---|
| Curva `walsh`, 4 h (vector `meal_with_bolus_now`) | 84 | 47 | 58 | 74 | 98 | **47** | alta |
| Igual, con absorción de la franja 240 min | 47 | 24 | 26 | 46 | 84 | **20** (recorte) | alta |
| Curva `fiasp`, 5 h | 133 | 157 | 134 | 101 | 98 | 92 | alta |
| Curva `fiasp`, 5,5 h (lo que fuerza `/current`) | 134 | 162 | 151 | 116 | 99 | 97 | alta |

La causa es el reparto en el tiempo, no la cantidad: con `walsh` a las 2 h ha
actuado el 87 % de la insulina y solo se ha absorbido el 64 % de los hidratos
(el 50 % si la absorción configurada es de 240 min). La misma comida y el mismo
bolo dan desde «hipo grave a la hora» hasta «pico de 162 y vuelta a 99» según la
curva de insulina elegida en ajustes. Y la segunda fila es peor que la primera
porque la amortiguación «anti-pánico» se suelta sola cuando la predicción baja
de 80–90: protege justo hasta que hace falta.

### 3.2 La curva de hidratos no termina cuando dice el ajuste

El ajuste «absorción 180 min» no significa que los hidratos se absorban en 3 h:
solo estira una curva que no acaba nunca. Fracción absorbida:

| Perfil y ajuste | 1 h | 2 h | 3 h | 4 h | 5 h |
|---|---:|---:|---:|---:|---:|
| medio, 180 min | 31 % | 64 % | 81 % | 90 % | 95 % |
| medio, 240 min | 21 % | 50 % | 69 % | 81 % | 89 % |
| medio, 360 min (nota «dual») | 11 % | 31 % | 50 % | 64 % | 74 % |
| lento, 180 min | 20 % | 43 % | 59 % | 71 % | 80 % |
| lento, 300 min | 9 % | 25 % | 38 % | 50 % | 59 % |
| medio, 480 min (nota «alcohol») | 7 % | 21 % | 36 % | 50 % | 61 % |
| **COB que se muestra (lineal 4 h)** | 25 % | 50 % | 75 % | 100 % | — |

Consecuencias: con un perfil lento o una nota «dual», entre una cuarta parte y
el 40 % de los hidratos no llega a aparecer en las 5 h dibujadas, así que la
curva termina por debajo de donde debería; y el COB de la pantalla llega a cero
a las 4 h mientras la curva sigue subiendo por hidratos que «ya no existen».
Los números de los perfiles (0,9/25/60; 0,7/45/90; 0,3/40/120) no tienen
procedencia.

### 3.3 El bolo dividido se cuenta dos o tres veces

Al guardar un bolo dual, la app escribe en la nota del tratamiento
`(Split: 3 now + 3 delayed 120m)`. El pronóstico busca ese texto y añade por su
cuenta la segunda parte como un bolo futuro. Esa regla no caduca ni mira si la
segunda parte se puso, se cambió o se canceló. Además, mientras el plan dual
está activo, Inicio envía la segunda parte otra vez como `future_insulin_u`, y
cuando se administra se guarda como un tratamiento nuevo («Bolo Dividido
(Parte 2)»). El IOB que se muestra **no** lee la nota.

Comida de 60 g hace 30 min, dosis total 6 U repartida 3 + 3:

| Momento | Lo que pasó de verdad | Lo que simula `/current` | Diferencia |
|---|---|---|---|
| Esperando la 2.ª parte | 3 U puestas + 3 U previstas → mínimo 70, final 97 | 3 U + 3 U (nota) + 3 U (`future_insulin_u`) = **9 U** → 39 a las 2 h y suelo de **20** | predice hipo grave |
| 2.ª parte cancelada | solo 3 U → sube a 246 | 3 U + 3 U fantasma → mínimo 70, final 97 | oculta una subida de ~150 |
| 2.ª parte puesta hace 30 min | 3 U + 3 U → mínimo 121, final 176 | 3 U + 3 U + 3 U (nota otra vez) = **9 U** → mínimo **40** | predice hipo que no existe |

En el primer caso, además, la línea de comparación «sin el bolo futuro» solo
quita una de las dos copias, así que tampoco es la línea sin segunda parte. Y
como el IOB no cuenta la dosis de la nota, la pantalla enseña a la vez un IOB
de 3 U y una curva calculada con 6 o 9 U.

Verificado leyendo `api/forecast.py` (líneas 118–121 y 458–471, repetido en
`/simulate` 1445–1464), `frontend/src/hooks/useBolusCalculator.js:331`,
`frontend/src/pages/HomePage.jsx:63–75 y 481–500` y `services/iob.py`. Supone
que el primer tratamiento guarda solo la parte inmediata, que es lo que indica
el flujo de «Parte 2»; si guardara el total, el exceso sería mayor.

### 3.4 La amortiguación cambia la curva por una comida que ya terminó

Corrección de 2 U a 220 mg/dL:

| Caso | 30 min | 1 h | 2 h | 4 h |
|---|---:|---:|---:|---:|
| Sin nada más | 189 | 161 | 133 | 120 |
| Con un desayuno de hace 4,5 h (40 g + 4 U, ya sin insulina activa) | 203 | 179 | 143 | 133 |

Basta que exista en el historial cualquier comida de 2 g o más con un bolo a
±90 min, sea de cuando sea, para que **toda** la insulina se amortigüe al
principio de cada simulación. La regla no mira la hora de la comida.

El mismo mecanismo hace que la curva dependa de si la comida está apuntada:
6 U hace 45 min a 150 mg/dL dan 173 → 213 con la comida de 60 g registrada, y
suelo de 20 mg/dL si la comida no se apuntó. Las dos con «Confianza Alta».

### 3.5 El multiplicador de sensibilidad se aplica dos veces

El servidor calcula `sensibilidad de la franja / sensibilidad de comida`
(entre 0,4 y 1,2) y multiplica por él el efecto de la insulina… que ya está
calculado con la sensibilidad de la franja. Los hidratos no llevan el factor.
Desayuno con sensibilidad 30, comida 50 (factor 0,6), ratio 7,5:

| Caso | Final a 5 h |
|---|---:|
| 45 g + 6 U exactas, sin factor | 100 |
| Igual, con el factor del servidor | **172** |
| Corrección de 2 U a 200 (bajada esperada 60) | 164 (baja 36) |

En cualquier franja cuya sensibilidad no sea la de «comida», la curva dice que
el bolo se queda corto aunque sea exacto. El frontend del bolo calcula un
factor distinto (cociente de ratios, 0,35–1,0) para la misma simulación.

### 3.6 Grasa y proteína: doble suma e hidratos inventados

- Un tentempié sin hidratos (20 g de grasa, 25 g de proteína) se convierte en
  `/current` en 14 g de hidratos equivalentes, pero conserva la grasa y la
  proteína, y el motor les vuelve a sumar Warsaw: subida prevista de **116**
  mg/dL en vez de 62.
- «Auto-armonización»: si el bolo cubre más que los hidratos apuntados y hay
  algo de grasa o proteína, el motor **sube los gramos** hasta cuadrar con el
  bolo. 20 g con 6 U: se añaden 35 g que nadie comió. La curva deja de
  comprobar el bolo y pasa a darle la razón.
- El factor Warsaw que falta vale 0,1 en el motor y 1,0 en el resolutor.

### 3.7 Recorte a 20 y 600 sin avisar

La curva se aplana en 20 y en 600 y sigue con «Confianza Alta». Una glucosa en
mmol/L (6,5) se simula como 6,5 mg/dL y sale 20 plano con calidad alta. El
aprendizaje automático recorta distinto (20–400). Un 20 dibujado no es una
predicción: es el modelo fuera de su rango.

### 3.8 Glucosa antigua

El motor no sabe la antigüedad de la glucosa. La pantalla Predicción envía
como punto de partida la última lectura aunque no sea válida para dosis
(`ForecastPage.jsx:27–36`); el servidor acepta ese valor sin comprobar nada, y
la última lectura de Dexcom Share tampoco se comprueba. La gráfica coloca el
minuto 0 en la hora de la última lectura dibujada, no en la del cálculo. Con
una lectura de hace 40 min, la curva sale de un valor viejo, desplazada, y con
insulina e hidratos calculados para «ahora».

### 3.9 Otras

- **Curva `linear`:** el pronóstico usa un triángulo y el IOB una recta. A las
  2 h de un bolo el IOB dice que queda el 50 % y el pronóstico solo hará actuar
  el 36 %; a las 3 h, 25 % frente a 9 %.
- **Basal:** en `/current` la referencia se iguala a la basal activa, de modo
  que la deriva es casi siempre cero; solo aparece si queda menos del 5 % de la
  última dosis, y entonces predice una subida continua (120 → 328 en 5 h con
  20 U olvidadas). En `/simulate` la referencia sale de otra fuente
  (`TDD × 0,5`…) y una basal de 20 U frente a una referencia de 16 baja la curva
  42 mg/dL en 5 h sin que haya pasado nada.
- **Tendencia:** una subida o bajada de 2 mg/dL/min sin eventos se recorta a
  1,5 y añade ±44 mg/dL en total. Es la pieza más defendible, pero sus números
  (1,5; 3,5; 0,2; 30 y 15 min) tampoco tienen procedencia.
- **Bot `/whatif`:** simula los hidratos sin ningún bolo anterior, con la
  curva siempre `fiasp`, ratio y sensibilidad de «comida» a cualquier hora.
- **Fallos silenciosos:** si falla la lectura de ajustes, basal, Nightscout o
  IOB, la ruta sigue y dibuja una curva sin esa parte y sin aviso. Un
  tratamiento marcado como basal en la nota deja además una variable sin definir
  (`dur`) que puede hacer fallar toda la petición.
- **«Confianza»:** casi siempre «Alta». Solo baja por problemas de la
  tendencia. No refleja glucosa antigua, historial incompleto ni recorte.
- **«Predicción IA»:** la línea se llama así aunque no haya ningún modelo
  entrenado. Los modelos no están en el repositorio: no se pueden auditar.

## 4. Qué números no tienen procedencia

Todos los de la tabla del §9 de la auditoría. Los que más mueven la curva:

| Pieza | Literales |
|---|---|
| Absorción de hidratos | perfiles rápido/medio/lento; desplazamiento por grasa; base 180 min |
| Anti-pánico | 0,35 → 0,6 → 1; 15/45, 30/90 y 45/120 min; 0,75 → 1; liberación 90–80 mg/dL |
| Tendencia | ±1,5 mg/dL/min; ±3,5; ×0,2 tras un bolo > 1,5 U; 30 y 15 min |
| Auto-armonización | ±90 min; 110 %; tope `gramos + 3 × kcal/10` |
| Notas | alcohol 480 min; dual 360; split 300; tresiba 2500 |
| Servidor | Fiasp a 5,5 h; modo enfermo 1,3; multiplicador 0,4–1,2; basal 5 % y 15 U |
| Recorte | 20–600; ML 20–400 |

Las únicas piezas con origen declarado son las tablas de actividad de Fiasp y
NovoRapid (el código cita informes EMA «facilitados por el usuario»), sin que
el repositorio guarde la fuente para contrastarlas.

## 5. Dónde discrepan las variantes

| Aspecto | `/current` (Inicio, Predicción) | `/simulate` (bolo) | Bot `/whatif` |
|---|---|---|---|
| Historial | 12 h | 6 h | 6 h, solo hidratos, **sin bolos** |
| Franja horaria | horas del perfil | 5–11, 11–17, 17–23 fijas | siempre «comida» |
| Duración de insulina | Fiasp forzado a 5,5 h | la que envía el cliente | la del perfil |
| Curva de insulina | la del perfil | la del cliente (`linear` si falta) | siempre `fiasp` |
| Multiplicador | sensibilidades, 0,4–1,2 | cliente: ratios, 0,35–1,0 | ninguno |
| Referencia basal | actividad actual | horario del bot, `TDD × 0,5` o suma; el cliente manda 0 | sin basal |
| Notas (alcohol, dual) | sí | solo «split» | no |
| Glucosa inicial | con comprobación de antigüedad salvo la que manda el cliente | objetivo o 120 si falta | la del estado |
| Tendencia | 5 puntos | 5 puntos | 1 punto: nunca se calcula |

La misma situación da tres curvas distintas según la pantalla desde la que se
mire. Además, el COB mostrado (lineal 4 h) y el IOB mostrado (sin la dosis de la
nota, con la duración del perfil) no describen lo mismo que la curva.

## 6. Qué añade o corrige esta revisión respecto a la auditoría

- **Nuevo:** el triple recuento del bolo dividido (nota + `future_insulin_u` +
  tratamiento de la parte 2), que la línea de comparación tampoco lo quita, y
  que el IOB no cuenta esa dosis (§3.3).
- **Nuevo:** la pantalla Predicción envía una glucosa no válida para dosis como
  punto de partida (§3.8).
- **Nuevo:** tabla de fracción absorbida y su desacuerdo con el COB (§3.2).
- **Nuevo:** la amortiguación se libera sola por debajo de 80–90, de modo que
  no evita las hipos falsas más profundas (§3.1).
- **Precisión:** el `dur` sin definir (auditoría §11.5) no está dentro de un
  `try`: si el primer tratamiento con insulina es una basal por nota, la ruta
  entera responde con error.
- Lo demás de la auditoría se ha comprobado y se mantiene.

## 7. Medición contra el historial real (2026-12-03)

Autorizada por el propietario el 2026-12-03 («Sí, mídelo»). Lectura de la base
del NAS a través de Portainer, dentro del contenedor de la base de datos, con
`default_transaction_read_only=on` y solo `SELECT`. No se leyó ninguna
credencial ni la configuración del contenedor. **Todo el cálculo se hizo dentro
de la base y solo salieron las tablas de agregados de abajo**: ninguna lectura,
tratamiento, nota ni ajuste se copió a este equipo ni al repositorio. Las
consultas, en forma consolidada y con parámetros, están en
`scripts/shadow/forecast_backtest.sql`; las de este día se lanzaron una a una
con los mismos cálculos, y ese archivo tal cual aún no se ha ejecutado.

Incidencia: la primera consulta se lanzó con terminal y `psql` quedó a la
espera de un paginador. Se cerró ese proceso propio desde el mismo contenedor y
se comprobó que había terminado (código 143). No escribió nada. Las demás se
lanzaron sin terminal, con `-P pager=off` y `</dev/null`.

### 7.1 Qué se comparó

- **Periodo:** 2026-11-14 a 2026-12-03 (19 días), un punto cada 5 min: 4.846 a
  4.887 pronósticos por horizonte tras descartar glucosa caducada; 67
  tratamientos (62 con insulina, 63 con hidratos). Ningún bolo dividido ni
  extendido en el periodo, así que el fallo del §3.3 no interviene aquí.
- **Pronóstico de Legacy:** el que la propia Legacy calculó y guardó en cada
  momento (`ml_training_data_v2.baseline_bg_*`, `ml_training_pipeline.py`). Es
  el motor (`ForecastEngine`) con tendencia de 3 puntos, sin las reglas de
  `/current` (notas, multiplicador, Fiasp a 5,5 h, deriva neutra). Es una cuarta
  variante: mide el motor, no exactamente lo que se ve en Inicio.
- **Realidad:** la lectura de `glucose_readings` del mismo tramo de 5 min.
  Comprobación de alineación: la glucosa anotada en cada tratamiento coincide
  con la lectura a 2 mg/dL de media en UTC (22 y 16 con una hora de desfase).
- **Referencia:** «la glucosa se queda como está» (el valor de ahora).
- **Candidatos**, reimplementados en SQL con los ajustes que Legacy tenía en
  cada momento: núcleo (glucosa − insulina + hidratos) con hidratos lineales a
  4 h o con la curva «media»; los mismos con tendencia; con Warsaw; y «bolo
  neutro» (hidratos igualados a lo que cubre el bolo, para medir solo la forma).

Contexto: «tras bolo» = evento en los últimos 15 min; «con evento» = entre
15 min y 3 h después; «tranquilo» = sin eventos en 3 h.

### 7.2 Error absoluto medio (mg/dL)

| Horizonte | Contexto | Se queda igual | Legacy | Núcleo lineal 4 h | Núcleo «media» | Bolo neutro (lineal) |
|---|---|---:|---:|---:|---:|---:|
| 30 min | todo | **11** | 18 | 16 | 17 | 16 |
| 1 h | todo | **16** | 26 | 26 | 30 | 25 |
| 2 h | todo | **23** | 43 | 41 | 46 | 36 |
| 4 h | todo | **27** | 64 | 49 | 57 | 39 |
| 1 h | tras bolo | **22** | 34 | 24 | 47 | 32 |
| 2 h | tras bolo | **28** | 62 | 56 | 54 | 39 |
| 4 h | tras bolo | **36** | 71 | 87 | 94 | 63 |
| 2 h | con evento | **28** | 51 | 70 | 80 | 58 |
| 2 h | tranquilo | **19** | 36 | 20 | 21 | 20 |
| 4 h | tranquilo | **23** | 67 | 26 | 28 | 24 |

En las filas «tras bolo» y «con evento», la columna «media» incluye Warsaw,
que no altera las cifras. Añadir la tendencia al núcleo apenas cambia nada (41 → 40 a 2 h). La tendencia
sola iguala a «se queda igual» (11 a 30 min, 24 a 2 h): tampoco la mejora.
Añadir Warsaw con el factor de los ajustes no cambia el resultado.

### 7.3 Hipoglucemias anunciadas que no ocurrieron

Porcentaje de pronósticos por debajo de 70 mg/dL cuando la glucosa real fue de
70 o más (la glucosa real estuvo por debajo de 70 en el 0,3 % de los puntos):

| Horizonte | Contexto | Legacy | Núcleo lineal | Núcleo «media» |
|---|---|---:|---:|---:|
| 1 h | todo | 2,9 % | 10 % | 12 % |
| 2 h | todo | 12 % | 20 % | 25 % |
| 2 h | con evento | 26 % | 46 % | 60 % |
| 4 h | tras bolo | 47 % | 50 % | 55 % |

Legacy tocó el suelo de 20 mg/dL en el 3,8 % de los pronósticos a 2 h (8,5 %
con eventos) y en el 4,9 % a 4 h.

### 7.4 Sesgo y lo que pasa de verdad

- **Legacy sin eventos sube sola:** sesgo de +24 mg/dL a 2 h y +56 a 4 h en
  los tramos tranquilos. Es la deriva de la basal de esa variante (referencia =
  última dosis); `/current` la neutraliza en parte.
- **El núcleo predice bajadas que no llegan:** sesgo de −48 (lineal) y −69
  («media») a 2 h con eventos. La insulina puesta supera en torno a un 20 % la
  que corresponde a los hidratos apuntados y, sin embargo, la glucosa no baja:
  el cambio real mediano tras un bolo es +7 a 1 h, +10 a 2 h y −2 a 4 h.
- **Cambio real de la glucosa (percentiles 10–90):** tras un bolo, −20…+48 a
  1 h, −29…+51 a 2 h y −44…+69 a 4 h; en tramos tranquilos, −23…+19, −31…+28 y
  −34…+35.

### 7.5 Conclusiones y límites

1. En estos 19 días **ninguna fórmula supera a «se queda igual»** en ningún
   horizonte ni contexto. Después de una comida, todas fallan más o menos el
   doble.
2. El pronóstico de Legacy es peor que la línea plana en todos los casos: la
   sospecha del propietario era fundada.
3. **El «núcleo solo» que recomendaba el §8 tampoco vale tal cual.** Sin los
   parches predice más hipoglucemias falsas que Legacy alrededor de las comidas.
   Los parches de Legacy (amortiguación, auto-ajuste) existen para tapar ese
   sesgo, y lo reducen a medias. La recomendación del §8 se ha corregido.
4. Ni siquiera igualando hidratos e insulina («bolo neutro») la forma de la
   curva acierta: el reparto en el tiempo de la insulina y de los hidratos no
   describe lo que pasa.

Límites: 19 días y 67 tratamientos de una sola persona; los puntos de 5 min
consecutivos no son independientes, así que la muestra efectiva es del orden
de las comidas, no de los 4.800 puntos; los candidatos están reimplementados en
SQL (sin el ajuste por grasa de la curva ni el paso por puntos medios), no son
el código de Legacy; con un control bueno y pocas hipoglucemias, «se queda
igual» es una referencia difícil de batir. Nada de esto es una regla clínica.

## 8. Hoja de decisiones

**Actualizada tras la medición del §7.** Las filas 1, 2a, 2d, 3, 4 y 7 han
cambiado: los datos no respaldan dibujar ninguna línea de fórmula. El plan que
sale de aquí está en [`docs/FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md).

Ya decidido: el COB de Next es el lineal de 4 h de Legacy (ADR 0037); las
comidas se guardan con su hora; la curva es solo informativa y nunca entra en
una dosis. Next ya tiene las entradas: registro de dosis e IOB candidato
(ADR 0026, 0028), registro de comidas y COB (ADR 0037), IOB y COB en Inicio
(ADR 0036), y el bolo dual estructurado en curso (ADR 0038).

Las recomendaciones son del agente; decide el propietario.

| N.º | Decisión | Recomendación | Motivo |
|---:|---|---|---|
| 1 | **Modelo:** (a) Legacy entero, (b) solo el núcleo, (c) sin línea de fórmula | **(c) por ahora: no dibujar ninguna línea de fórmula.** En su lugar, lo que Next sabe con certeza (insulina e hidratos que quedan, hora a hora) y una banda con lo que le ha pasado de verdad al propietario en situaciones parecidas. Los modelos de fórmula siguen como candidatos en un banco de medida y solo se dibujan si superan a «se queda igual» | Antes de medir recomendaba (b). La medición (§7) dice que ni Legacy ni el núcleo superan a la línea plana y que el núcleo anuncia más hipos falsas |
| 2a | Tendencia reciente | **No dibujarla como predicción**; mantenerla como candidata en el banco de medida | En los datos iguala a «se queda igual» y no mejora al núcleo (§7.2) |
| 2b | Amortiguación «anti-pánico» | **No** | Esconde el efecto de la insulina, depende de comidas ya terminadas (§3.4) y se suelta cuando haría falta (§3.1) |
| 2c | Auto-armonización con el bolo | **No** | Inventa hidratos para dar la razón al bolo (§3.6) |
| 2d | Warsaw y fibra dentro de la curva | **Sin conversión aparte**, y pendiente de estudio en el banco de medida | Evita la doble suma del §3.6. Pero el §7.4 muestra que contar solo los hidratos apuntados predice bajadas que no llegan: cómo tratar la insulina puesta por grasa y proteína queda abierto |
| 2e | Deriva de la basal | **No** | Next no registra basal; en Legacy vale cero casi siempre y, cuando no, depende de una referencia inventada |
| 2f | Multiplicador de sensibilidad por franja | **No** | Cuenta dos veces la sensibilidad (§3.5) |
| 2g | Modo enfermo | **No**, hasta que Next tenga ese modo | El 1,3 no tiene procedencia |
| 2h | Reglas por palabras en las notas | **No** | Next tiene datos estructurados; el bolo dual (ADR 0038) da la segunda parte real, contada una vez y solo cuando se pone |
| 2i | Patrón nocturno y aprendizaje automático | **No** | No auditables; los modelos no están en el repositorio |
| 3 | **Curva de absorción de hidratos** | **La lineal de 4 h del COB**, para dibujar los hidratos que quedan; no para predecir glucosa | Medidas las dos, la lineal falla menos que la «media» de Legacy en todos los horizontes (§7.2) y coincide con el COB de Inicio. Ninguna basta para una línea de glucosa |
| 4 | Incertidumbre | **La banda es la gráfica:** percentiles 10–90 del cambio real de glucosa del propietario en situaciones parecidas, con el número de casos; sin etiqueta de «confianza» | Es lo único con procedencia (sus propios datos) y lo que mejor describe lo que pasa (§7.4). Una «Confianza Alta» sin criterio es peor que nada |
| 5 | Cuándo **no** se dibuja | No dibujar si la glucosa no está vigente, si el IOB o el COB de Next están en «desconocido», o si falta el perfil; decir la causa real | Mismo criterio fail-closed que el resto de Next. Legacy dibuja en todos esos casos (§3.8) |
| 6 | Recorte | **No aplanar:** cortar la línea donde salga de 40–400 mg/dL y marcar «fuera de escala» | 40–400 es el rango que informa el sensor Dexcom; un 20 dibujado parece una predicción y no lo es (§3.7) |
| 7 | Horizonte y paso | **Banda hasta 2 h**; insulina e hidratos que quedan, hasta que se agoten | A 4 h el cambio real tras un bolo va de −44 a +69 mg/dL (§7.4): una banda así de ancha no informa |
| 8 | Bolo dual pendiente | La curva cuenta **solo la insulina puesta**; opcionalmente una segunda línea «si pones la 2.ª parte» | Evita el recuento del §3.3 y enseña justo la comparación útil |
| 9 | Dónde aparece | **Primero solo en Inicio.** Junto al cálculo del bolo («con este bolo» / «sin hacer nada») y el sustituto de `/whatif`, en una entrega posterior | Junto al bolo la curva pesa en la decisión de la dosis; conviene conocer antes su error real |
| 10 | Nombre | «Estimación», no «Predicción IA» | No hay ningún modelo aprendido |
| 11 | **Medir contra el historial real** (solo lectura, solo agregados) | **Hecho** el 2026-12-03 (§7). Repetirlo con más días y dentro de Next | 19 días son pocos; el banco de medida de Next lo hará con sus propios registros |

Después de las decisiones: ADR, implementación en `shared/bolus-engine`,
dibujo en Inicio, pruebas y `scripts/verify.ps1`, por las fases de
[`docs/FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md).

## 9. Comandos

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacyMain = (git ls-remote $legacyUrl refs/heads/main).Split()[0]   # e48c4ab896751091f323379b17c6211aff793487
git init; git remote add origin $legacyUrl; git remote set-url --push origin DISABLED
git fetch --depth 1 origin $legacyMain; git checkout --detach FETCH_HEAD
python -I scripts/legacy-vectors/forecast_review_cases.py <copia> $legacyMain
```
