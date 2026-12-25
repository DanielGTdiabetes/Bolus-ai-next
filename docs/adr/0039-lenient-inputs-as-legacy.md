# ADR 0039: campos en blanco y cálculo sin glucosa, como bolus_ai

- Estado: **aceptado e implementado el 2026-12-04**
- Fecha: 2026-12-04
- Fase: 7. Cobertura de LF-006
- Responsables de decisión: el propietario («Sí, hazlo así», 2026-12-04, a la
  propuesta que se resume en «Decisión»); Claude lo técnico
- Evidencia clínica requerida: comportamiento observado en Legacy, candidato,
  validación pendiente
- Modifica: ADR 0024 y 0029 (un campo en blanco del formulario manual ya no es
  «desconocido») y AGENTS.md §3 y §5 en lo que aquí se dice, por decisión
  expresa del propietario

## Contexto

El propietario usa Next y `bolus_ai` en paralelo. Al calcular con campos vacíos
Next devolvía el total bloqueado; `bolus_ai` calcula. Pidió que no saliera
bloqueado.

## Legacy

`main` `e48c4ab8`; `bolus_engine.py::_calculate_core` idéntico en `bcac891`.

- Hidratos, fibra, grasa y proteína ausentes valen `0` (valores por defecto de
  la petición).
- Sin glucosa (`bg_mgdl=None`) o con glucosa caducada (`bg_is_stale`) no hay
  corrección: `corr_u = 0`, «Corrección: 0 U (Falta glucosa o antigua)». La
  comida se dosifica y la parada por hipoglucemia no se evalúa.
- El IOB no se pide: se calcula de su historial.

## Decisión

1. **Formulario manual.** Hidratos, fibra, grasa y proteína en blanco cuentan
   como `0`: es una declaración de quien escribe. Un valor no numérico sigue
   bloqueando. Una comida elegida conserva como desconocido lo que no tenga
   anotado (por ejemplo, una importación sin fibra) y Bolo lo pide. Desde el
   ADR 0127, la fibra desconocida ya no bloquea: ningún paso la necesita.
2. **Sin glucosa utilizable** (ausente, lectura caducada o retenida; una
   glucosa escrita que no es un número no lo es y bloquea, y la escrita hace
   más de 10 minutos cuenta como caducada, ADR 0082): el motor
   no calcula corrección, dosifica la comida y añade el aviso
   `glucose.unavailable_no_correction`, que la pantalla muestra con texto
   destacado: no se ha comprobado si la glucosa está baja. Una glucosa en una
   unidad no trazada sigue bloqueando. Paridad exacta en 8 vectores capturados
   (`capture_no_glucose_vectors.py`), también frente a una glucosa caducada.
   Motor `0.9.0-candidate`, conjunto v6.
3. **IOB.** No cambia: un IOB desconocido o un registro que no cubre la acción
   de la insulina bloquea el total. Nunca se toma como `0`. (El registro que
   no cubre la acción dejó de bloquear ese mismo día: ADR 0055.)
4. **Fuentes por defecto.** Hasta que el usuario elige o escribe un valor a
   mano, Bolo parte de Dexcom si hay lectura vigente y del registro de dosis si
   está empezado. Solo preselecciona una elección.
5. **Resultado bloqueado.** La tarjeta nombra una vez cada causa real en claro
   y omite los pasos que solo dependen de otro; la lista completa sigue en el
   desglose plegado.

## Riesgo aceptado

Un cálculo sin glucosa puede proponer el bolo de la comida estando bajo. Es el
comportamiento de producción; Next lo señala siempre con un aviso visible y lo
deja en el resultado y en el registro de auditoría. `bolus_ai` conserva la
autoridad de tratamiento.

## Pruebas

`CandidateNoGlucoseTest`, `CandidateEngineTest`, `NutritionCalculationTest`,
`DualDeliveryTest`, `ActivitySummaryTest`, `TestCalculationDeviceTest`.

## Reversión

Revertir el commit; no hay cambio de esquema ni de datos guardados.
