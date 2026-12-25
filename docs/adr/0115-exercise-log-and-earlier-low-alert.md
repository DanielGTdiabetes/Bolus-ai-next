# ADR 0115: registro de ejercicio y aviso de baja adelantado

- Estado: **aceptado e implementado el 2026-12-25**
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («prepara para hacerlas todas»; y a «Ejercicio anotado: ¿quieres un
  interruptor, apagado al principio, para que el aviso de baja salte antes?», «100 durante, 80 después»); Claude lo técnico
- Evidencia clínica: declaración EASD/ISPAD 2020 sobre MCG y ejercicio en DM1, https://doi.org/10.1111/pedi.13105 (§5.1)
- Modificado por: [ADR 0122](0122-an-answer-silences-the-whole-event.md): el riesgo de siempre suena una vez tras el aviso
  adelantado, sin repetirse cada vez que la previsión cruza el límite, y contestado conserva su respuesta
- Amplía: ADR 0053 (alertas de glucosa) y ADR 0047 (anotar en Historial). El ejercicio previsto de Bolo (ADR 0031) no
  cambia

## Contexto

El ejercicio solo reducía un bolo previsto en Bolo y no quedaba anotado. El riesgo de hipoglucemia sigue durante horas
después, y el aviso de baja (75 mg/dL o menos) no lo tenía en cuenta.

## Decisión

### Registro

- `shared/exercise-log` y `exercise-log.db`, solo de añadir, como el de comidas: inicio, minutos o «en marcha»,
  intensidad (baja, moderada o alta, las del ADR 0031) y nota. Corregir y anular son eventos enlazados.
- Historial lleva «Anotar ejercicio» plegado, con hora, minutos, intensidad y «Guardar», o «Empezar ahora» y
  «Terminar». Se lista por días con las dosis y las comidas y se edita o se anula igual. Inicio lo marca en la gráfica.
- Solo puede haber uno en marcha. Al terminar, los minutos se redondean hacia arriba.
- No entra en el bolo, el IOB, el COB, Autosens ni la comprobación de ISF, y no se envía a Dexcom ni a Nightscout.

### Aviso adelantado

Interruptor «Avisar antes de una baja con ejercicio» en Ajustes → Avisos, con el mismo «Guardar». Nace apagado;
ausente es apagado. Va en la copia local. Con él y las alertas de glucosa activadas, el riesgo de hipoglucemia avisa con:

| Momento | Límite | Fuente |
|---|---|---|
| Ejercicio en marcha o dentro de sus minutos | 100 mg/dL o menos | 5,6 mmol/L al empezar |
| Desde que termina hasta 15 horas después | 80 mg/dL o menos | 4,4 mmol/L después y de noche; bajas típicas de 6 a 15 h después |
| Lo demás | 75 mg/dL o menos | ADR 0053, sin cambios |

La declaración da 80 mg/dL como mínimo para los 90 minutos siguientes y la noche, y admite 90 o 100 con más riesgo.
Mantener 80 de forma continua hasta las 15 horas es la decisión del propietario.

- Solo cambia el límite de la glucosa actual. La previsión a 20 minutos, la bajada rápida, el modo, el descanso y las
  repeticiones son los de antes. El aviso dice «con ejercicio» y su límite; es el mismo episodio crítico, así que
  también suena en el descanso y sale a pantalla completa si está elegido.
- El límite es una entrada explícita del motor (`AlertInput.raisedLowAtOrBelowMgDl`). Sin ella, las alertas y sus 32
  vectores de Legacy son los de antes.
- **Sin vaivén entre riesgo y remontada.** La remontada fija (80 mg/dL) coincidiría con el límite nuevo o quedaría por
  debajo. Con límite adelantado se exige la misma distancia que ya hay entre 75 y 80: remonta desde 105 mg/dL durante y
  desde 85 después. Entre el límite y esa cifra el episodio sigue como estaba.
- **Responder al aviso adelantado no calla el de siempre.** Si después se llega a la regla fija, el episodio se abre de
  nuevo, se haya pulsado «Entendido», «30 min» o «Descartar».
- **Un ejercicio sin fin** cuenta como en marcha hasta que la persona lo termina, lo corrige o lo anula. No se inventa una
  duración máxima: Compañero enseña «Ejercicio en marcha», desde qué hora, y «Terminar».
- **Un registro ilegible** deja el límite de siempre y Estado dice la causa. Nunca calla un aviso.

## Límites

- Si el límite adelantado termina con un aviso adelantado abierto, el episodio se cierra sin «ha remontado». Lo mismo
  pasa si una baja de verdad había subido ya a la franja del aviso adelantado.
- Un ejercicio olvidado en marcha mantiene los 100 mg/dL hasta que se termina.
- Bolo no ofrece anotar el ejercicio previsto: al anotar la dosis vacía el formulario y pasa a Inicio.
- La regla es candidata (`usableForTreatment = false`); no concede autoridad de tratamiento.

## Pruebas

`ExerciseLogTest`, `ExerciseAlertRulesTest`, `CandidateGlucoseAlertsRaisedLowTest` (vaivén, respuestas, límite que
termina), `ExerciseLowAlertTest`, `ExerciseBlockTest`, `GlucoseChartBlockTest`, `LocalBackupStoresTest`; en el
dispositivo, `SqliteExerciseLogDeviceTest` y `ExerciseDeviceTest`.
