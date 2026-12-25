# Bolus AI Next

Bolus AI Next es la nueva generación local-first de Bolus AI y está destinada a
sustituirlo con paridad funcional aprobada, no a depender de él como servicio.

## Objetivo

La aplicación móvil debe poder ejecutar localmente todas las funciones clínicas críticas, sin depender de NAS, Render, Telegram ni de una conexión a Internet para calcular un bolo.

La sustitución debe conservar todas las funcionalidades actuales de `bolus_ai`,
incluido el enlace con MyFitnessPal. Telegram puede reemplazarse por otra vía,
siempre que cubra sus casos de uso. Las integraciones online son opcionales para
ejecutar el flujo local, pero sus capacidades forman parte del alcance final;
no se eliminan por trasladar el cálculo al móvil (AGENTS.md §1).

El objetivo es dejar de ejecutar `bolus_ai` en NAS y Render, conservando todas
sus funciones en Next. Ninguna capacidad migrada puede exigir que ese backend
siga encendido. Las conexiones online con proveedores externos se mantienen
cuando correspondan; Legacy sigue intacto durante la transición.

Principios del proyecto:

- **Seguridad > consistencia > disponibilidad > comodidad.**
- **Local-first:** el móvil es la fuente principal de verdad durante el uso diario.
- **Offline-capable:** perder Internet no debe impedir recibir glucosa local, revisar datos disponibles ni utilizar el motor de cálculo local cuando existan entradas válidas.
- **Fail closed:** si falta un dato clínico necesario o no puede validarse, no se genera una recomendación aparentemente válida.
- **Un único motor clínico:** evitar divergencias entre Android, una futura app iOS y cualquier servicio auxiliar.
- **Cloud optional:** NAS/Render pueden permanecer como respaldo, histórico, sincronización o panel, pero no como dependencia clínica.

## Convivencia con Bolus AI actual

El proyecto `bolus_ai` actual continúa funcionando como producción durante el desarrollo y validación de Bolus AI Next.

Bolus AI Next se desarrollará inicialmente en paralelo y en modo sombra. No sustituirá ni registrará tratamientos reales automáticamente hasta que su comportamiento haya sido validado frente al sistema actual.

Cuando Bolus AI Next esté suficientemente depurado:

1. se migrará gradualmente el flujo principal al móvil;
2. se mantendrá temporalmente el sistema actual como respaldo;
3. NAS/Render podrán congelarse posteriormente, sin eliminar su código ni su histórico.

## Arquitectura objetivo

```text
Dexcom G7 local        MyFitnessPal online        Entrada manual
      |                       |                         |
      +-----------------------+-------------------------+
                              |
                        Bolus AI Next
                              |
                +-------------+-------------+
                |                           |
          Base de datos local          Motor clínico
                |                           |
                +-------------+-------------+
                              |
                    Revisión del usuario
                              |
                         Confirmación
                              |
                       Registro local
                              |
                 Sincronización opcional
                              |
             NAS / Render / Nightscout / etc.
```

## Primer hito

El primer hito técnico será deliberadamente pequeño:

> Abrir Bolus AI Next en Android, recibir una lectura local de Dexcom G7 y mostrarla correctamente aunque el dispositivo no tenga conexión a Internet.

El propietario ha autorizado el 2026-10-12 desarrollar y ejecutar cálculos de
prueba, también con lecturas reales, antes de terminar la app. Se documentan
las reglas y sus validaciones pendientes, sin inventar datos y con resultados
no utilizables para tratamiento (AGENTS.md §3). La validación clínica final y
el cambio de autoridad siguen siendo necesarios para usar Next en tratamiento.
Desde el 2026-11-28, por decisión del propietario, las pantallas no repiten esos
avisos de política: quedan en los datos, los códigos y la documentación.

## Estado

