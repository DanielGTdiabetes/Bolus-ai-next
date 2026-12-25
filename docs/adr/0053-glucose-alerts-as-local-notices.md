# ADR 0053: avisos de glucosa como notificaciones locales del móvil

- Estado: **aceptado e implementado el 2026-12-04** (pruebas de módulo, JVM y
  de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Modificado por: [ADR 0091](0091-second-dose-reminder-and-notice-buttons.md)
  (2026-12-06): un botón pulsado quita el aviso en el acto y Compañero ofrece
  solo los botones que siguen teniendo sentido; [ADR 0122](0122-an-answer-silences-the-whole-event.md)
  (2026-12-25): un botón vale para toda la baja o toda la alta
- Fase y criterio de aceptación: cobertura funcional de los avisos de glucosa
  del bot de `bolus_ai` (LF-026, «Casos de uso del bot»), que el propietario
  decidió conservar el 2026-12-04 como notificaciones del móvil en lugar de
  Telegram
- Responsables de decisión: el propietario para conservar el caso de uso y el
  canal; Claude para lo técnico (delegación del 2026-11-28)
- Evidencia clínica requerida: ninguna nueva. Las reglas son candidatas
  observadas en Legacy (`CandidateGlucoseAlertRules`, validación `pending`),
  autorizadas para desarrollo y prueba el 2026-10-12. Los avisos son
  informativos: no entran en ningún cálculo y `usableForTreatment` es siempre
  `false`
- Sigue el patrón de: ADR 0026 (vectores capturados de Legacy), ADR 0038
  (aviso local por alarma), ADR 0034 (formulario con un «Guardar»)

## Contexto

Legacy ejecuta `guardian_check` cada 5 minutos (`backend/app/jobs.py`). Ese
trabajo llama a `companion_check` (`bot/proactive.py`), que evalúa la glucosa
con `evaluate_companion_state`, guarda «episodios» en `companion_episodes` y
envía por Telegram uno solo, el más urgente que toque (`episodes_due_for_notification`),
con los botones «✅ Entendido», «🔕 30 min» y «Descartar» (`act_on_episode`).
Next tenía en Compañero solo un aviso de «pendiente».

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-04). Fuentes en `docs/LEGACY_SOURCE_MAP.md` §20.

`evaluate_companion_state` lee 60 min de Nightscout, calcula la pendiente de los
últimos 30 min (si abarca al menos 5 min) y una predicción en línea recta a
20 min. Abre o actualiza un episodio por situación:

| Situación | Condición de Legacy | Gravedad |
| --- | --- | --- |
| Lectura retrasada | edad de la última lectura > 15 min (y nada más se evalúa) | info |
| Riesgo de hipoglucemia | glucosa ≤ 75 o predicción < 70 | crítica |
| Recuperación | hubo riesgo de hipo activo o descartado, glucosa ≥ 80 y pendiente > −0,5; caduca a los 45 min | alta |
| Alta mantenida | glucosa ≥ 180 y 3 de las 4 últimas ≥ 180; consejo según IOB ≥ 0,5 U | alta |
| Subida rápida | pendiente ≥ 1,5 y predicción ≥ 160 | media |
| Bajada rápida | pendiente ≤ −1,5 y predicción ≤ 90 | alta |
| Alta tras comer | glucosa ≥ 180 y última comida ≥ 15 g hace 90–240 min; caduca a las 5 h | alta |

Un episodio que deja de observarse se resuelve. Las preferencias del usuario
(`CompanionPreference`) eligen qué gravedades suenan (solo urgentes,
equilibrado, muy pendiente), unas horas de descanso en las que solo suenan los
urgentes y cada cuánto se repiten urgentes e importantes.

## Decisión

1. **Motor único.** `shared/bolus-engine` `org.bolusai.engine.alerts`
   (`CandidateGlucoseAlerts`) reimplementa evaluación, ciclo de vida, entrega y
   botones con los literales de Legacy. Es puro: reloj, hora local del día e
   identidades nuevas se inyectan. 32 vectores capturados con
   `scripts/legacy-vectors/capture_glucose_alert_vectors.py` (que carga
   `companion_service.py` real con almacenamiento en memoria y reloj fijo)
   comprueban paridad de estado, valor actual, predicción, episodio notificado y
   cada campo de cada episodio; `verify_legacy_vectors.py` los reproduce.
