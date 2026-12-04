# ADR 0055: un registro recién empezado calcula, como bolus_ai

- Estado: **aceptado e implementado el 2026-12-04**
- Fecha: 2026-12-04
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario («Sí, cámbiala», 2026-12-04, a la
  propuesta que se resume en «Decisión»; después: «no hace falta ni que avise»,
  «es una regla ilógica, hay momentos que tienes 0 IOB», «quiero que funcione
  ya completamente»); Claude lo técnico
- Evidencia clínica requerida: comportamiento observado en Legacy, candidato,
  validación pendiente
- Modifica: ADR 0026 §3.1, ADR 0028 y ADR 0037 (la ventana de cobertura deja de
  bloquear), ADR 0039 punto 3 y AGENTS.md §3 y §5 en lo que aquí se dice, por
  decisión expresa del propietario

## Contexto

El propietario probó Bolo en el Pixel con comida de MyFitnessPal, lectura de
Dexcom y ajustes en uso. El total salió bloqueado con «El registro de dosis aún
no cubre toda la acción de la insulina»: había empezado el registro hacía menos
tiempo que la duración de la insulina. `bolus_ai` calcula en ese caso. Para él
la espera es un círculo: no se puede empezar a registrar si no calcula.

## Legacy

`main` `e48c4ab896751091f323379b17c6211aff793487`;
`backend/app/services/iob.py::compute_iob_from_sources` y `compute_cob_linear`,
ya trazados en ADR 0026 y ADR 0037. Legacy suma las dosis y las comidas que
tiene; no comprueba desde cuándo es completo su historial. Sin tratamientos, el
IOB y el COB son `0`.

## Decisión

1. **IOB.** Un historial que empieza después de `ahora − max(DIA, duración
   efectiva) − duración extendida máxima` ya no bloquea. `CandidateIob` calcula
   con las dosis que hay, exactamente igual que con un historial completo, y
   añade el código `iob.history.shorter_than_action` a los avisos del
   resultado. Un registro recién empezado y sin dosis da `0 U` calculado.
2. **COB.** Lo mismo para las 4 horas: `CandidateCob` calcula y añade
   `cob.history.shorter_than_window`.
3. **Sin aviso en pantalla**, por decisión del propietario. El código queda en
   el resultado del motor y en el registro de auditoría del cálculo
   (`iob.warning`); la huella del IOB sigue incluyendo desde cuándo cubre el
   historial, así que un cálculo con registro corto es distinguible después.
4. **Lo que sigue bloqueando.** Registro sin empezar, sin leer o ilegible;
   historial que no llega al instante de cálculo; cobertura incoherente; dosis
   o comida fuera de la cobertura, futura, duplicada o no positiva; acción de
   la insulina ausente o inválida. Ninguno pasa a ser `0`.
5. **Motor** `0.11.0-candidate`. Los conjuntos de reglas y los vectores de
   Legacy no cambian: la fórmula es la misma y los 19 vectores de IOB y los de
   COB se reproducen sin tocar.

Los códigos `iob.history.insufficient_window` y
`cob.history.insufficient_window` dejan de emitirse, y sus frases en Inicio y
Bolo se retiran.

## Riesgo aceptado

Si hubo una dosis de insulina rápida antes de empezar el registro y no se
anotó, el IOB calculado es menor que el real y el bolo propuesto, mayor; con
una comida anterior sin anotar, el COB es menor. Es el comportamiento de
producción de `bolus_ai` con un historial incompleto. El propietario lo acepta
para su uso personal y en paralelo. `usableForTreatment` sigue en `false` y
`bolus_ai` conserva la autoridad de tratamiento.

## Pruebas

`CandidateIobTest` (registro corto calcula con el mismo valor bit a bit que uno
completo, lleva el código y cambia la huella; sin empezar sigue bloqueando),
`CandidateCobTest`, `ActivityLaneTest`, `DoseHistoryCalculationTest`,
`TestCalculationTest`, `ActivitySummaryTest`.

## Reversión

Revertir el commit; no hay cambio de esquema ni de datos guardados.
