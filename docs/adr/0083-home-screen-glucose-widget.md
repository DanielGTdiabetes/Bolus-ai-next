# ADR 0083: widget de la pantalla de inicio con la glucosa actual y «Bolo»

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM; sin probar
  todavía en el Pixel)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario (encargo «Entrega G»: glucosa actual
  con su antigüedad y acceso directo a Bolo); Claude lo técnico
- Evidencia clínica requerida: ninguna. No calcula, no muestra dosis y no
  cambia el motor, sus reglas, los bloqueos ni lo que se persiste
- Fuente de Legacy: ninguna. `bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487` no tiene ningún widget (árbol
  completo sin ficheros `widget`/`appwidget`); es una capacidad nueva de Next
- Relacionados: ADR 0023 (presentación de la lectura Dexcom y vigencia de
  10 minutos, C5 y C6), ADR 0053 (avisos de glucosa, que ya se evalúan con cada
  mensaje), ADR 0078 (textos sin nombres del proyecto), ADR 0080 (color de la
  glucosa)

## Contexto

Para ver la glucosa había que abrir Next. Un widget la deja en la pantalla de
inicio, pero un widget es una vista que dibuja otro proceso (el lanzador) y que
Android no repinta por sí solo: si se dibuja «vigente, hace 2 min» y nadie lo
vuelve a dibujar, una hora después sigue diciendo lo mismo. AGENTS.md §3 exige
que nunca se vea un dato antiguo sin su antigüedad y §5 que una lectura
caducada no se presente como actual.

## Decisión

1. **Lo que muestra es la tarjeta «Glucosa actual» de Inicio.**
   `GlucoseWidgetBlock` (puro, reloj y zona explícitos) compone la vista con
   `DexcomReadingBlock.view(...).current`: misma lectura (`readDexcomScreen`,
   solo lectura y con la barrera de recepción del ADR 0023 C6), misma vigencia
   (`ReadingFreshness`/`DexcomReadingValidity.MAX_AGE_MS`, 10 minutos
   inclusive), mismas causas y mismo color (`GlucoseHeading`, ADR 0080). No hay
   umbral, color ni regla nuevos. Textos literales:
   - vigente: «123 mg/dL» (en rojo o naranja con los límites del ADR 0080),
     «Dexcom local · vigente hasta 10 min tras la medida», «Medida hace 3 min,
     a las 10:42», «Actualizado a las 10:45»;
   - caducada: sin número, «Lectura de glucosa caducada», «Medida hace 25 min,
     a las 10:20», «Actualizado a las 10:45»;
   - sin lectura: «Sin lectura de glucosa»; receptor desactivado, política
     pendiente, bloqueo duradero o registro ilegible: «Fuente local de glucosa
     no disponible»; sin permiso: «Permiso de glucosa no concedido»; último
     mensaje rechazado: «No se pudo interpretar la lectura de glucosa»;
     conflicto: «Lecturas de glucosa en conflicto»; fuera del intervalo del
     productor: «Lectura de glucosa inválida»; fecha futura, recepción posterior
     a ahora o fecha inválida: «Hora de la lectura de glucosa anómala». Siempre
     con «Actualizado a las HH:mm» y nunca con un número;
   - antes del primer dibujo: «Leyendo el registro local…», sin número ni guion.
2. **Hora además de antigüedad.** Toda lectura que se puede fechar lleva su hora
   de medida («a las HH:mm») y el widget lleva la hora de su propio dibujo. Si el
   sistema retrasa un repintado, lo que se ve sigue siendo cierto: la medida fue
   a esa hora y el widget se dibujó a esa otra. Es la salvaguarda de fondo;
   los repintados del punto 3 son los que mantienen «hace N min» al día.