Android ya tiene una primera [estructura de interfaz basada en Legacy](docs/audit/legacy-ui-2026-09-12.md):
Inicio, Compañero, Escanear, Bolo y Más, con 25 destinos locales, accesos a comidas,
perfil, historial y herramientas Android. Conserva nombres y recorridos y mejora
la presentación móvil. La navegación no requiere cuenta ni red; las funciones
pendientes muestran su estado y las operaciones están deshabilitadas. No implica
que exista todavía cálculo, persistencia clínica ni recepción de glucosa real.
Véanse el [ADR 0007](docs/adr/0007-legacy-android-navigation.md) y la
[verificación en teléfono](docs/validation/android-navigation-2026-09-12.md).

Mis platos y Comidas ya permiten crear, editar, guardar y recuperar borradores
locales versionados. Vacío y cero explícito se conservan como estados distintos;
un plato puede copiarse a un borrador independiente. El flujo usa el modelo KMP
de `shared/meal-drafts` y SQLite Android, sin red. Guardar no registra una ingesta
ni un tratamiento, y el uso para cálculo permanece bloqueado. Véanse el
[ADR 0008](docs/adr/0008-local-meal-drafts.md), la
[auditoría Legacy](docs/audit/legacy-meal-entry-2026-09-13.md) y la
[validación](docs/validation/local-meal-drafts-2026-09-13.md).

