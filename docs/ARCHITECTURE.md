# Arquitectura de Bolus AI Next

## Decisión principal

Bolus AI Next adopta una arquitectura **local-first**. Es el sustituto previsto
de Bolus AI Legacy y debe alcanzar paridad funcional aprobada ejecutando en el
dispositivo móvil las funciones clínicas críticas y conservando el estado
operativo necesario para seguir funcionando sin NAS, Render o Telegram.

## Principios

1. Seguridad clínica por encima de disponibilidad o comodidad.
2. No asumir valores clínicos por defecto cuando falten datos.
3. IOB desconocido nunca equivale automáticamente a 0 U.
4. No usar glucosa antigua como si fuera actual.
5. No reutilizar silenciosamente datos nutricionales antiguos.
6. Un evento confirmado se registra localmente antes de cualquier sincronización.
7. La sincronización debe ser idempotente y no recalcular decisiones ya confirmadas.
8. El estado local es la fuente de verdad durante el uso diario.
9. Las integraciones de red añaden capacidades, pero no deben formar parte del camino crítico del cálculo.

## Componentes previstos

```text
Bolus AI Next
├── shared/
│   └── bolus-engine/        # Motor clínico común y determinista
├── android/                 # Aplicación Android
├── ios/                     # Futuro cliente iOS
├── docs/                    # Arquitectura, migración y reglas
└── tests/                   # Vectores y pruebas de regresión
```

## Motor clínico

Debe aislarse del UI y de la red. Como mínimo deberá cubrir:

- ratios de hidratos;
- ISF/CF;
- objetivos;
- IOB;
- DIA/curva de acción;
- correcciones;
- fibra y reglas nutricionales que se validen;
- límites máximos;
- redondeos;
- condiciones de bloqueo de seguridad.

Antes de implementarlo se auditará el motor actual de `bolus_ai` y se crearán vectores de referencia para demostrar paridad.

La autorización del propietario del 2026-10-12 (AGENTS.md §3) permite implementar
y ejecutar reglas candidatas trazadas para pruebas durante el desarrollo,
incluidas entradas reales con sus limitaciones. La validación pendiente no
impide ese trabajo; los resultados no tienen autoridad de tratamiento.
Se conserva una única implementación en `shared/bolus-engine`.

## Persistencia local

La aplicación Android deberá utilizar una base de datos durable, previsiblemente Room/SQLite, para almacenar al menos:

- glucosa y metadatos de origen;
- comidas y revisiones;
- alimentos normalizados;
- cálculos/recomendaciones;
- bolos confirmados;
- perfil clínico y versión/config hash;
- cola de sincronización e idempotency keys.

### Primer adaptador: borradores de comida

`shared/meal-drafts` define el modelo KMP y el puerto de persistencia para
borradores y platos guardados. Android implementa el puerto con SQLite y conserva
revisiones append-only. Los campos nutricionales son ausencia o texto introducido;
el módulo no interpreta números ni aplica reglas. Guardar no crea recomendación,
ingesta confirmada, tratamiento ni item de sincronización. Véase el
[ADR 0008](adr/0008-local-meal-drafts.md).

La revisión de entrada de Bolo consume `ReviewMealSelection` del mismo módulo:
SQLite (v2 en adelante) guarda una referencia a una revisión inmutable y la lee junto a la
última revisión. La UI distingue selección ausente, fallo y obsolescencia sin
reemplazar el snapshot. La selección sobrevive al relanzamiento y no constituye
ingesta, cálculo ni confirmación. Véase el
[ADR 0009](adr/0009-local-meal-selection.md).
La retirada explícita usa el mismo puerto compartido: elimina solo el slot dentro
de una transacción y devuelve ausencia tras confirmar el commit. No modifica
revisiones ni esquema; fallos e intentos en curso mantienen el bloqueo.
Desde el ADR 0034 («Comidas») platos y borradores son formularios sin
historial ni restauración: SQLite v4 conserva solo la revisión actual de cada
comida y la elegida para Bolo mientras lo esté, poda en la misma transacción de
cada escritura y protege con disparadores la última revisión y la elegida. La
consulta de revisiones y la restauración de los ADR 0010 y 0011 se retiraron;
`restored_from` queda como dato heredado.

### Perfil clínico local

