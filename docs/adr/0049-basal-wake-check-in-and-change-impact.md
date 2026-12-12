# ADR 0049: glucosa al levantarse e «Impacto cambios» de la basal

- Estado: **aceptado e implementado el 2026-12-04** (pruebas del módulo, JVM y
  de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: cobertura de LF-016 (basal: check-ins,
  escaneo nocturno y evaluación de cambios)
- Responsables de decisión: el propietario, que el 2026-12-04 pidió comparar
  el efecto de un cambio de dosis de basal durante los días siguientes, eligió
  la opción A («igual que bolus_ai») y, ante el defecto descrito abajo,
  respondió «Sí, ambas»: corregir el día del cambio y calcular las noches
  automáticamente. Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. La regla es la candidata
  observada en Legacy, con sus literales tal como están allí; validación
  pendiente y sin autoridad de tratamiento
- Amplía: ADR 0046 (registro local de basal, `basal-doses.db` pasa a v2),
  ADR 0034 (formularios con un único «Guardar»)

## Contexto

La gráfica de 24 h del ADR 0046 no responde a la pregunta que interesa al
propietario: si el último cambio de dosis de basal mejoró la glucosa. bolus_ai
tiene esa función: «Impacto cambios» (`/basal/evaluate-change`, botones de 7 y
14 días). Usa dos datos: la glucosa al levantarse («☀️ Al Levantarme», un
check-in por día) y el escaneo nocturno de 00:00 a 06:00 («🌙 Analizar
noche»).

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`
(`backend/app/services/basal_engine.py`, `basal_repo.py`, `api/basal.py`,
`jobs.py` y `frontend/src/pages/BasalPage.jsx`):

1. **Cambio.** Suma las dosis por `effective_from`, toma el total del último
   día y busca hacia atrás el primer día cuyo total difiera en más de 0,5 U. Si
   hay menos de dos días con dosis, «No hay suficientes datos diarios.»; si no
   hay diferencia, «Dosis estable, sin cambios recientes.».
2. **Día del cambio (defecto).** El código asigna `change_date = dates[0]`, el
   **último** día con dosis. Su propio comentario dice que el día debía ser el
   del inicio de la nueva dosis. Con la dosis anotada cada día (lo que hace «Al
   Levantarme»), el periodo «después» empieza hoy, tiene un check-in y el
   resultado es casi siempre «Datos posteriores insuficientes». El vector
   `daily_logging_takes_the_last_day` lo reproduce.
3. **Ventanas.** Antes: `[cambio − días, cambio)`. Después: `[cambio,
   cambio + días)`. Días: 7 o 14.
4. **Estadísticas por ventana.** Para cada ventana se calcula:
   - el número de check-ins;
   - la media al despertar;
   - la fracción de despertares por encima de 130 mg/dL;
   - la fracción por debajo de 80 mg/dL;
   - las noches con hipo entre los resúmenes nocturnos existentes.

   Si hay menos de 4 check-ins antes, «Faltan datos previos (n=…, min 4).».
   Si no hay ninguno después, «Faltan datos posteriores.». Si hay menos de 4
   después, «Datos posteriores insuficientes (n=…, min 4).».
5. **Puntuación y veredicto.** La puntuación es la fracción por encima de 130,
   más la fracción por debajo de 80, más 1 si hay 2 o más noches con hipo.
   - Si la puntuación baja 0,15 o más, mejoró.
   - Si sube 0,15 o más, empeoró.
   - En otro caso, si la media al despertar baja 10 mg/dL o más:
     - empeoró si aumentan las noches con hipo;
     - si no, mejoró.
   - Si nada de lo anterior se cumple, sin cambios significativos.
6. **Check-in.** Guarda la última lectura de Nightscout (o un valor manual) con
   la fecha de la lectura. Hay uno por día (`ON CONFLICT … DO UPDATE`): cuenta
   el último.
7. **Noche.** Lee las lecturas entre las 00:00 y las 06:00 del día, con los
   extremos incluidos (`$gte`/`$lte`). Descarta los valores nulos o cero. Hay
   hipo si alguna lectura está por debajo de 70; sin lecturas no hay resumen.
   El escaneo automático de las 7:00 escribe solo con
   `autoscan_write_enabled`, que por defecto es `False`. Si no, solo cuenta la
   noche que el usuario analiza a mano. Una noche sin resumen cuenta como noche
   sin hipo.
8. Legacy guarda cada evaluación en `basal_change_evaluation`, pero ninguna
   pantalla la vuelve a leer (solo exportación y purga).

## Decisión

1. **Regla de Legacy en el módulo común.** `shared/basal-log`
   (`BasalChangeEvaluation.kt`) contiene `EvaluateBasalChange`, que es puro y
   determinista. `BasalChangeRules` recoge los literales de Legacy con su
   procedencia, `RULE_VERSION` y el estado
   `candidate_rule_not_treatment_authority`. Las cuentas se hacen en coma
   flotante binaria y en el mismo orden que Legacy: totales por día, medias,
   fracciones y puntuación.
2. **Única diferencia: el día del cambio** es el primer día de la dosis actual
   (`dates[i-1]`), por decisión del propietario. Cuando la dosis nueva solo
   está anotada en su primer día, coincide con Legacy. Todo lo demás es igual.
3. **Check-in local.** «Glucosa al levantarme» es un formulario de Basal con un
   único «Guardar».
   - El valor y la hora empiezan con la última lectura Dexcom local, cuya
     antigüedad se muestra.
   - Si la lectura no se toca, se guarda como `dexcom`; si se cambia o se
     escribe, como `manual`.
   - El día es el día local de la hora.
   - Se guarda como el evento `BasalEvent.CheckIn`, append-only, y cuenta el
     último de cada día (como la sustitución de Legacy, sin borrar el
     anterior).
   - No hay política de vigencia: Legacy guarda la última lectura con su edad.
     Next la muestra y la guarda con su instante.
4. **Noches automáticas**, por decisión del propietario.
   - Al pulsar «Evaluar», las noches salen del registro Dexcom local.
   - Para cada día del periodo, se toman las lecturas que muestra la gráfica
     entre las 00:00 y las 06:00 de la zona del móvil, con los extremos
     incluidos.
   - Solo cuentan las noches que ya han terminado.
   - Si el registro Dexcom no se puede leer, no se compara: una noche no leída
     no es una noche sin hipo (fail closed).
   - Se aplica la misma regla de Legacy: hipo por debajo de 70 y se descarta
     el cero.
5. **Sin persistencia de la evaluación.** Se calcula al pulsar y no se guarda
   (no tiene lector en Legacy y el ADR 0034 evita historiales ocultos).
6. **`basal-doses.db` v2.** La versión 2 añade la tabla `basal_check_ins`:
   - append-only por triggers;
   - con `CHECK` de fuente, instante y día;
   - con un espacio de identificadores compartido con `basal_events` mediante
     triggers.

   La subida de v1 a v2 solo se aplica a un fichero que sea exactamente v1;
   cualquier otro se deja intacto y se informa.
7. **Pantalla.** El orden es: lectura actual, «Anotar basal», «Glucosa al
   levantarme», gráfica de 24 h, «Impacto cambios» (botones «Evaluar (7
   días)» y «Evaluar (14 días)») e historial. El resultado lleva el veredicto,
   el motivo, el cambio y las estadísticas de las dos ventanas. «Sin cambios
   significativos» no se presenta como «insuficiente», a diferencia de la web
   de Legacy.
8. Nada de esto entra en el IOB, la predicción ni el bolo. No se sincroniza ni
   se envía a Legacy, Dexcom o Nightscout.

El [ADR 0104](0104-basal-dose-and-wake-glucose-one-save.md) une la dosis y
este check-in en un solo «Guardar» (casilla del formulario de la dosis) y
trae la lectura de la hora que se indique.

## Fuera de alcance (LF-016 sigue parcial)

- Aviso de «BG matinal elevada en los últimos 3 registros» del check-in
  (objetivo 110 + 20).
- «Estado basal» (consejo).
- Calculadora de retraso.
- «Basal activa».
- Historial de 14 días con despertar y noche.
- Recordatorio y bot (LF-026), zona de inyección (LF-020) y envío a Dexcom
  (LF-031).

El aviso, «Estado basal», la calculadora de retraso y el historial de 14 días
se añadieron después en el
[ADR 0054](0054-basal-status-timeline-and-late-dose.md); la «Basal activa» no
se porta, por decisión del propietario del 2026-12-04.

## Pruebas

- **Vectores de Legacy.** `scripts/legacy-vectors/capture_basal_change_vectors.py`
  ejecuta `evaluate_change_service` y `scan_night_service` de Legacy con una
  sesión y un cliente falsos en memoria. Genera `BasalChangeLegacyVectors.kt`
  (20 evaluaciones y 7 noches), y `verify_legacy_vectors.py` lo reproduce en
  `verify.ps1`.
- **Módulo** (`BasalChangeEvaluationTest`):
  - paridad de cada vector con el día de Legacy;
  - flujo completo igual cuando los días coinciden;
  - la diferencia documentada;
  - noches;
  - check-in, validación e idempotencia;
  - totales sin dosis anuladas ni sustituidas;
  - calendario.
- **JVM** (`BasalScreenTest`):
  - fuente `dexcom` o `manual` y antigüedad;
  - noches de 00:00 a 06:00 ya terminadas;
  - comparación completa con su texto;
  - bloqueo sin noches o sin registro;
  - dosis estable sin lecturas.
- **Dispositivo:**
  - `SqliteBasalLogDeviceTest`: subida de v1 conservando filas, v1 alterado
    sin subir, check-ins tras reabrir, triggers e identificadores
    compartidos;
  - `BasalDeviceTest`: check-in desde la lectura, «Evaluar (7 días)» con
    noches inyectadas, y causa visible sin registro Dexcom.
