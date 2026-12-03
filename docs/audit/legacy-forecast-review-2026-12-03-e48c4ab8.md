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

## 7. Lo que no se ha podido medir

Todo lo anterior demuestra incoherencias internas, no cuánto se equivoca la
curva frente a la realidad. Eso solo se sabe comparando lo que la curva habría
dicho con lo que la glucosa hizo después. Se puede hacer con el historial real
del propietario, en solo lectura (`SELECT`), sin copiar ningún dato al
repositorio y dando solo agregados (error absoluto medio a 30, 60 y 120 min,
por modelo candidato). **Requiere autorización expresa del propietario**; no se
ha hecho.

## 8. Hoja de decisiones

Ya decidido: el COB de Next es el lineal de 4 h de Legacy (ADR 0037); las
comidas se guardan con su hora; la curva es solo informativa y nunca entra en
una dosis. Next ya tiene las entradas: registro de dosis e IOB candidato
(ADR 0026, 0028), registro de comidas y COB (ADR 0037), IOB y COB en Inicio
(ADR 0036), y el bolo dual estructurado en curso (ADR 0038).

Las recomendaciones son del agente; decide el propietario.

| N.º | Decisión | Recomendación | Motivo |
|---:|---|---|---|
| 1 | **Modelo:** (a) Legacy entero, (b) solo el núcleo, (c) sin pronóstico | **(b) Solo el núcleo:** glucosa actual − insulina + hidratos, con las mismas curvas de insulina del IOB de Next | Casi todos los ejemplos engañosos del §3 salen de los parches o del servidor, no del núcleo. El núcleo se puede explicar y comprobar con una resta. Reproducir (a) obligaría a portar decenas de literales sin origen |
| 2a | Tendencia reciente | **Sí, como candidata**, con los números de Legacy trazados, y confirmarla con la medición del punto 11 | Es lo único que mira lo que el sensor está haciendo ahora, y es donde un modelo así acierta más (primeros 30 min). Sin ella la curva ignora una subida evidente |
| 2b | Amortiguación «anti-pánico» | **No** | Esconde el efecto de la insulina, depende de comidas ya terminadas (§3.4) y se suelta cuando haría falta (§3.1) |
| 2c | Auto-armonización con el bolo | **No** | Inventa hidratos para dar la razón al bolo (§3.6) |
| 2d | Warsaw y fibra dentro de la curva | **No por separado:** la curva usa los mismos gramos que usa el COB de Next | Una sola conversión; evita la doble suma del §3.6 |
| 2e | Deriva de la basal | **No** | Next no registra basal; en Legacy vale cero casi siempre y, cuando no, depende de una referencia inventada |
| 2f | Multiplicador de sensibilidad por franja | **No** | Cuenta dos veces la sensibilidad (§3.5) |
| 2g | Modo enfermo | **No**, hasta que Next tenga ese modo | El 1,3 no tiene procedencia |
| 2h | Reglas por palabras en las notas | **No** | Next tiene datos estructurados; el bolo dual (ADR 0038) da la segunda parte real, contada una vez y solo cuando se pone |
| 2i | Patrón nocturno y aprendizaje automático | **No** | No auditables; los modelos no están en el repositorio |
| 3 | **Curva de absorción de hidratos** | **Elegirla con datos (punto 11)** entre dos candidatas: la lineal de 4 h del COB y la «media» de Legacy. Si no se mide, la **lineal del COB** | Es la decisión que más mueve la curva (§3.1). Con la del COB, el número de Inicio y la gráfica cuentan lo mismo: cuando el COB llega a cero la curva deja de subir. La «media» de Legacy puede ajustarse mejor, pero sus números no tienen origen y no coincide con el COB |
| 4 | Incertidumbre | **Línea discontinua sola**, sin etiqueta de «confianza» ni banda, hasta tener el error medido; después, si se quiere, una banda con ese error real | Una «Confianza Alta» sin criterio es peor que nada (§3.9). No se inventa una banda |
| 5 | Cuándo **no** se dibuja | No dibujar si la glucosa no está vigente, si el IOB o el COB de Next están en «desconocido», o si falta el perfil; decir la causa real | Mismo criterio fail-closed que el resto de Next. Legacy dibuja en todos esos casos (§3.8) |
| 6 | Recorte | **No aplanar:** cortar la línea donde salga de 40–400 mg/dL y marcar «fuera de escala» | 40–400 es el rango que informa el sensor Dexcom; un 20 dibujado parece una predicción y no lo es (§3.7) |
| 7 | Horizonte y paso | **5 h cada 5 min, como Legacy**, y acortarlo después si la medición muestra que a partir de cierta hora no vale | Permite comparar las dos apps en paralelo desde el primer día |
| 8 | Bolo dual pendiente | La curva cuenta **solo la insulina puesta**; opcionalmente una segunda línea «si pones la 2.ª parte» | Evita el recuento del §3.3 y enseña justo la comparación útil |
| 9 | Dónde aparece | **Primero solo en Inicio.** Junto al cálculo del bolo («con este bolo» / «sin hacer nada») y el sustituto de `/whatif`, en una entrega posterior | Junto al bolo la curva pesa en la decisión de la dosis; conviene conocer antes su error real |
| 10 | Nombre | «Estimación», no «Predicción IA» | No hay ningún modelo aprendido |
| 11 | **Medir contra el historial real** (solo lectura, solo agregados) | **Sí, antes de escribir el motor** | Es lo único que responde a «¿está bien hecho?». Decide los puntos 2a, 3 y 7 con números en vez de opiniones |

Después de las decisiones: ADR, implementación en `shared/bolus-engine` con
vectores capturados, dibujo en Inicio, pruebas y `scripts/verify.ps1`.

## 9. Comandos

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacyMain = (git ls-remote $legacyUrl refs/heads/main).Split()[0]   # e48c4ab896751091f323379b17c6211aff793487
git init; git remote add origin $legacyUrl; git remote set-url --push origin DISABLED
git fetch --depth 1 origin $legacyMain; git checkout --detach FETCH_HEAD
python -I scripts/legacy-vectors/forecast_review_cases.py <copia> $legacyMain
```