`shared/clinical-profile` define contenido, catálogo, decimal canónico, huella
SHA-256, reglas de transición, política de escritura y casos de uso. Android lo
persiste en `clinical-profile.db`, independiente de `meal-drafts.db`, con
versiones que nunca se reescriben, protegidas por triggers. Desde el ADR 0034
cada guardado conserva solo la versión nueva y los eventos sobre ella
(`ProfileRetention`, marca `RetentionMark`). Cada versión lleva su unidad de
glucosa junto a sus valores. Ni el motor ni `ReadOverview` dependen del módulo, y
`verify.ps1` lo comprueba. Véase el [ADR 0012](adr/0012-local-clinical-profile.md).

La confirmación de datos (ADR 0014) vive en el mismo módulo: completitud
estructural, eventos `confirm`/`revoke` append-only fuera de la huella,
validación conjunta de versiones y eventos (`ProfileRecord`), política común y
estado en cuatro dimensiones con elegibilidad clínica siempre bloqueada. El
adaptador Android usa `clinical-profile.db` v5 (tabla `profile_limits` del
ADR 0025, que desde el ADR 0027 guarda también DIA y pico, tabla
`profile_insulin_curve` del ADR 0027 y tabla `profile_retention` del
ADR 0034), verifica el esquema por definición al abrir y al migrar desde v1,
v2, v3 o v4, y evalúa la política y la conservación en una transacción
exclusiva. La pantalla de Ajustes → Cálculo presenta esos estados y
llama a los casos de uso (`readState`, `confirmRequest`, `revokeRequest`,
`record`, `resolvePending`); no decide reglas ni abre SQLite. Bolo muestra un
texto fijo sobre el perfil. Desde el ADR 0017 sus detalles técnicos muestran el
informe del perfil a través del mismo modelo, sin modificar versiones, franjas
ni eventos. La apertura de SQLite de la primera lectura puede crear o migrar el
esquema, como en Ajustes. Véase el
[ADR 0014](adr/0014-clinical-profile-confirmation-eligibility.md).

### Contrato de indisponibilidad v2 y traductor del perfil

`shared/bolus-engine` contiene, junto al contrato v1 congelado, el contrato v2
(`InputUnavailability`, `InputUnavailabilityReport`): los 13 motivos v1 más
`unconfirmed`, admitido solo para `profile`, con detalle de dominio en códigos
de texto validados, copias defensivas y `@Throws` hacia Swift. El módulo común
`shared/profile-unavailability` traduce un `ProfileGateState` recibido a un
informe v2. Depende del perfil y del contrato. El motor y el perfil no dependen
de él. Lo consumen la pantalla del perfil (Ajustes → Cálculo), que muestra el
informe del estado que ya presenta en un bloque técnico plegado
([ADR 0016](adr/0016-profile-unavailability-consumer.md), opción A), y
«Detalles del bloqueo» de Bolo y Diagnóstico
([ADR 0017](adr/0017-bolo-profile-unavailability-details.md)). Allí
`BlockingDetails` combina en un único informe v2 glucosa, IOB y comida elevadas
desde v1 con las causas del perfil, leídas del mismo `ClinicalProfileModel`.
Solo esas pantallas inician lecturas del perfil y ninguna escribe en él.
`ReadOverview`, `ScreenRenderer` y el motor siguen sin usarlo. `ReadOverview`
sigue sin leer el perfil y emite `input.profile.policy_not_approved` estático
(D7), que ya no se muestra porque todo informe válido del perfil lo contiene. Véanse el [ADR 0015](adr/0015-profile-unavailability-contract.md)
y el [contrato v2](contracts/unavailable-input-v2.md).

```text
shared/clinical-profile ──┐
                          ├──> shared/profile-unavailability ──> pantalla del perfil (Android)
shared/bolus-engine ──────┘
     ^ contrato v1 y v2, sin dependencia del perfil
```

## Conectividad

Sin Internet deben seguir disponibles las funciones que solo requieren datos locales válidos.

MyFitnessPal, Nightscout, backup, panel web, Telegram u otras integraciones se consideran servicios externos. Si alguno falla, la aplicación debe degradarse de forma explícita y segura, nunca sustituir datos faltantes por datos antiguos sin indicarlo.

## Límite Android de glucosa local

