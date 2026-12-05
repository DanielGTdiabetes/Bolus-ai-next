# ADR 0061: resumen matutino de la noche como aviso local

- Estado: **aceptado e implementado el 2026-12-05** (pruebas del módulo y JVM;
  pruebas de dispositivo escritas y sin ejecutar todavía en el Pixel)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: cobertura del caso de uso «Resumen matutino de
  la noche» del bot de `bolus_ai` (LF-026, «Casos de uso del bot»), que el
  propietario marcó «conservar» el 2026-12-04, con la notificación local del
  móvil como canal
- Responsables de decisión: el propietario para conservar el caso de uso y el
  canal; Claude para lo técnico (delegación del 2026-11-28). Quedan preguntas
  abiertas al final
- Evidencia clínica requerida: ninguna nueva. Es un resumen de lectura: no
  propone dosis, no entra en el IOB, la predicción ni el bolo y no ofrece
  ninguna acción de tratamiento. Los umbrales de los eventos los declara el
  usuario, sin valores por defecto; la regla es candidata
  (`candidate_rule_not_treatment_authority`)
- Sigue el patrón de: ADR 0049 y 0054 (noches de 00:00 a 06:00 del registro
  Dexcom local, glucosa al levantarse), ADR 0051 (aviso local a la hora
  declarada, sin hora por defecto), ADR 0053 (aviso como notificación local),
  ADR 0034 (formulario con un único «Guardar»)

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-05; copia temporal fuera del repositorio, separada,
con el push deshabilitado). Fuentes en `docs/LEGACY_SOURCE_MAP.md` §25.

1. **Qué hace `/morning`.** `bot/service.py::morning_command` llama a
   `proactive.morning_summary(mode="full")` o, con `/morning alerts`,
   `mode="alerts"`. Lee de Nightscout las lecturas de las **8 horas anteriores
   al comando** (`range_hours = 8`) y calcula mínimo, máximo y última lectura
   («Glucosa actual»).
2. **Eventos previstos.** Hipo: 2 lecturas seguidas por debajo de 70
   (`min_readings_low = 2`, `v < 70`), una vez por racha, con el valor y la hora
   de la segunda. Hiper persistente: `max(1, int(20 / 5)) = 4` lecturas
   seguidas por encima de 250, una vez por racha, a la hora de la cuarta.
3. **Mensaje previsto** (`bot/llm/router.py::handle_event`): «Resumen Matutino
   (8h)», glucosa actual, «Rango: min - max mg/dL», «Hipos: N | Hipers: N» y
   como mucho 3 eventos con «... y N más.»; en modo `alerts`, solo los eventos,
   o «Noche tranquila. Sin eventos destacables.».
4. **Defecto.** `morning_summary` termina en `hypo_events = 0`: el recuento de
   eventos, la construcción del mensaje y el `_send` quedaron pegados al final
   de la función siguiente, `post_meal_feedback`, detrás de su último
   `store.save_events(events)`. Allí usan `values_chrono`, que no existe en esa
   función. `/morning` no envía nada (salvo los mensajes de error previos), y
   cuando `post_meal_feedback` llega a su final falla con `NameError`.
5. **Nunca programado.** `jobs.py` define `_run_morning` pero no lo pasa a
   `schedule_task`; solo podía ejecutarse a mano (`/morning`, `/run`).
6. **No hay función pura** ni salida real que capturar: no se generan vectores.
   Los resultados esperados de las pruebas se derivan del texto de la regla y de
   las diferencias documentadas, no de una ejecución de Legacy.

## Decisión

1. **Lógica común en `shared/basal-log`** (`MorningSummary.kt`), pura y sin
   reloj ni zona: `MorningSummaries.summarize` y `MorningSummarySchedule`.
   `MorningSummaryRules` recoge `RULE_VERSION` y el estado candidato; no hay
   umbrales clínicos en el código. Vive en `basal-log` porque reutiliza la
   noche del ADR 0049 (`NIGHT_FROM_HOUR`/`NIGHT_TO_HOUR`) y `verify.ps1` prohíbe
   que otro módulo compartido lea el registro de basal.
   iOS puede usarla igual; Android solo calcula los instantes con la zona del
   móvil, programa y muestra.
2. **Diferencias deliberadas con Legacy:**
   1. *Ventana:* la noche de 00:00 a 06:00 de la zona del móvil, extremos
      incluidos, como en los ADR 0049 y 0054, y solo una vez terminada; no las
      8 horas anteriores al comando. Con cambio de hora la noche dura 5 o 7
      horas según el reloj de pared.
   2. *Huecos:* un tramo sin lecturas de más de
      `PresentGlucoseChart.GAP_THRESHOLD_MS` (7 min, la constante técnica de la
      gráfica) se informa, y corta una racha: dos lecturas a ambos lados de un
      hueco no son «seguidas». Legacy cuenta seguidas las de la lista sin mirar
      el tiempo.
   3. *Noche incompleta o sin datos:* se dice cuántas lecturas hay, cuánto
      falta y de qué hora a qué hora, y que las cifras son solo de las lecturas
      que hay. Sin lecturas, «Sin lecturas de Dexcom…»; si el registro no se
      puede leer, la causa real. Nunca «noche tranquila» sin datos.
   4. *Última lectura:* en vez de «Glucosa actual», la última lectura con su
      hora y su antigüedad en el momento del resumen.
   5. *Glucosa al levantarse:* se añade la anotada en Basal para ese día (o «sin
      anotar», o la causa si el registro no se lee).
   6. *Modo `alerts`:* no hay dos modos. La notificación es la versión corta
      (rango, hipos e hipers, hasta 3 eventos y «… y N más.») y la pantalla, la
      completa.
   7. *Sin el defecto:* el recuento y el aviso funcionan; se programa a diario.
   8. *Umbrales declarados:* 70 mg/dL con 2 lecturas y 250 mg/dL con 4 lecturas
      son literales observados de Legacy (§25 del mapa de fuentes), no valores
      aprobados. Next no los usa por defecto: en el formulario del resumen el
      usuario declara la glucosa y las lecturas seguidas de la hipo y de la
      hiper («tocar, cambiar, Guardar»), sin valores sugeridos. La validación
      es solo estructural (enteros mayores que cero, y cada par completo o en
      blanco); no se presuponen rangos. Sin el par de un tipo, ese evento no se
      calcula y el resumen lo dice en una línea («Hipos: no se calculan, falta
      indicar…»); lecturas, cobertura, mínima, máxima, última lectura y glucosa
      al levantarse salen igual. La cuenta de «lecturas por debajo de» usa la
      glucosa de hipo declarada y no aparece sin ella. Una prueba del módulo
      demuestra que, declarando esos literales, se obtiene lo que dice el código
      de Legacy.