Desde Mis platos y Comidas se puede seleccionar una revisión guardada para
revisarla en Bolo. La selección local conserva campos exactos, ausencias,
identidad y origen tras reiniciar. Si el registro cambia, muestra la selección
obsoleta y exige una nueva selección explícita. Cálculo y confirmación permanecen
bloqueados. Véanse el [ADR 0009](docs/adr/0009-local-meal-selection.md) y la
[validación](docs/validation/local-meal-selection-2026-09-26.md).
También se puede retirar explícitamente la selección desde Bolo, conservando
platos, borradores y revisiones. El estado sin selección persiste al relanzar;
un fallo de escritura se muestra sin afirmar que se haya retirado. Véase la
[validación de retirada](docs/validation/local-meal-selection-removal-2026-09-26.md).
Cada plato o borrador permite consultar sus revisiones guardadas en modo de solo
lectura, de la más reciente a la más antigua, con textos exactos, ausencias,
identidad y origen. La consulta no edita ni cambia la selección de Bolo, y
vuelve al editor abierto sin perder cambios. Véanse el
[ADR 0010](docs/adr/0010-local-meal-revision-history.md) y la
[validación](docs/validation/local-meal-revision-history-2026-09-27.md).
Desde esa consulta se puede restaurar una revisión anterior tras una confirmación
explícita: se carga en el editor como contenido de partida y, al guardar, se crea
la revisión siguiente registrando de qué revisión procede. No se reescribe
ninguna revisión ni cambia la selección de Bolo, y el guardado conserva el
control de conflicto. SQLite pasa a v3 con migración probada desde v1 y v2.
Véanse el [ADR 0011](docs/adr/0011-restore-meal-revision.md) y la
[validación](docs/validation/local-meal-revision-restore-2026-09-27.md).
Ajustes → Cálculo permite capturar el perfil clínico local como versiones
inmutables: unidad de glucosa, zona horaria y un valor de día completo para ratio,
sensibilidad y objetivo, sin valores por defecto y con «sin configurar» distinto
de `0`. Cada versión guarda fecha, origen, escritor y huella. Se pueden consultar
y restaurar versiones anteriores como versión nueva. Cambiar de unidad nunca
reinterpreta valores: la versión que cambia la unidad se guarda sin sensibilidad
ni objetivo. El perfil no se usa para recomendar ni tratar; solo el cálculo de
prueba de Bolo lo lee (ADR 0024). Véanse el
[ADR 0012](docs/adr/0012-local-clinical-profile.md) y la
[validación](docs/validation/local-clinical-profile-2026-09-27.md).
El dominio común y la base local ya registran la confirmación de datos de una
versión guardada como hechos separados del contenido (confirmar, retirar y
volver a confirmar, sin herencia entre versiones) y `clinical-profile.db` pasa a
v2 con migración verificada. Ajustes → Cálculo permite revisar en solo lectura la
última versión guardada, confirmar sus datos y retirar esa confirmación como
acciones separadas, con el historial de confirmaciones. Confirmar datos no
aprueba su uso clínico. Hasta el 2026-11-28 «Datos confirmados» aparecía con
«Cálculo todavía bloqueado» y Bolo mostraba «Perfil · no se usa para calcular»;
el propietario retiró esos avisos de las pantallas ese día. Véanse el
[ADR 0014](docs/adr/0014-clinical-profile-confirmation-eligibility.md) y las
validaciones del [dominio](docs/validation/profile-confirmation-domain-2026-10-03.md)
y de la [pantalla](docs/validation/profile-confirmation-ui-2026-10-03.md).
El núcleo compartido incluye un parser puro del broadcast observado de la app
Dexcom G7 modificada. Comprueba la forma del mensaje y lo rechaza entero ante
cualquier lectura mal formada, sin rango, vigencia ni conversión. Sus lecturas
quedan siempre como no aprobadas para uso y todavía no lo usa la app: no hay
receiver ni recepción de glucosa real. Véanse el
[ADR 0018](docs/adr/0018-dexcom-g7-payload-parser.md) y la
[validación](docs/validation/dexcom-g7-payload-parser-2026-10-11.md).
Android ya compone autenticación del emisor, lectura de extras y parser, y
traduce cada resultado a un bloqueo de glucosa explícito. Sigue sin receiver
registrado ni lectura disponible. Véanse el
[ADR 0019](docs/adr/0019-dexcom-g7-reception-composition.md) y la
[validación](docs/validation/dexcom-g7-reception-composition-2026-10-11.md).
Lo recibido tras autenticar ya puede guardarse en una base local append-only
con duplicados y conflictos explícitos, sin el identificador del transmisor en
claro. Nada lo usa todavía. Véanse el
[ADR 0020](docs/adr/0020-dexcom-g7-observation-log.md) y la
[validación](docs/validation/dexcom-g7-observation-log-2026-10-11.md).
Diagnóstico muestra ese registro como recuentos y estado, sin valores de
glucosa. Véanse el [ADR 0021](docs/adr/0021-dexcom-log-diagnostics-view.md) y
la [validación](docs/validation/dexcom-log-diagnostics-2026-10-11.md).
El receiver del broadcast Dexcom está declarado pero desactivado por defecto:
solo se activa por `adb` y, con la política de confianza pendiente, rechaza todo
emisor sin leer ni guardar su contenido. No declara el permiso del productor,
así que la app Dexcom real todavía no le envía nada. Diagnóstico muestra su
estado. Es un paso preparatorio, no la validación con Dexcom real. Véanse el
[ADR 0022](docs/adr/0022-dexcom-g7-receiver-disabled.md) y la
[validación](docs/validation/dexcom-g7-receiver-disabled-2026-10-11.md).
Se ha verificado el flujo en la pantalla interior del Pixel 10 Pro Fold, además
de layouts anchos vertical/horizontal con texto ampliado. Pausar y reanudar los
editores conserva sus campos, foco y posición de desplazamiento.
La interfaz sigue además el modo claro u oscuro del sistema, con paletas
explícitas para textos, controles y avisos. Véase la
[validación del tema oscuro](docs/validation/android-dark-theme-2026-09-26.md).

Fase 1 en curso: auditoría clínica y técnica de Legacy en modo de solo lectura.
El inventario funcional y el primer trazado de cálculo, perfil, IOB y glucosa
están documentados, pero ninguna regla clínica está aprobada todavía. El sistema
Bolus AI actual permanece sin cambios y sigue siendo la referencia de producción.
Bolus AI Next no tiene reglas clínicas aprobadas ni autoridad de tratamiento.
Sus reglas candidatas solo se usan en cálculos de prueba (ADR 0024).

