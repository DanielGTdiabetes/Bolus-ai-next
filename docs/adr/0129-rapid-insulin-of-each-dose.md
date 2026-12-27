# ADR 0129: Fiasp o NovoRapid en cada dosis

- Estado: **aceptado e implementado el 2026-12-27**; pendiente la revisión en el Pixel
- Fecha: 2026-12-27
- Responsables de decisión: el propietario (las dos insulinas, Fiasp por defecto y qué era lo antiguo); Claude lo técnico
- Evidencia clínica: ninguna. No cambia ninguna regla de cálculo
- Amplía: ADR 0028, 0045, 0064 y 0079 (registro de dosis)

## Contexto

El propietario tiene recetadas Fiasp, que es la que suele usar, y NovoRapid. El registro no decía cuál era cada dosis, así
que no se podían comparar ni tener en cuenta más adelante.

## Decisión

1. **Dato.** Cada dosis rápida guarda `fiasp` o `novorapid` (`RapidInsulin`). `insulin-doses.db` pasa a la versión 5: una
   columna nueva, sin tocar filas. Una dosis sin ese dato es anterior a la elección y se lee como Fiasp, porque así lo
   declaró el propietario («la insulina antigua ha sido todo fiasp»); la fila se queda como estaba.
2. **Dónde se elige.** En Bolo junto a «Calculadas», en «Anotar dosis» de Historial, en la segunda dosis de Inicio y en
   «Editar». Empieza en Fiasp y vuelve a Fiasp tras cada dosis, para que un NovoRapid suelto no se quede puesto. La segunda
   parte de un dual empieza en la insulina de la primera, también si esta se corrigió.
3. **Dónde se ve.** La pregunta antes de anotar dice la insulina. En las listas solo se nombra NovoRapid.
4. **Qué no cambia.** IOB, bolo, huella, auditoría y envíos a Dexcom y Nightscout no leen el dato. Repetir un anotado con
   la misma clave y otra insulina es un conflicto, no un reintento.

## Límites declarados

- El IOB de una dosis de NovoRapid se calcula con la acción guardada en Ajustes, la misma que para Fiasp. Una acción
  propia cambiaría dosis: antes hay que enseñar las cifras y que el propietario decida.
- Una versión anterior de Next no abre un registro de la versión 5.

## En la misma entrega

- «Cómo fue» se cierra a las 4 horas o en la siguiente comida (ADR 0128).
- La pluma del resultado de Bolo se dibuja más pequeña cuando el botón de anotar no cabe en pantalla, y solo desaparece si
  no basta.
- La cifra de un límite pasa al lado izquierdo de la gráfica cuando la curva pasa por encima de ella.

## Pruebas

`DoseLedgerTest`, `HistoryEditingTest`, `SqliteDoseLedgerDeviceTest` (paso de la versión 4 a la 5), `ActivityDeviceTest`,
`MealReviewTest` y `MealReviewAppTest`.

## Reversión

Revertir la integración y, en el móvil, publicar una versión que acepte la 5: el registro ya migrado no vuelve a la 4.