3. **Aviso.** La hora la declara el usuario en «Resumen de la noche» (campo
   `hh:mm`, junto a los dos pares de umbrales, y un único «Guardar»); en blanco
   no hay aviso y no hay hora sugerida. Se
   rechaza una hora anterior a las 06:00 (la noche aún no ha terminado). Una
   alarma inexacta `setAndAllowWhileIdle`, sin permisos nuevos; el receptor
   `MorningSummaryReceiver` no está exportado y no tiene filtros. El aviso sale
   una vez al día: a la hora declarada o, si el móvil no pudo mostrarlo (por
   ejemplo, tras un reinicio, que borra la alarma), al abrir Next ese mismo día.
   Si no se puede saber si ya salió, no se muestra (podría repetirse). La hora
   se recalcula con la zona actual del móvil cada vez que se evalúa. Tocar el
   aviso abre la pantalla; no tiene botones.
4. **Pantalla** «Resumen de la noche» (`native/morning`), enlazada desde
   Compañero: la última noche terminada con sus líneas, las reglas usadas, y el
   formulario del aviso. Sin avisos de política ni botones bloqueados.
5. **Almacenamiento.** `morning-summary.db` v1: la hora (con `CHECK` desde las
   06:00), los dos pares de umbrales (`CHECK` de enteros mayores que cero y de
   par completo o vacío) y los días ya mostrados. Como no se había publicado,
   el esquema final sigue siendo v1. No es historial clínico; un esquema ajeno o
   posterior se informa y no se toca. `MorningSummaryGuard` se activa en
   `ProfileIsolationTestRunner`: ninguna prueba abre el archivo real, pone la
   alarma ni muestra el aviso.
6. Nada se envía ni se sincroniza; `bolus_ai` conserva la autoridad de
   tratamiento.

## Cambios en `scripts/verify.ps1`

Solo se añaden comprobaciones; ninguna se quita ni se relaja:

- `MorningSummaryReceiver` entra en la lista de receptores propios que deben
  estar declarados una vez, no exportados, sin filtros ni permiso.
- `morning/MorningSummary.kt` y sus dos pruebas entran en la lista cerrada de
  archivos que pueden leer la presentación de Dexcom.
- Nueva comprobación: el paquete `morning` no usa red, `sendBroadcast` ni
  alarmas exactas, y el runner activa `MorningSummaryGuard`.
- Las dos clases de dispositivo nuevas se añaden a la lista `-e class`.

## Plataforma iOS

La lógica es común. iOS necesitará su propia notificación local programada; queda
como decisión pendiente del cliente iOS.

## Pruebas

- **Módulo** (`shared/basal-log`, `MorningSummaryTest`, 21): con los literales
  de Legacy declarados, hipo e hiper con sus límites (70 y 250 no cuentan) y
  rachas como en su código; sin umbrales, ningún evento y el resto igual; solo
  el tipo declarado; otros valores tal cual; validación solo estructural;
  huecos que cortan la racha, extremos incluidos, orden y ceros, sin lecturas,
  sin leer, noche sin terminar, noches de 5 y 7 horas y la programación diaria
  (también tras reinicio).
- **JVM** (`android/app`, `morning/MorningSummaryTest`, 18): última noche
  terminada, cambio de hora y de zona, resumen desde la gráfica presentada,
  causa real sin lecturas, noche incompleta, un aviso al día con los umbrales
  guardados, reinicio del móvil, día ilegible sin aviso, textos de pantalla y
  de aviso, causa de los eventos sin declarar sin ningún umbral a la vista,
  tope de 3 eventos, sin palabras de tratamiento, formulario sin valores por
  defecto (par incompleto, no enteros, cero y negativos rechazados).
  `AppNavigationTest` comprueba la pestaña.
- **Dispositivo** (escritas, sin ejecutar): `SqliteMorningSummaryStoreDeviceTest`
  y `MorningSummaryDeviceTest`; ajustes en `NavigationDeviceTest`,
  `DexcomG7ReceiverDeviceTest` y `AndroidDexcomSenderEvidenceTest` por el
  receptor nuevo.

## Decisiones resueltas en la revisión del 2026-12-05

- Ventana de 00:00 a 06:00, como Basal: se mantiene.
- Reinicio del móvil: la alarma se recupera al abrir Next, sin permiso de
  arranque.
- Un hueco de más de 7 min corta la racha: se mantiene.
- Umbrales de eventos: los declara el usuario, sin valores por defecto (opción
  B); los literales de Legacy quedan solo como evidencia.
