# ADR 0086: recordatorio de bolo olvidado

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM en verde; prueba
  de dispositivo escrita, sin ejecutar en el Pixel)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, que fijó las dos cifras el
  2026-12-06 («30 min, desde 15 g»); Claude lo técnico
- Evidencia clínica requerida: ninguna. El aviso no calcula ni propone dosis;
  es texto que pide comprobar si la insulina ya se puso
- Fuente de Legacy: ninguna. `bolus_ai` no tiene este aviso (comprobado en su
  `main` `e48c4ab896751091f323379b17c6211aff793487`); es una capacidad nueva de
  Next, no una sustitución
- Relacionado: ADR 0028 (registro de dosis), ADR 0037 y ADR 0045 (registro de
  comidas y correcciones), ADR 0038, 0051, 0053 y 0079 (avisos locales con
  alarma inexacta), ADR 0065 (Estado), ADR 0070 (copia local), ADR 0078 (textos)

## Contexto

Con el uso en paralelo se anotan comidas en Next que a veces se quedan sin su
dosis anotada. El propietario pidió un aviso local para ese caso y fijó sus dos
cifras: 30 minutos después de la comida y solo desde 15 g de hidratos. Ninguna
guía publicada fija estas cifras; 15 g es el mínimo que ya usa la alerta de
glucosa alta tras comer (ADR 0053). Son las únicas cifras clínicas de la
capacidad: no se añaden ventanas, márgenes ni caducidades.

Un recordatorio tardío puede empujar a una doble dosis. Por eso el aviso solo
dice lo que hay anotado y pide comprobar; nunca dice «ponte el bolo», no
calcula nada y no lleva botones de tratamiento.

## Decisión

### 1. Regla

Reglas puras en el módulo compartido `shared/missed-bolus`
(`MissedBolusReminder.decide`, id `missed-bolus-reminder-v1`), que lee el
registro de comidas y el de dosis tal como están guardados y no escribe en
ninguno. Constantes nombradas con su procedencia en `MissedBolusRules`:
`DELAY_MS` = 30 min y `MIN_CARBS_GRAMS` = 15.

Una comida merece aviso cuando se cumple todo:

1. está en vigor: ni anulada ni corregida (la corrección ocupa su lugar con la
   misma identidad, §3);
2. sus hidratos son una cantidad canónica de 15 g o más, leída exactamente del
   texto decimal (decide la parte entera); un texto que no es una cantidad es
   desconocido: no avisa y nunca cuenta como 0;
3. no va enlazada a una dosis (`dose_event_id`, anotada en el mismo acto desde
   Bolo);
4. se anotó por primera vez antes de que venciera su aviso; una comida anotada
   con una hora ya pasada en más de 30 minutos no es un olvido en curso y no
   avisa;
5. se anotó por primera vez después de que el recordatorio empezara en el
   móvil (primera ejecución, guardada): instalarlo no trae avisos de comidas
   antiguas;
6. el registro de dosis está empezado y cubre la hora de la comida (empezó a
   esa hora o antes); si no, no se puede decir «sin dosis» y no avisa;
7. **«sin dosis anotada»**: ninguna dosis rápida en vigor (no anulada; la
   corregida cuenta con su versión actual) se puso a la hora de la comida o
   después, y ninguna se anotó por primera vez a la hora en que se anotó la
   comida o después, declare la hora que declare. La segunda condición cubre la
   dosis anotada tarde con su hora real, también un prebolo anotado después de
   la comida. Una dosis corregida conserva el instante de su primera
   anotación, para que corregir hoy una dosis antigua no cierre una comida.

El aviso vence 30 minutos después de la hora en que se comió (la declarada en
una corrección, si la hay).

### 2. Límite conocido: prebolo anotado aparte y antes

Una dosis puesta antes de comer y anotada aparte antes de anotar la comida no
se relaciona con ella: no hay una ventana aprobada que diga cuánto antes de una
comida una dosis aún la cubre, y no se inventa. En ese caso el aviso sale. Por
eso su texto lo dice: «Una dosis puesta antes de comer y anotada aparte no se
tiene en cuenta en este aviso». Anotar la comida desde Bolo con su dosis, o la
dosis después de la comida, evita el aviso.

### 3. No se repite

Lo que ya se hizo se guarda por la identidad estable de la comida: el id de la
primera versión, que se conserva en cada corrección (ADR 0045). Una comida
corregida no da un segundo aviso. El aviso se marca como «avisado» **antes** de
mostrarse, así que se muestra como mucho una vez aunque el proceso muera a
mitad. Deslizarlo lo marca como «descartado». Anotar una dosis, anular la
comida o corregirla por debajo de 15 g retira el aviso que esté en pantalla.

### 4. Registro y datos