La recepción local de glucosa entra por un puerto Android separado de la UI. El
caso de uso traduce causas ya determinadas al contrato compartido de entradas no
disponibles; no interpreta payloads ni decide vigencia. La aplicación Dexcom G7
modificada y controlada por el propietario es el productor local primario; la
Web API es solo contingencia online. Mientras el contrato versionado del
productor, la autenticidad del emisor, las unidades, timestamps, identidad y
políticas no estén aprobados, el puerto no tiene una variante de lectura válida
y devuelve `policy_not_approved`. Véanse el [ADR 0003](adr/0003-android-local-glucose-boundary.md)
y el [contrato v1](contracts/android-local-glucose-boundary-v1.md).

El módulo KMP `shared/dexcom-g7-payload` contiene el parser estructural y puro
del [transporte observado](contracts/modified-dexcom-g7-broadcast-observed-v1.md):
recibe una copia tipada de acción y extras (nunca un `Intent` o `Bundle`) y el
paquete ya autenticado, y devuelve un mensaje observado o un rechazo con código
estable. Sus lecturas solo pueden estar `NOT_APPROVED_FOR_USE`: no hay rango,
vigencia, conversión, tendencia ni identidad aprobados. No depende del motor, el perfil
ni Android. Véase el [ADR 0018](adr/0018-dexcom-g7-payload-parser.md).
Su único usuario es `DexcomG7Reception` en Android: autentica al emisor, solo
entonces copia el `Bundle` a esa forma tipada sin convertir tipos, llama al
parser con el paquete autenticado y traduce el resultado a
`input.glucose.authentication_failed`, `parse_failed` o
`policy_not_approved`. Ningún receiver ni pantalla la usa todavía. Véase el
[ADR 0019](adr/0019-dexcom-g7-reception-composition.md).
`DexcomG7Recorder` guarda lo que llega tras autenticar en una base propia
`dexcom-observations.db`, append-only: mensajes, rechazos sin contenido y
lecturas con la huella SHA-256 del transmisor. Los duplicados se cuentan y los
conflictos se enlazan a la primera observación sin sobrescribir. Un fallo de
escritura bloquea como `persistence_failed`. La política es común en
`ObservationLog.kt`. Véase el [ADR 0020](adr/0020-dexcom-g7-observation-log.md).
Diagnóstico es la única pantalla que lee ese registro: muestra en un bloque
plegado solo recuentos, rechazos por código, última recepción y emisor, nunca
valores de glucosa. Leer no crea el fichero. Véase el
[ADR 0021](adr/0021-dexcom-log-diagnostics-view.md).
`DexcomG7Receiver` es el punto de entrada del broadcast, declarado con
`android:enabled="false"` y activable solo por `adb`. Comprueba la acción,
autentica y solo después lee extras, parsea y, en otro hilo, guarda con
`DexcomG7Recorder`. La política de producción es `Pending`: todo emisor se
rechaza sin leer ni abrir el registro. La lógica vive en `DexcomG7Intake`, sin
Android. Las excepciones del almacén (R10) y de la fase síncrona (R11) se
convierten en recibos con código estable, sin cerrar el proceso. Véase el [ADR 0022](adr/0022-dexcom-g7-receiver-disabled.md).

## Presentación Android local

La estructura de UI usa Views/XML y AndroidX Activity para el ciclo de vida y
Atrás. `AppNavigation` mantiene destinos/pila sin Android ni lógica clínica;
`ScreenRenderer` presenta estados y enlaces internos. `MainActivity` compone
`ReadOverview`, que consume el caso de uso de glucosa y los contratos compartidos
de entradas no disponibles, `MealDraftModel`, que llama al módulo compartido y
al adaptador SQLite, y `ClinicalProfileModel`, que hace lo mismo para el perfil. No hay WebView ni acceso remoto. La pila, el scroll, el editor
de borrador y la sección de Ajustes se restauran; las revisiones confirmadas viven
en SQLite.
La implementación y los límites están en el [ADR 0007](adr/0007-legacy-android-navigation.md).

## Convivencia con Legacy

`bolus_ai` seguirá siendo producción mientras Bolus AI Next se valida.

Fases previstas:

1. desarrollo aislado;
2. modo sombra/comparación sin registrar tratamiento real desde Next;
3. beta controlada;
4. migración gradual;
5. congelación posterior de NAS/Render cuando Next haya demostrado estabilidad.

Durante la convivencia solo un sistema tendrá autoridad para registrar un tratamiento real en cada fase para evitar duplicados. Desde el 2026-12-06 la escritura externa en Dexcom y Nightscout pasa a Next por interruptor ([ADR 0092](adr/0092-external-writes-nightscout-and-dexcom.md)); la autoridad de tratamiento no cambia.