La fase 2 cuenta con un primer [contrato de entradas no disponibles](docs/contracts/unavailable-input-v1.md)
en el núcleo compartido y pruebas comunes de sus códigos estables. Es un contrato
en memoria sin valores clínicos; aún no implementa validación ni cálculo.
El [informe de entradas no disponibles](docs/contracts/unavailable-input-report-v1.md)
reúne causas sin perder motivos distintos, con orden determinista y copia
independiente de las listas del consumidor.
El [contrato v2](docs/contracts/unavailable-input-v2.md) (ADR 0015) añade, sin
tocar v1, el motivo `unconfirmed` solo para el perfil y un detalle de dominio
validado. Un módulo común traduce el estado del perfil a ese contrato, pero
ningún consumidor lo usa todavía. CI prueba los contratos en JVM. La
ruta iOS KMP se conserva para el futuro, pero iOS no es actualmente una
plataforma soportada y su ejecución automática en runners macOS quedó
desactivada por coste según el
[ADR 0004](docs/adr/0004-disable-automatic-ios-ci.md). Una prueba JVM no sustituye
la verificación iOS necesaria antes de promover ese binding a soportado.

Android dispone ya de un [esqueleto instalable](docs/adr/0002-android-app-foundation.md)
y de un [límite local fail-closed](docs/adr/0003-android-local-glucose-boundary.md)
que solo admite causas no disponibles y marca la compilación como no autoritaria.
Un [verificador preparatorio del emisor](docs/contracts/android-dexcom-sender-authentication-v1.md)
exige identidad atribuida por Android y anclas exactas de release, pero no está
conectado a un receiver productivo ni contiene package, versión o certificado real.
El [adaptador de evidencia Android](docs/adr/0005-android-sender-evidence-adapter.md)
extrae identidad y firmantes del sistema y dispone de un arnés instrumentado con
emisor sintético de distinto UID. La composición productiva sigue bloqueada.
Una [frontera de acceso diferido](docs/adr/0006-authenticate-before-payload.md)
verifica cada mensaje antes de ejecutar el acceso al contenido; las pruebas USB
comprueban que los rechazos no ejecutan ese acceso usando un marcador sintético.
No se conecta todavía a Dexcom, no solicita permisos Dexcom, no calcula bolos ni
registra tratamientos. Las versiones mínimas y el contrato Dexcom definitivos
continúan pendientes. La [investigación de recepción local G7 en Android](docs/validation/dexcom-g7-android-local-reception-2026-09-06.md)
identifica la aplicación Dexcom modificada por el propietario como fuente local
primaria y la Web API como contingencia de emergencia con retraso. El puerto
devuelve `policy_not_approved` hasta aprobar una política de recepción y las
políticas clínicas restantes. Dexcom instalada no se modifica: la política
compatible con su envío actual está aceptada para recepción y presentación
técnica en el [ADR 0023](docs/adr/0023-dexcom-existing-transport-trust.md)
desde el 2026-10-12. La entrega del 2026-10-12 implementa esa política: receiver protegido por el
permiso, conjunto exacto con anclas I-2b, bloqueo durable, registro v2 con
procedencia y última lectura en Inicio y Bolo, con antigüedad desde la recepción,
hora de medida no verificada y vigencia sin política. I-3 demostró en el Pixel
que hace falta `QUERY_ALL_PACKAGES`, ya declarado. La recepción real se probó
sin Internet antes y después de reiniciar. Véase la
[validación](docs/validation/pixel-dexcom-and-calculation-2026-10-12.md).
Desde el 2026-11-28, por decisión del propietario, la hora de Dexcom es la hora
de medida (B1) y una lectura es «Glucosa actual» hasta 10 minutos después de
ella; Inicio y Bolo la muestran así y el cálculo de prueba no usa una caducada.