3. **Repintado.**
   - Con cada mensaje Dexcom procesado: `DexcomG7Receiver`, tras guardar y
     después de los avisos (ADR 0053), llama a `GlucoseWidget.refresh`, que
     dibuja en su propio hilo y no bloquea ni falla la recepción.
   - Periódico: una alarma `AlarmManager.set(RTC, …)` (inexacta y que no
     despierta el teléfono) cada 60 s, o antes si la cifra mostrada caduca antes
     (`nextRefreshAt` = mínimo de «ahora + 60 s» y el primer milisegundo tras la
     vigencia). Un widget solo se ve con la pantalla encendida y una alarma RTC
     vencida con el teléfono dormido se entrega al despertar, así que no gasta
     batería con la pantalla apagada y repinta justo cuando se puede mirar.
   - `updatePeriodMillis` = 30 min (el mínimo del sistema) como red de
     seguridad: rearma la cadena de alarmas, por ejemplo tras reiniciar.
   - Descartados: `updatePeriodMillis` solo (30 min de mínimo: «hace 2 min»
     podría verse durante media hora); WorkManager (15 min de mínimo y una
     dependencia nueva); alarmas exactas (exigen `SCHEDULE_EXACT_ALARM`, un
     permiso nuevo que `verify.ps1` no admite y que no hace falta gracias al
     punto 2); un `Chronometer` en el widget (contaría el tiempo, pero no
     quitaría la cifra al caducar).
   - Limitación declarada: Android puede retrasar una alarma inexacta (Doze,
     grupos de espera de la app). Entonces el widget tarda más en repintar, pero
     por el punto 2 no miente.
4. **Accesos.** Tocar la glucosa abre Inicio; «Bolo» abre Bolo. Para no tocar
   `MainActivity.kt` se reutilizan las acciones de navegación que ya abre
   (`DualReminder.ACTION_OPEN_HOME` → Inicio, `SickReminder.ACTION_OPEN_BOLUS` →
   Bolo), expuestas como `GlucoseWidget.ACTION_OPEN_HOME/ACTION_OPEN_BOLUS`. Son
   solo navegación: no se calcula, elige ni anota nada al abrir.
5. **Componente.** `GlucoseWidgetProvider` es un receptor no exportado, sin
   permiso, con un único filtro `APPWIDGET_UPDATE` (el que el sistema necesita
   para listarlo) y su `meta-data`; su alarma es un intent explícito de Next.
   `verify.ps1` comprueba esa forma y admite los ficheros del widget entre los
   consumidores de la presentación Dexcom (ADR 0019 a 0023).
6. **Lo que no hace.** No calcula bolos, no muestra dosis, IOB ni COB, no usa la
   red, no escribe en ningún almacén y no registra nada (ni en `TechnicalLog`
   ni en logcat). Durante la instrumentación la lectura del registro real la
   deniega `DexcomStorageGuard`, como en Inicio, y sin widgets colocados no se
   lee nada.

## iOS (AGENTS.md §8)

La alternativa es un widget de WidgetKit que componga la misma vista desde el
mismo modelo de presentación (`LatestReadingPresentation` del módulo compartido
`dexcom-g7-payload`). WidgetKit tampoco repinta a demanda: se le da una
*timeline* con entradas por minuto hasta la caducidad y una entrada en el
instante de caducar, y además `Text(date, style: .relative)` mantiene la
antigüedad viva sin repintar. La misma regla del punto 2 (hora de medida y hora
del dibujo siempre visibles) cubre los presupuestos de recarga de iOS. La
recepción local Dexcom en iOS es una decisión pendiente aparte (no hay difusión
equivalente), así que el widget iOS depende de ella.

## Consecuencias

- Inicio y el widget no pueden discrepar: comparten composición, vigencia y
  color; la prueba `itIsInicioCardWithTheSameColour` lo fija.
- Una alarma no exacta cada minuto mientras haya un widget colocado; al quitar
  el último (`onDisabled`, o un dibujo sin widgets) se cancela.
- Sin permisos nuevos, sin dependencias nuevas, sin cambios de esquema.

## Pruebas

- JVM: `GlucoseWidgetBlockTest` (8 pruebas): vigente con número, unidad,
  antigüedad, hora y próximo repintado; a punto de caducar (10 min exactos sigue
  vigente, el repintado cae en el primer milisegundo después); caducada sin
  número, con su antigüedad y sin color; sin lectura; fuente no disponible y
  cada causa; fecha futura, recepción posterior y fecha inválida; compuesta
  antes de la medida (sin número y sin antigüedad negativa); igualdad con la
  tarjeta de Inicio y su color; horas en la zona dada.
- Dispositivo (escritas: ninguna; harían falta): colocar el widget y comprobar
  el dibujo con un registro sintético (`SyntheticDexcomLog`), el repintado al
  recibir un mensaje (`DexcomG7ReceiverDeviceTest`) y los dos accesos. No se han
  ejecutado en el Pixel.
