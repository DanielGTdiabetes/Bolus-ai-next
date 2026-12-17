# ADR 0109: preguntar antes de sustituir la glucosa al levantarme

- Estado: **aceptado e implementado el 2026-12-17**
- Fecha: 2026-12-17
- Responsables de decisión: el propietario («si guardo la glucosa al levantarme pero luego me inyecto la basal más tarde
  sobrescribe la glucosa con la del momento de la basal»); Claude lo técnico
- Evidencia clínica requerida: ninguna
- Amplía: ADR 0104

## Contexto

En el registro del Pixel del 2026-12-16 (solo horas) hay una glucosa al levantarse guardada a las 04:32 y otra a las
05:08; la basal de ese día se anotó a las 07:47. La regla del ADR 0104 se cumplió: la dosis no sustituye la glucosa de un
día que ya la tiene. La segunda la guardó la propia tarjeta «Glucosa al levantarme»: se rellena sola con la última
lectura, su «Guardar» se parece al de «Anotar basal» y cuenta la última de cada día, así que sustituía sin decirlo.

## Decisión

«Guardar» en «Glucosa al levantarme» pregunta si ese día ya tiene una: dice las dos con su hora, recuerda que la dosis se
guarda en «Anotar basal» y ofrece «Dejar la que hay» o «Sustituir». Sin otra ese día, guarda como siempre. Corregirla
sigue siendo posible; nada se borra (el registro conserva ambas).

No cambia el motor, «Impacto cambios» ni el esquema. Las glucosas ya sustituidas antes no se tocan.

## Pruebas

`BasalScreenTest` (texto) y `BasalDeviceTest` (dejar y sustituir).