El motor único `shared/bolus-engine` incluye un conjunto candidato trazado al
núcleo backend de Legacy (`bcac891`), con paridad exacta en 12 vectores
capturados. Bolo ofrece un **cálculo de prueba** con desglose, bloqueos por dato
ausente, huella y el aviso «no utilizar para tratamiento». No registra ni
sincroniza nada y no tiene autoridad clínica
([ADR 0024](docs/adr/0024-candidate-engine-test-calculation.md)). Paso de
redondeo, bolo máximo y corrección máxima se guardan como límites de la versión
del perfil, se confirman con ella y el cálculo los toma sin volver a teclearlos.
Las versiones anteriores los dejan desconocidos y bloquean solo los pasos que los
necesitan ([ADR 0025](docs/adr/0025-profile-calculation-limits.md),
[validación](docs/validation/profile-limits-2026-10-12.md)).
El motor también calcula un **IOB candidato** desde un historial de dosis
explícito, con las curvas de Legacy y paridad exacta en 19 vectores. Un historial
ausente, insuficiente o incoherente bloquea; solo una lista vacía con cobertura
suficiente da `0 U`
([ADR 0026](docs/adr/0026-candidate-iob-from-dose-history.md)). DIA, curva y
pico se declaran en el perfil versionado, sin defaults y con validación
pendiente ([ADR 0027](docs/adr/0027-profile-insulin-action.md)). El productor es
el registro local de dosis de Bolo (`shared/insulin-history`, `insulin-doses.db`):
anotaciones locales append-only, sin sincronización ni autoridad de tratamiento.
Bolo permite elegir entre IOB a mano e IOB calculado de ese registro
([ADR 0028](docs/adr/0028-local-dose-ledger-and-calculated-iob.md)). El cálculo
de prueba aplica además Warsaw (grasa y proteína) de Legacy, con reglas
declaradas en el perfil sin valores por defecto
([ADR 0029](docs/adr/0029-fiber-and-warsaw-candidate-rules.md)). La fibra no se
resta, porque los hidratos ya vienen sin ella: divergencia declarada de Legacy
([ADR 0127](docs/adr/0127-fibre-is-not-deducted-twice.md)).
También aplica el techo de IOB y el aviso de apilamiento de Legacy, con paridad
exacta en 28 vectores: el techo recorta el bolo y el aviso no cambia la dosis.
Los dos se declaran en el perfil; `0` desactiva la regla y un techo sin declarar
bloquea el cálculo en lugar de significar «sin límite»
([ADR 0033](docs/adr/0033-iob-ceiling-and-stacking-warning.md)).

El modo sombra repite fuera de línea los cálculos que Legacy guardó y los
compara por componente con el motor de Next, sin red ni escritura
([ADR 0030](docs/adr/0030-shadow-replay-of-legacy-calculations.md)).

## Documentación para ejecutar el proyecto

- [`docs/NEXT_SESSION_PROMPT.md`](docs/NEXT_SESSION_PROMPT.md): estado real y siguiente incremento propuesto.
- [`AGENTS.md`](AGENTS.md): contrato de trabajo, seguridad, arquitectura, pruebas y Git para Codex y otros agentes.
- [`docs/EXECUTION_PLAN.md`](docs/EXECUTION_PLAN.md): plan completo por fases, puertas de seguridad, criterios de aceptación y comandos de entrega.
- [`docs/LEGACY_SOURCE_MAP.md`](docs/LEGACY_SOURCE_MAP.md): mapa reproducible del GitHub de Bolus AI Legacy y fuentes concretas para la auditoría de solo lectura.
- [`docs/audit/legacy-clinical.md`](docs/audit/legacy-clinical.md): trazabilidad clínica por SHA, divergencias y decisiones pendientes.
- [`docs/audit/legacy-forecast-2026-11-28-e48c4ab8.md`](docs/audit/legacy-forecast-2026-11-28-e48c4ab8.md): auditoría del pronóstico de glucosa de Legacy (LF-015), vectores observados y decisiones pendientes; Next no implementa predicción.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): arquitectura objetivo.
- [`docs/ROADMAP.md`](docs/ROADMAP.md): resumen de hitos.
