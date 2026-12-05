# ADR 0068: «Con este bolo» y «¿Y si…?» — lo que quedaría por actuar, sin glucosa futura

- Estado: **aceptado e implementado el 2026-12-05** (pruebas JVM del motor y de
  Android; la clase de dispositivo compila y queda pendiente de ejecutarse en
  el Pixel; véase «Pruebas»)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: fase 5 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md), solo la parte que el
  plan permite sin modelo de fórmula («junto al bolo se puede enseñar el carril
  de la fase 1 con la dosis propuesta añadida: es un hecho, no una
  predicción»); cobertura parcial de LF-015 y de `/whatif`
- Responsables de decisión: el propietario fijó el plan (decisiones 1 y 2,
  2026-12-04); Claude lo técnico (delegación de 2026-11-28). El propietario
  aceptó el 2026-12-05, después de esta entrega, la decisión 8 del plan (no
  reproducir la simulación de glucosa de `bolus_ai`): «Si la diferencia soporta más que una curva errónea y no fiable, adelante»
- Evidencia clínica requerida: ninguna regla nueva. Se reutilizan el IOB
  candidato (ADR 0026/0028) y el COB candidato (ADR 0037), con su validación
  pendiente. Informativo: no entra en ninguna dosis
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, resuelto el
  2026-12-05 con `git ls-remote`; solo lectura de las auditorías ya hechas con
  ese SHA
- Amplía: ADR 0040

## Contexto

`bolus_ai` enseña junto al bolo una curva de glucosa «con este bolo» y ofrece en
el bot `/whatif <hidratos>`, que responde «BG ahora X → Y», mínimo y máximo.
Según la auditoría (`legacy-forecast-2026-11-28-e48c4ab8.md` y §9 de
`LEGACY_SOURCE_MAP.md`), `/whatif` simula los hidratos sin ningún bolo
anterior, con el ratio y la sensibilidad de «comida» a cualquier hora y la
curva `fiasp` fija. La medición del 2026-12-03 mostró que esa simulación falla
más que suponer que la glucosa se queda igual. El plan decidió no dibujar una
glucosa futura por fórmula hasta que una pase el criterio (decisión 7, sin
fijar entonces y fijada el 2026-12-05,
[ADR 0063](0063-forecast-formula-candidates.md); fase 4, otra entrega).

Lo que sí se puede sostener hoy es el carril de la fase 1 con algo añadido:
cuánta insulina y cuántos hidratos quedarían por actuar, y hasta cuándo.

## Decisión

1. **Motor único.** `CandidateActivityLane.calculate(iob, cob, hypothetical)`
   recibe las mismas peticiones que el carril y un `HypotheticalActivity`
   (insulina e hidratos, cada uno `None`, `Amount` o `Unknown`). Añade al
   historial, al final y en el instante del cálculo, un bolo normal y una
   entrada de hidratos, y pregunta a los mismos `CandidateIob` y
   `CandidateCob`. El resultado es, bit a bit, el carril de un historial donde
   esos dos eventos están anotados ahora. Ni fórmula, ni literal clínico, ni
   valor por defecto nuevos; el conjunto de reglas sigue siendo
   `activity-lane-v1` y la versión del motor no cambia.
2. **Fail-closed.**
   - Un historial o una acción de la insulina desconocidos siguen bloqueando su
     serie con la misma causa: lo hipotético nunca se dibuja solo, como si no
     hubiera nada más activo.
   - Una cantidad `Unknown` bloquea su propia serie con su causa; nunca cuenta
     como «no se añade nada».
   - `Amount` cero es un «nada» declarado y no añade entrada.
   - Las entradas hipotéticas llevan identidades propias
     (`hypothetical-dose`, `hypothetical-carbs`) que entran en la huella: un
     carril con algo añadido nunca comparte huella con el IOB o el COB reales.
   - `usableForTreatment` sigue en `false` y el resultado lleva lo añadido.
3. **Bolo, «Con este bolo».** Con un cálculo con total, bajo el resultado y en
   su mismo contenedor (editar un campo lo quita junto con el resultado): el
   carril con lo ya anotado, la dosis propuesta y los hidratos de la comida del
   cálculo, como si se pusieran y comieran ahora.
   - **Bolo dual:** solo la parte «ahora» es insulina puesta (ADR 0038,
     decisión 5; ADR 0040, alternativa descartada). La segunda dosis se nombra
     en una línea y no se cuenta hasta que se anote.
   - Lo ya anotado sale siempre del registro de dosis y del de comidas, aunque
     el cálculo haya usado un IOB escrito a mano: el carril es el de Inicio.
   - Un total que no se puede escribir como dosis (más de tres decimales) no se
     redondea aquí: la serie de insulina no se dibuja y dice por qué.
4. **Predicción, «¿Y si…?».** Un formulario con «Hidratos (g)» e «Insulina
   (U)» y el botón «Ver cómo quedaría». En blanco no añade nada; un valor que
   no es un número, o negativo, no dibuja nada y dice su causa; los dos en
   blanco o a cero dicen que no hay nada que añadir. Debajo, la tarjeta «Lo que
   quedaría por actuar». Editar un campo quita el carril dibujado para las
   cantidades anteriores. El estado vive en memoria y se vacía al salir de la
   pantalla: no se guarda, no anota dosis ni comidas y ningún cálculo lo lee.
