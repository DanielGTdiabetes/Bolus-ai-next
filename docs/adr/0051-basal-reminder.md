# ADR 0051: recordatorio local de basal

- Estado: **aceptado e implementado el 2026-12-04** (pruebas de módulo, JVM y
  de dispositivo)
- Fecha: 2026-12-04
- Modificado por: [ADR 0091](0091-second-dose-reminder-and-notice-buttons.md)
  (2026-12-06): «15 min» y «Omitir hoy» quitan el aviso antes de guardar
- Fase y criterio de aceptación: sustituto del recordatorio de basal del bot de
  Telegram (LF-016, LF-026)
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28)
- Evidencia clínica requerida: ninguna. Es un aviso; no propone dosis ni cambia
  ningún cálculo. No hay hora por defecto
- Sigue el patrón de: ADR 0038 (`DualReminder`: alarma inexacta, receptor no
  exportado) y ADR 0046 (registro local de basal)

## Auditoría de Legacy

`main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura.

- `jobs.py`: `basal_reminder` cada 45 min; `proactive.basal_reminder` con
  `BasalReminderConfig` (`enabled` falso por defecto, horario con nombre, hora
  y unidades). Comprueba el estado del día (hecha, descartada, detectada,
  pospuesta) y si ya hay basal anotada hoy.
- Mensaje «¿Te has puesto la basal de hoy? (X U)» con «✅ Registrar»,
  «⏰ 15 min» (pospone 15 min) y «❌ Omitir hoy». Silencio entre avisos de
  `SILENCE_WINDOWS_MINUTES["basal"] = 180`.
- «Smart timing» (media + 35 min con historial) y cálculo de basal tardía.

## Decisión

1. Reglas puras en `shared/basal-log` (`BasalReminderRules`): avisa desde la
   hora declarada si la basal del día no está anotada; vuelve a avisar cada
   180 min hasta medianoche; «15 min» pospone 15 min; «Omitir hoy» o una basal
   anotada lo callan hasta mañana. Un registro de basal que no se puede leer
   cuenta como anotada: no se avisa sobre un dato desconocido.
2. Formulario en Basal: hora `hh:mm` y un «Guardar»; en blanco no hay
   recordatorio. Sin hora sugerida.
3. Una alarma inexacta (`setAndAllowWhileIdle`) sin permiso de alarma exacta;
   `BasalReminderReceiver` no exportado, sin filtros. Al abrir Next, al guardar
   o corregir una basal y al guardar la hora se recoloca la alarma. La hora es
   la del reloj de pared de ese día, también con cambio de horario.
4. La notificación abre Basal y ofrece «15 min» y «Omitir hoy». Next no anota
   nada desde la notificación: la dosis se anota en el formulario.
5. `basal-reminder.db` v1 (ajuste y estado del día), barrera de instrumentación;
   las pruebas no ponen alarmas ni avisos reales.

## No portado

- «Smart timing», varios horarios y unidades esperadas: la hora es la que
  declara el usuario. El texto muestra la última dosis anotada, no una prevista.
- Cálculo de basal tardía: es una regla clínica sin aprobar.

## Pruebas

`BasalReminderTest`; `RotationSuppliesReminderTest` (formulario, ventana con
cambio de horario); `SqliteBasalReminderStoreDeviceTest`;
`RotationSuppliesDeviceTest` (guardar la hora).