`missed-bolus.db` v1, esquema nuevo sin migraciones previas: `reminder_start`
(una fila con el instante de la primera ejecución) y `reminder_meals` (id de la
comida, `notified` o `dismissed`, instante). No guarda cantidades, horas de
comida ni dosis. Un archivo ajeno o de una versión posterior se informa y no se
toca. Está en la copia local (ADR 0070) para que un móvil restaurado no repita
avisos, en Estado como almacén de ajustes y cerrado a la instrumentación
(`MissedBolusGuard`). Sin datos clínicos en el registro técnico: solo códigos
(`missed_bolus.notified`, `missed_bolus.dose_log_unreadable`…).

### 5. Programación, reinicio y muerte del proceso

Como los demás avisos locales: una alarma inexacta
(`setAndAllowWhileIdle`), sin permisos nuevos, y un receptor no exportado sin
filtros (`MissedBolusReceiver`, añadido a la lista de `verify.ps1`). La
evaluación corre en su propio hilo:

- al abrir Next;
- tras cada lectura del registro de dosis o de comidas en la app, que sigue a
  cada anotación, corrección o anulación;
- con cada lectura que recibe el receptor de Dexcom (como las alertas de
  glucosa, ADR 0053);
- cuando salta su alarma.

La alarma sobrevive a la muerte del proceso. Se pierde al reiniciar el móvil:
la siguiente lectura de Dexcom o la siguiente apertura de Next la vuelve a
poner y muestra el aviso que haya vencido entretanto. No se pide
`RECEIVE_BOOT_COMPLETED` ni alarmas exactas: `verify.ps1` no admite permisos
nuevos, y el receptor de Dexcom ya despierta la app tras el reinicio mientras
esté activado (nace desactivado, ADR 0022 R1) y el sensor emita. Sin él, el
aviso vuelve al abrir Next.

### 6. Texto y acción

Título «Comida sin dosis anotada». Texto: «Comida de 45 g de hidratos a las
14:05 sin dosis anotada. Comprueba si ya te pusiste la insulina. Una dosis
puesta antes de comer y anotada aparte no se tiene en cuenta en este aviso.»
Si la comida es de otro día, se añade la fecha («del 5/12 a las 23:50»). Tocarlo
abre Historial, donde están la comida y las dosis; se puede deslizar. Canal
«Comida sin dosis anotada», importancia alta como los demás recordatorios. No
nombra `bolus_ai`, «Legacy» ni «Hermes» (ADR 0078).

### 7. Sin interruptor

Ningún otro recordatorio de esta clase (segunda dosis, modo enfermo) tiene
interruptor y no hay un ajuste general de avisos donde integrarlo; no se crea
una pantalla nueva. El canal se puede silenciar en los ajustes de Android, y
Estado muestra el aviso, su canal y su última ejecución.

### 8. iOS (AGENTS.md §8)

Las reglas están en `shared/missed-bolus` (Kotlin Multiplatform con destinos
iOS), sin dependencias de plataforma. Un cliente iOS programaría el aviso con
`UNUserNotificationCenter` y un `UNTimeIntervalNotificationTrigger` o
`UNCalendarNotificationTrigger` al vencimiento que da la regla, guardaría las
marcas en su almacén local y retiraría los avisos con
`removeDeliveredNotifications`. Las notificaciones programadas en iOS
sobreviven al reinicio; la reevaluación tras anotar se haría al volver la app a
primer plano. Limitación: sin ejecución en segundo plano garantizada, un aviso
programado no se puede anular si la dosis se anota en otro dispositivo; no
aplica mientras no haya sincronización.

## Decisiones pendientes

- **Caducidad del aviso.** Tras un reinicio sin lecturas de Dexcom, el aviso
  vencido sale cuando se abre Next, aunque hayan pasado horas; lleva la hora (y
  la fecha si es otro día) de la comida. Si debe dejar de avisarse pasado un
  tiempo, ese tiempo lo fija el propietario; no se inventa.
- **Prebolo anotado aparte y antes de la comida** (§2): solo se resolvería con
  una ventana aprobada.

## Consecuencias

- Capacidad nueva sin equivalente en `bolus_ai`; no cambia el motor, el cálculo
  ni ninguna regla clínica. `usableForTreatment` sigue en `false` y Next sigue
  sin autoridad de tratamiento. Nada sale del móvil.
- `verify.ps1` comprueba el receptor, la barrera de instrumentación y que el
  código del recordatorio no escribe en los registros, no envía nada, no usa
  alarmas exactas y no nombra unidades de dosis.
- Pruebas: `MissedBolusTest` (21 casos: menos de 15 g, exactamente 15 g,
  texto ilegible, dosis enlazada, dosis posterior, dosis anotada después con
  hora anterior, prebolo, dosis anulada y corregida, comida anulada, corregida
  y corregida por debajo, anotada tarde, antes del inicio, registros ilegibles
  o sin empezar, reinicio a mitad de la espera, dos comidas seguidas, aviso
  descartado), `MissedBolusTextTest`, `LocalBackupStoresTest` y
  `BackupRegistryCoverageTest`. `SqliteMissedBolusStoreDeviceTest` escrita, sin
  ejecutar en el Pixel.
