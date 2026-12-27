# ADR 0128: «Cómo fue» cada comida

- Estado: **aceptado e implementado el 2026-12-27**; pendiente la revisión en el Pixel
- Fecha: 2026-12-27
- Responsables de decisión: el propietario (idea, límites, pista del dual y límites configurables); Claude lo técnico
- Medición previa: [respuesta por comida, 2026-12-27](../audit/legacy-meal-review-2026-12-27-e48c4ab8.md)
- Evidencia clínica: ninguna externa. Los límites describen el historial de una persona y los aprobó esa persona; la
  regla es candidata (`VALIDATION = pending`, `usableForTreatment = false`)

## Contexto

El propietario pidió en cada comida del registro «una especie de estudio o de resumen de cómo ha ido el bolo con la
comida, si hemos acertado el tiempo y la cantidad o ver qué ha fallado».

El 2026-12-22 hubo un intento más amplio (curvas de absorción y de actividad superpuestas, grupos y aprendizaje por plato)
que se retiró al día siguiente (7aeabbc) sin motivo escrito. Esta versión no lo recupera: son frases y una curva.

## Decisión

1. **Dónde.** Historial, en cada comida en vigor con hidratos y con su dosis: enlace «Cómo fue», plegado. Las lecturas se
   leen al abrirlo.
2. **Cuándo.** Se cierra a las 4 horas, o en la siguiente comida con hidratos si llega antes («sí, valora solo hasta la
   próxima comida», «pon un tiempo límite entre comidas […] por ejemplo las 4 horas»; 2026-12-27, el mismo día en que se
   integró con 5 horas). Un rescate no cierra. Antes de cerrarse dice a qué hora se verá. No hay botón de «empiezo a comer»: el propietario
   lo rechazó («me estresa»). La hora es la de la comida anotada.
3. **Qué señala.** Límites aprobados el 2026-12-27, por defecto en uso:
   - bajó: menos de 70 mg/dL en las 4 primeras horas;
   - acabó alta: a las 4 horas, más de 40 mg/dL sobre el objetivo;
   - pasó de 180: la máxima de las 3 primeras horas supera 180 mg/dL y la comida no empezó ya por encima. Es la meta general
     de la ADA para después de comer («1-2 hours after beginning of the meal: less than 180 mg/dL», página para pacientes
     leída el 2026-12-27; la sección 6 de la guía no se pudo abrir) y el propietario eligió «en las 3 primeras horas»;
   - subió pronto: 30 mg/dL o más en 90 minutos, desde el mayor entre la glucosa inicial y el objetivo;
   - subió tarde: 30 mg/dL o más entre las 3 y las 4 horas, desde el mayor entre la glucosa de las 2 horas y el objetivo.
4. **Correcciones y rescates.** «He tenido que hacer muchas correcciones»: una dosis posterior sin comida se dice, con
   hora y unidades, y no descarta la comida; un rescate, igual, con sus gramos. Lo que viene después ya no es respuesta al
   bolo, así que el final y la subida tardía quedan sin comprobar. La segunda parte de un dual, también corregida, no es
   una corrección; sin poder leer los planes del dual no hay ficha.
5. **No se puede juzgar**, con su causa: ejercicio que coincide con la valoración o cuyo registro no
   se lee, modo enfermo o alcohol, o lecturas que faltan. Lo ocurrido (bajada, corrección, rescate, cifras) se dice igual.
   La siguiente comida no impide juzgar: lo visto hasta ella cuenta y lo que faltaba por ver queda «sin comprobar», con la
   hora a la que se volvió a comer.
6. **Pista del dual.** Si el bolo fue simple y la glucosa volvió a subir tarde, «Quizá mejor un bolo dual», y debajo que una sola
   comida no lo demuestra. Sin unidades. No sale si también subió pronto: con menos insulina
   al principio habría subido más. Un dual planeado cuenta como dual aunque la segunda parte no se pusiera.
7. **Objetivo.** Se lee de la petición canónica guardada con la dosis (`MealReviewInputs.target`), que conserva el del
   momento aunque Ajustes cambie. Lector estricto: otra unidad, una línea ausente o repetida, es objetivo desconocido. Es
   la única lectura de ese texto en la app y nunca alimenta un cálculo. Una dosis anotada a mano no lo tiene.
8. **Ajustes → Análisis**, «Límites de «Cómo fue»»: cinco números enteros y un «Guardar». Solo se valida que sean mayores
   que cero. Van en la copia local. Unos límites guardados ilegibles se dicen; no se cambian por los aprobados.
9. **Más dibujo que texto** (el propietario: «continúa con el mismo tipo de diseño que la actual UI, es decir más gráfico
   que texto»). Primero la curva con la comida, las dosis y el ejercicio; debajo cuatro cifras (inicio, máxima, mínima y a
   las 4 horas) y una fila con icono por cada cosa que señalar, con las piezas del ADR 0126. El color nunca va solo.
10. No propone unidades, ratio ni espera; no se envía ni se guarda ningún resultado.

## Límites declarados

- El registro de ejercicio sigue fuera de los casos de uso de cálculo (ADR 0115): `exercise/ExerciseDuringMeal.kt` lo lee
  y la ficha solo recibe si hubo ejercicio, si no lo hubo o si no se sabe.
- Un ejercicio anterior a la comida, una comida anterior reciente y la basal no se tienen en cuenta.
- Un postre anotado como otra comida cierra la primera en ese momento.
- Una subida entre las 4 y las 5 horas ya no se ve: «Subió tarde» y la pista del dual salen menos que con 5 horas.
- La hora del bolo respecto a la comida (pinchado antes o después) no se tiene en cuenta.
- La hora anotada puede no ser la hora real de empezar a comer: por eso dice «subió pronto» y no «esperaste poco».
- «La última vez» (comparar con comidas parecidas) queda aplazada: entre comidas parecidas la variación es de 14 a
  22 mg/dL.

## Constantes técnicas

Una lectura vale para un instante a 7 minutos o menos, el mismo hueco que la gráfica; hacen falta 40 de los 48 tramos de
cinco minutos de las 4 horas y 10 de los 12 de la última. Si la siguiente comida la acorta, la
misma proporción de los tramos que queden.

## Pruebas

`MealReviewTest` (regla), `MealReviewAppTest` (registros, textos, formulario), `TestCalculationTest` (el objetivo se lee
del texto que escribe hoy el motor), `BackupRegistryCoverageTest` y `ActivityDeviceTest` (enlace en Historial).

## Reversión

Revertir la integración. Sin migraciones; queda sin uso el archivo de preferencias `meal-review`.
