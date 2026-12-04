# ADR 0041: Bolo en secciones plegables

- Estado: aceptada (petición del propietario, 2026-12-04)
- Ampliada por: [ADR 0047](0047-bolus-screen-only-the-calculation.md) (registros, límites e identidad
  del motor salen de Bolo).
- Alcance: presentación de la pantalla Bolo de Android; no cambia el motor, los
  bloqueos, los códigos estables ni lo que se persiste.

## Contexto

Palabras del propietario (2026-12-04), tercera vez que la pantalla sale mal:
bajo «¿Qué vas a comer?» aparecía mucho texto (origen, procedencia, base), los
menús no eran plegables, el formulario de hidratos a mano seguía abierto aunque
la comida viniera de MyFitnessPal y, tras aceptar una comida o un plato, había
que bajar hasta el final para pulsar «Calcular bolo».

Los PR #91 (tarjetas y elecciones con estilo) y #92 (causas de bloqueo en
claro) se conservan.

## Decisión

1. **Orden.** Glucosa actual → «¿Qué vas a comer?» con Comidas, Mis platos y
   Alimentos → la comida elegida → «Cálculo del bolo» → «Calcular bolo» y el
   resultado → Historial de dosis y Registro de comidas → Ajustes y detalles
   técnicos.
2. **Comida elegida, compacta.** Nombre como título, «Elegida para el bolo» (o
   la causa real si la comida cambió), los cuatro valores en una fila y
   «Abrir · Quitar del bolo · Más datos». Origen, biblioteca, alimentos de la
   comida (ADR 0043), base declarada y notas quedan plegados en «Más datos». Una base sin declarar bloquea el
   cálculo y por eso sigue a la vista.
3. **Entradas en una tarjeta de filas plegables** (hidratos, glucosa, IOB,
   ejercicio, entrega, límites). Cada fila muestra lo elegido mientras está
   plegada. Empiezan abiertas solo las que piden escribir: hidratos a mano,
   glucosa a mano, IOB a mano y ejercicio previsto (`BolusLayout`). Historial
   de dosis se abre cuando hay un total para anotar; Registro de comidas empieza
   plegado. El estado plegado se guarda en memoria mientras la pantalla se
   repinta; no se persiste.
4. **Hidratos de la comida elegida.** Hasta que el usuario elige la fuente de
   hidratos, Bolo parte de la comida elegida si la hay (o si no se pudo leer,
   para que el cálculo nombre la causa), y de «A mano» si no hay ninguna. Al
   pulsar «Usar en el bolo» la fuente pasa a la comida. Es una preselección de
   la misma clase que la de Dexcom y el registro de ADR 0039, §4. Antes, una
   comida elegida con la fuente en «A mano» y los campos en blanco calculaba la
   comida como 0 g (ADR 0039, §1) aunque la pantalla mostrara la comida; ahora
   el cálculo usa lo que se ve. Lo escrito a mano no se borra.
5. **Desplazamiento.** Tras «Usar en el bolo», Bolo muestra juntas la comida y
   «Calcular bolo» si caben, y si no, el botón. Durante 2 s (tiempo técnico de
   presentación) cada repintado (lectura de la comida, de Dexcom o del registro)
   lo vuelve a colocar.
6. El texto «en blanco cuenta como 0» pasa al interior de «Hidratos a mano».
   Desaparecen de Bolo «Entradas del cálculo» y el texto sobre la entrada
   manual.

## Pruebas

`BolusLayoutTest` (aperturas por defecto, resúmenes, preselección y «Usar en el
bolo»), `MealDraftDeviceTest` (con comida elegida, hidratos y «Más datos»
plegados y «Calcular bolo» por completo en pantalla), `TestCalculationDeviceTest`
y el resto de pruebas de Bolo sin cambios: un campo plegado conserva su
etiqueta y su valor.

## Reversión

Revertir el PR. No hay datos ni migraciones que deshacer.