2. **Diferencias deliberadas con Legacy**, todas cubiertas por pruebas:
   - una fuente que no se puede leer es `data_quality.source_unavailable` con su
     causa real (Legacy nombra Nightscout);
   - con IOB desconocido no se da ninguno de los dos consejos de Legacy (que
     calcula con `0 U`): variante `sustained_high.active_insulin_unknown`;
   - un registro de comidas ilegible omite solo la revisión tras comer;
   - Legacy lee el reloj en cada cambio y ordena los empates por microsegundos;
     Next usa un instante por evaluación y un orden explícito de cambio;
   - un botón sobre un episodio ya no activo no cambia nada (Legacy lo reabre
     como `monitoring`);
   - horas de descanso iguales se rechazan (Legacy las leería como descanso todo
     el día).
3. **Sin valores por defecto.** Legacy crea preferencias por defecto; Next no:
   hasta que el usuario guarda el formulario no se evalúa nada. Todos los campos
   son obligatorios.
4. **Entradas en el móvil**, sin red: las lecturas guardadas de Dexcom de la
   última hora (las mismas de la gráfica de Inicio, sin rellenar nada), el IOB
   como lo calcula Bolo (ajustes y registro de dosis; bloqueado es desconocido,
   nunca `0`) y las comidas en vigor del registro local con su momento de
   comida.
5. **Cuándo se evalúa.** Tras cada mensaje del receptor de Dexcom, en un hilo
   propio (un fallo nunca llega al receptor), y con una alarma inexacta
   `setAndAllowWhileIdle` a los 5 minutos de cada evaluación mientras estén
   activados, para ver lecturas retrasadas, repeticiones y el fin del aplazamiento
   cuando no llegan lecturas. En reposo profundo Android espacia esas alarmas;
   las lecturas siguen disparando la evaluación. La alarma se pierde al
   reiniciar el móvil; abrir Next la vuelve a poner.
6. **Aviso.** Canal «Avisos de glucosa» de importancia alta; un aviso por
   episodio con el título y el texto de Legacy y sus tres botones, que llegan a
   un receptor no exportado y sin filtros. Tocarlo abre Compañero. Los avisos de
   episodios pospuestos, entendidos, descartados o resueltos se retiran.
7. **Compañero** muestra el estado, los episodios activos con el botón de su
   destino (Predicción, Bolo o Diagnóstico) y los tres botones, y el formulario
   de preferencias con un único «Guardar» (ADR 0034). Desde el 2026-12-05, por
   decisión del propietario, el formulario está en Ajustes → Avisos y Compañero
   solo muestra el estado y los episodios (ADR 0058, «1 bis»).
8. **Almacenamiento.** `glucose-alerts.db` v1: una fila de preferencias y la
   fila actual de cada episodio, como `companion_preferences` y
   `companion_episodes`. No es historial clínico ni lo lee ningún cálculo: es
   el estado de un notificador, así que se actualiza en sitio dentro de una
   transacción exclusiva con `synchronous=FULL`. Una fila de otra regla
   (`rule_set`) o que no se puede decodificar deja el almacén ilegible, nunca
   «sin avisos». Un cambio que borraría un episodio se rechaza.
9. **Aislamiento.** `GlucoseAlertStorageGuard` se activa en
   `ProfileIsolationTestRunner`: ninguna prueba abre el archivo real, evalúa en
   segundo plano, pone la alarma o muestra un aviso.

## Plataforma iOS

El motor es común. iOS necesitará su propio disparador (las lecturas de Dexcom
no llegan por broadcast) y notificaciones locales; queda como decisión
pendiente del cliente iOS.

## Pruebas

- `CandidateGlucoseAlertsTest` (módulo): los 32 vectores de Legacy y las
  diferencias deliberadas.
- `GlucoseAlertInputsTest`, `GlucoseAlertServiceTest` (JVM): conversión de
  entradas sin rellenar, sin preferencias no se evalúa, un aviso por episodio,
  botones, almacén fallido, desactivar retira avisos, IOB en el texto,
  formulario sin valores elegidos.
- `SqliteGlucoseAlertStoreDeviceTest`, `GlucoseAlertDeviceTest` (dispositivo):
  persistencia, rechazo de esquema y regla ajenos, archivo real denegado,
  formulario y botones en Compañero.

## Consecuencias

- Next cubre los avisos de glucosa sin Telegram ni servidor. `bolus_ai` sigue
  enviando los suyos durante el uso en paralelo: el propietario puede recibir
  ambos.
- Las reglas siguen candidatas; cambiar un umbral exige decisión clínica y
  nuevos vectores.
