# ADR 0110: la basal guardada sustituye al formulario

- Estado: **aceptado e implementado el 2026-12-17**
- Fecha: 2026-12-17
- Responsables de decisión: el propietario («aceptas pero no cambia la pantalla o de alguna forma devuelve el feedback al
  usuario, realmente no sabes si se ha aceptado o no»); Claude lo técnico
- Evidencia clínica requerida: ninguna
- Modifica: ADR 0077 §2 (el mensaje junto al botón) y ADR 0049 (el de «Glucosa al levantarme»)

## Contexto

«Guardar» en «Anotar basal» sí guardaba, pero la pantalla se quedaba igual: el mismo formulario, con las unidades en
blanco y una línea pequeña «Dosis guardada.» encima del botón. La vibración y el rebote del ADR 0077 dicen que se ha
tocado, no que se ha guardado. «Glucosa al levantarme» tenía el mismo defecto, con la línea arriba de la tarjeta.

## Decisión

Al guardar, la tarjeta del formulario pasa a ser una confirmación: «✓ Basal anotada» en grande, las unidades con su
fecha y hora leídas del registro, lo que pasó con la glucosa al levantarme si se pidió, y «Anotar otra». Se cierra el
teclado y la confirmación queda arriba de la pantalla. «Glucosa al levantarme» hace lo mismo.

- Solo se confirma lo que el registro ha aceptado. Un rechazo deja el formulario con lo escrito y su causa junto al botón.
- No queda ningún «Guardar» que tocar dos veces. «Anotar otra» abre el formulario en blanco con la hora de ese momento.
- Si se corrige esa dosis desde el historial, la confirmación enseña la corregida; si se anula, vuelve el formulario.
- Al volver a entrar en Basal, el formulario está como siempre.

No cambian el motor, los registros, los envíos ni los códigos estables.

## Pruebas

`BasalScreenTest` (texto) y `BasalDeviceTest` (confirmación a la vista, sin «Guardar», corrección, anulación y
«Anotar otra»).