5. **Textos.** Las dos tarjetas terminan con «Es la insulina y los hidratos que
   quedarían por actuar, no una predicción de glucosa.» y dicen qué se ha
   añadido («Lo ya anotado más 3,5 U de este bolo y 45 g de esta comida,
   contados desde ahora.»). Sin avisos de política ni botones desactivados
   (AGENTS §3, 2026-11-28 y 2026-12-03): solo causas reales.
6. **No se dibuja glucosa futura** por fórmula, ni cambia la banda del
   ADR 0057, ni el banco de medida.

## Diferencia con Legacy, aceptada por el propietario (2026-12-05)

`/whatif` y la gráfica del bolo de `bolus_ai` responden «a cuánto llegará la
glucosa». Next no lo responde: enseña la insulina y los hidratos que quedarían
y, aparte, la banda «lo que suele pasar». Es una **diferencia funcional** con
Legacy. La decisión 8 del plan («no se reproduce») requería el visto bueno
expreso del propietario. Lo dio el 2026-12-05, preguntado por esta diferencia:
«Si la diferencia soporta más que una curva errónea y no fiable, adelante». `/whatif`
queda cubierto por «¿Y si…?» con la diferencia aceptada; LF-015 sigue cubierta
**en parte** solo por la decisión 7 (cuándo se dibuja una fórmula), que el
propietario fijó el mismo día (ADR 0063) y que hoy no cumple ninguna fórmula. La
aceptación no aprueba reglas clínicas ni da autoridad de tratamiento. Si una fórmula pasa el criterio de la
decisión 7 (fase 4), la línea de glucosa «con este bolo» se añadiría con su
propio ADR.

Otras diferencias, a favor de la seguridad: `/whatif` ignora los bolos
anteriores; «¿Y si…?» parte siempre de lo anotado y admite insulina además de
hidratos. No usa ratio ni sensibilidad, porque no convierte nada en glucosa.

## Alternativas descartadas

- **Simular la glucosa como `/whatif`.** Descartada por la medición y por las
  decisiones 1 y 7 del plan.
- **Sumar las cantidades en Android** a los valores del carril. Duplicaría la
  curva de insulina fuera del motor (AGENTS §4.2).
- **Contar el bolo dual entero.** La segunda dosis no está puesta (ADR 0038).
- **Redibujar a cada tecla.** Reconstruir la pantalla quita el foco del campo;
  se dibuja al pedirlo y se borra al editar, para que nunca quede un carril
  junto a cantidades que no son las suyas.

## Arquitectura

- Motor: `shared/bolus-engine`, `engine.forecast.ActivityLane.kt`
  (`Hypothetical`, `HypotheticalActivity`, segunda `calculate`). Puro y
  determinista.
- Android: `ui/WhatIfBlock.kt` (texto y validación puros, modelo en memoria y
  formulario); `ui/ActivityLaneBlock.compose` comparte la composición del
  carril; `ScreenRenderer.activityLane` dibuja las tres tarjetas con su
  etiqueta; `MainActivity` solo conecta. Ninguna lectura nueva: los registros y
  el perfil son los que Bolo y Predicción ya leen.
- Local: sin red, sin almacén, sin migración.
- **iOS:** el motor es común; el formulario es vista de plataforma sin API
  exclusiva de Android.

## Pruebas

- Motor, `ActivityLaneTest` (7 nuevas, 16 en total): con dosis e hidratos
  hipotéticos la serie es bit a bit la de un historial con esos eventos
  anotados, en las cinco curvas; añadir solo uno deja la otra serie y su huella
  como estaban; nada o cero es el carril del historial; una cantidad
  desconocida bloquea solo su serie; historial o perfil desconocidos siguen
  bloqueando y lo hipotético nunca queda solo; del bolo dual solo la parte de
  ahora; una identidad repetida bloquea.
- Android JVM, `WhatIfBlockTest` (9): validación del formulario (blanco, coma y
  punto, cero, no numérico, negativo, tres decimales ambiguos), textos de las
  dos tarjetas, igualdad del dibujo con el de los eventos anotados, bolo dual,
  cálculo que no añade nada, causas sin cero y sin avisos de política.
- Dispositivo, `WhatIfDeviceTest` (2), con perfil y registros sintéticos en
  memoria: Predicción dibuja, borra al editar, dice la causa y no anota nada;
  Bolo enseña la tarjeta bajo el resultado y la quita al editar. Añadida a la
  lista fija de `scripts/verify.ps1`. **Compila; no se ha ejecutado en el
  teléfono en esta entrega.**

## Consecuencias

- `/whatif`: cubierto con la diferencia aceptada por el propietario (decisión
  8, 2026-12-05). LF-015: cubierta con esa diferencia aceptada; decisión 7 fijada el
  2026-12-05 (ADR 0063) y, si una fórmula la cumple,
  la línea de glucosa tras la fase 4.
- Reversión: revertir los commits. No hay datos guardados, esquema ni
  migración.
