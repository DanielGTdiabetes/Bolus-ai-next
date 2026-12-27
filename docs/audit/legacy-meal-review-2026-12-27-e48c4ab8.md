# Medición para «Cómo fue» cada comida

Fecha: 2026-12-27. Consulta exclusivamente de lectura.
Legacy fijado: `DanielGTdiabetes/bolus_ai@e48c4ab896751091f323379b17c6211aff793487`, comprobado hoy con `git ls-remote`.

Es **comportamiento observado** en el historial de una persona, no una regla clínica, y no es utilizable para tratamiento.

## Cómo se hizo

- Historial del NAS: con el sí del propietario («Sí, arráncala») se arrancó solo `bolus_db`, se hicieron consultas
  `SELECT` en sesión de solo lectura y se volvió a parar. Salieron solo agregados.
- Contraste en el Pixel: lectura de las bases de Next en memoria, sin escribir ni instalar nada. Solo agregados.

## Historial, del 2026-08-09 al 2026-12-06

351 comidas con insulina; 323 se pudieron juzgar. Con los límites aprobados (70 / 40 / 30 / 30; las etiquetas pueden
coincidir):

| Comida | Comidas | Nada que señalar | Subió pronto | Solo subió tarde | Acabó alta | Bajó |
|---|---|---|---|---|---|---|
| Desayuno | 106 | 94 | 11 | 1 | 1 | 1 |
| Comida | 101 | 48 | 28 | 18 | 21 | 2 |
| Cena | 116 | 66 | 4 | 43 | 16 | 4 |

- Con 30 mg/dL en el final se señalarían unas 65 comidas; con 54, 11.
- La subida tardía de la cena crece con la grasa y la proteína: 8 %, 44 % y 79 % por tercios.
- Entre comidas parecidas la variación es de unos 22 mg/dL en la comida y de 14 a 15 en desayuno y cena.

## Contraste con las últimas semanas en Next

67 comidas con dosis. Con la regla de entonces se juzgaban 38; 24 sin nada que señalar. Los límites se mantienen.
18 quedaban fuera por otra dosis o comida en 4 horas, 8 de ellas por una dosis sin comida. El propietario confirmó que ha
tenido que corregir a menudo, y por eso la ficha cuenta la corrección en vez de descartar la comida. No se ha separado
cuántas de esas 8 eran la segunda parte de un dual.
