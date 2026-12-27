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
2. **Dónde se elige.** En Ajustes → Cálculo, «Insulina rápida que uso», plegado y con su «Guardar». Una primera versión
   tenía el selector en cada bolo; el propietario, al ver las capturas: «hubiera preferido que la selección de la insulina
   estuviera en el menú de opciones, ya que no es habitual estar cambiando en cada bolo». Todas las dosis nuevas (Bolo,
   «Anotar dosis» y segunda dosis) se anotan con ella. Sin guardar otra es Fiasp. Una dosis suelta de la otra se cambia en
   Historial → «Editar». El ajuste va en la copia local.
3. **Dónde se ve.** La pregunta antes de anotar dice siempre la insulina. En Bolo y en las listas solo se nombra NovoRapid.
   Un ajuste guardado que no se puede leer lo dice en Ajustes; mientras, se anota Fiasp y la pregunta lo nombra.
4. **Espera antes de comer, una por insulina.** El propietario: «creo que la app no tiene en cuenta los 5 minutos de espera
   de la Fiasp o de los 15 aprox. de la NovoRapid»; a la propuesta de una espera para cada una, «Sí, añádela». La regla del
   ADR 0069 es la misma; solo los minutos son los de la insulina en uso. Esquema de contenido 14 del perfil, con
   `pre_bolus_wait_novorapid`; `pre_bolus_wait` pasa a ser la de Fiasp. La espera de una nunca vale para la otra: sin la
   suya, «sin configurar». «Poner 5 min y 15 min» escribe las que estén vacías con los valores de `bolus_ai`
   (`SettingsPage.jsx`, `main` `e48c4ab896751091f323379b17c6211aff793487`) y solo se guardan con «Guardar». La glucosa mínima
   y la antigüedad de la lectura siguen siendo comunes. Guardar otra insulina descarta el resultado que hubiera en Bolo.
5. **Qué no cambia.** IOB, bolo, su huella y los envíos a Dexcom y Nightscout no leen el dato; en la auditoría solo cambia el
   resultado de la espera. Repetir un anotado con
   la misma clave y otra insulina es un conflicto, no un reintento.

## Límites declarados

- El IOB de una dosis de NovoRapid se calcula con la acción guardada en Ajustes, la misma que para Fiasp. Una acción
  propia cambiaría dosis: antes hay que enseñar las cifras y que el propietario decida.
- Una versión anterior de Next no abre un registro de la versión 5 ni unos ajustes con la espera de NovoRapid.

## En la misma entrega

- «Cómo fue» se cierra a las 4 horas o en la siguiente comida (ADR 0128).
- La pluma del resultado de Bolo se dibuja más pequeña cuando el botón de anotar no cabe en pantalla, y desaparece si no
  basta; si aún falta, la pantalla se desplaza lo justo sin tapar el total. Los botones − y + se alinean con la cantidad.
- La cifra de un límite pasa al lado izquierdo de la gráfica cuando la curva pasa por encima de ella.

## Pruebas

`DoseLedgerTest`, `HistoryEditingTest`, `SqliteDoseLedgerDeviceTest` (paso de la versión 4 a la 5), `ActivityDeviceTest`,
`MealReviewTest`, `MealReviewAppTest`, `ProfileNovoRapidWaitTest`, `PreBolusWaitTest` y `ClinicalProfilePreBolusDeviceTest`.

## Reversión

Revertir la integración y, en el móvil, publicar una versión que acepte la 5: el registro ya migrado no vuelve a la 4.