## Registro local de dosis (ADR 0028)

`shared/insulin-history` es un módulo común sin dependencias: eventos
append-only (inicio del registro, dosis, anulación) con clave de idempotencia y
reglas de alta compartidas por todos los almacenes. El adaptador Android
(`doses/SqliteDoseLedger`, `insulin-doses.db` v1) los guarda con triggers que
impiden modificar o borrar. El motor no conoce el registro: `TestCalculation`
lo traduce a un `DoseHistory` explícito con su cobertura y `CandidateIob`
decide si basta. Las entradas son anotaciones locales sin autoridad de
tratamiento; nada se sincroniza. Véase el
[ADR 0028](adr/0028-local-dose-ledger-and-calculated-iob.md).

Inicio e Historial leen ese registro en solo lectura
([ADR 0036](adr/0036-home-summary-and-dose-history.md)). `HomeSummaryText`
compone IOB (el del motor único, por `TestCalculation.iob`), último bolo y
actividad reciente; `HistoryText` lo lista por días con totales exactos. Los
dos son texto puro en `ui/ActivityBlock.kt`: un registro desconocido nunca se
muestra como `0` ni como «sin dosis».

## Registro local de comidas y COB (ADR 0037)

`shared/meal-log` es el gemelo del registro de dosis para lo que se come:
eventos append-only (inicio, comida, anulación), sin dependencias. El adaptador
Android (`meallog/SqliteMealLog`, `meal-log.db` v1) los guarda con triggers que
impiden modificar o borrar. `MealActivity` lo traduce a un `CarbHistory`
explícito y el motor único calcula el COB candidato (`engine.cob.CandidateCob`,
modelo lineal de 4 h observado en Legacy). El motor no conoce el registro y el
COB no entra en ninguna dosis. Detalle en el
[ADR 0037](adr/0037-meal-log-and-candidate-cob.md).

## Registro local de basal (ADR 0046)

`shared/basal-log` es el registro de la insulina lenta: eventos append-only
(dosis con día e instante, anulación y corrección enlazada), sin dependencias.
El adaptador Android (`basal/SqliteBasalLog`, `basal-doses.db` v1) los guarda
con triggers que impiden modificar o borrar. Solo la pantalla Basal lo lee y lo
escribe; ningún módulo común ni caso de uso de cálculo lo conoce, así que la
basal no entra en el IOB, la predicción ni el bolo. La misma pantalla dibuja
las lecturas Dexcom de las últimas 24 h con la composición de la gráfica de
Inicio (ventana como parámetro), sin líneas de rango. Detalle en el
[ADR 0046](adr/0046-basal-log-and-24h-chart.md).

Desde el [ADR 0049](adr/0049-basal-wake-check-in-and-change-impact.md) el
registro guarda también la glucosa al levantarse (`basal-doses.db` v2, tabla
`basal_check_ins`), y el módulo contiene `EvaluateBasalChange`, la regla
candidata de «Impacto cambios» de Legacy con sus vectores. La pantalla Basal
calcula las noches de 00:00 a 06:00 con las lecturas Dexcom locales que muestra
la gráfica y no compara si no puede leerlas. Desde el
[ADR 0104](adr/0104-basal-dose-and-wake-glucose-one-save.md) el «Guardar» de
la dosis puede anotar también esa glucosa (casilla sin marcar por defecto), y
la tarjeta trae la lectura Dexcom local de la hora que se indique. Sustituir
la de un día que ya tiene una pide confirmación
([ADR 0109](adr/0109-ask-before-replacing-wake-glucose.md)). Lo guardado
ocupa el sitio de su formulario, leído del registro
([ADR 0110](adr/0110-saved-basal-replaces-its-form.md)).

Desde el [ADR 0108](adr/0108-waiting-meals-in-bolo-and-result-in-view.md) Bolo
ofrece las comidas importadas hoy que aún tienen algo que dosificar
(`PendingImportedMeals`), derivadas de los borradores y del registro de dosis;
no guarda estado ni elige nada por sí solo. El resultado se
muestra en la misma ruta, con el formulario oculto detrás; volver lo descarta y
conserva lo escrito.

Desde el [ADR 0107](adr/0107-meal-addition-without-correction.md) la petición
del motor lleva `mealAddition`: declarado en Bolo como «Añadido a una comida»,
la corrección positiva no se suma y el redondeo es al paso más cercano; sin
declarar, nada cambia.

Desde el [ADR 0054](adr/0054-basal-status-timeline-and-late-dose.md) el módulo
contiene también `BasalStatus.kt`: el historial de 14 días, «Estado basal», el
aviso de glucosa matinal elevada y la dosis con retraso del bot de Legacy, como
reglas candidatas con sus vectores. La pantalla (`ui/BasalStatusBlock.kt`) los
calcula al dibujar con los check-ins y las noches del registro Dexcom local; no
guarda nada y, si no puede leer las noches, muestra la causa en vez de un
estado.

## Bolo dual (ADR 0038)

El motor devuelve cómo se entrega el total (`CandidateResult.delivery`) y
`DualSplit` el reparto por porcentaje del plan; `DualDelivery` elige entre
ambos como la web de Legacy. El plan de la segunda dosis vive en
`shared/insulin-history` (`DualPlan.kt`) y en `doses/SqliteDualPlans`
(`dual-plans.db` v1, append-only). `DualReminder` avisa a su hora con una
alarma del sistema y una notificación local, una sola vez por plan; también
comprueba con cada lectura de Dexcom y al abrir Next (ADR 0091). La dosis prevista no es insulina
puesta: no entra en el IOB hasta que se anota en el registro de dosis.

## Importación de MyFitnessPal (ADR 0032)

`shared/mfp-import` es un módulo común sin dependencias que interpreta el texto
de la página del diario de MyFitnessPal: comidas con totales exactos o valores
desconocidos, fallos con código estable, identidad, revisión y lectura estable.
No abre conexiones ni guarda sesión; la carga de la página, la pausa y el
SHA-256 son puertos que pone la plataforma.

En Android el enlace es la única parte de la app que usa la red. Nace apagado.
`MfpWebSession` es la única clase que abre conexiones: un `WebView` con la
sesión del usuario, limitado por `MfpHosts` a los hosts de MyFitnessPal por
HTTPS. `MfpExtraction` saca el texto de la página y el módulo común lo
interpreta. `ImportMfpMeal` convierte una comida leída en un borrador revisable
de `shared/meal-drafts`, con la identidad de MyFitnessPal y sin tocar el
esquema; el motor, el perfil, el registro de dosis y Dexcom no ven datos de
MyFitnessPal. El camino local de cálculo no depende de este enlace. Detalle y
pendientes de dispositivo en el
[ADR 0032](adr/0032-myfitnesspal-session-on-device.md).

Con un segundo interruptor, también apagado por defecto, la lectura puede
empezar sola al salir de la app de MyFitnessPal
([ADR 0035](adr/0035-mfp-read-on-exit-and-review-notice.md)).
`MfpExitWatchService` es un servicio de accesibilidad que solo recibe cambios
de ventana, sin acceso al contenido; `MfpExitTracker` (puro) decide cuándo hay
salida; `ReadMfpOnExit` reutiliza la sesión, la lectura estable y
`ImportMfpMeal`, y `MfpReviewNotifier` lanza una notificación local que abre el
borrador en Comidas. Solo escribe borradores: nada se calcula ni se selecciona.

## Escritura externa en Dexcom y Nightscout (ADR 0092)

Relevo autorizado por el propietario el 2026-12-06. `shared/external-sync` (KMP,
puro) deriva de los registros de dosis, comidas, planes duales y basal una cola
de envíos con clave estable por anotación y destino, decide qué está listo
(glucosa a 15 min o menos y 48 h para Dexcom) y construye los cuerpos de
Nightscout y las anotaciones de Dexcom. En Android, `externalsync/` guarda la
cola en `external-sync.db`, lee los registros y las lecturas en solo lectura,
envía con un emisor de broadcast explícito a la app de Dexcom y con un
transporte HTTPS que confía solo en las autoridades del sistema, y sube la
glucosa a `/api/v1/entries`. Todo corre en un hilo propio tras cada anotación,
cada lectura y la apertura; nada bloquea el registro local ni el cálculo. Los
interruptores nacen apagados y envían solo desde su instante de encendido; lo
anterior se envía a mano desde Historial o Basal.

```text
registros locales ──(solo lectura)──> shared/external-sync ──> cola (external-sync.db)
                                                                 ├──> broadcast explícito ──> app Dexcom
                                                                 └──> HTTPS ──> Nightscout
```
