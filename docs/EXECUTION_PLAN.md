# Plan ejecutable de Bolus AI Next

## 1. Propósito

Este plan convierte la arquitectura y el roadmap en una secuencia de entregas
verificables para Codex. Su objetivo es construir Bolus AI Next sin interrumpir ni
modificar Bolus AI Legacy y sin convertir incertidumbres clínicas en valores por
defecto.

Orden de decisión obligatorio:

> **SEGURIDAD > CONSISTENCIA > DISPONIBILIDAD > COMODIDAD**

El plan no autoriza tratamientos ni sustituye validación clínica. Cualquier
parámetro, límite, fórmula o umbral no demostrado queda marcado como decisión
pendiente y bloquea la recomendación que lo necesite.

**Alcance Dexcom confirmado por el propietario — 2026-10-11:** partir de la
app Dexcom ya modificada, instalada y utilizada por `bolus_ai`. Next es su
sustituto y debe aprovechar el transporte existente. Adaptar Next; no modificar,
recompilar, reinstalar ni sustituir Dexcom para satisfacer un requisito nuevo
del consumidor. Archivar e identificar la APK instalada mediante solo lectura
no exige reconstruirla. La política estricta de identidad implementada en Next
requiere revisión para ser compatible con ese transporte, sin presentar como
autenticación por mensaje una comprobación de la APK instalada.

## 2. Resultado objetivo

Al final de la migración:

- Android puede recibir y persistir glucosa local de Dexcom G7, presentar su
  procedencia/antigüedad y realizar el flujo clínico aprobado sin Internet;
- existe un solo motor clínico determinista y reutilizable por Android e iOS;
- IOB, glucosa y perfil se validan estrictamente y los estados desconocidos
  bloquean de forma explícita;
- recomendaciones y confirmaciones se guardan localmente antes de sincronizar;
- la sincronización es opcional, durable e idempotente;
- Legacy y Next conviven primero en modo sombra con una sola autoridad de
  escritura;
- la promoción de Next y el retiro gradual de servicios auxiliares se basan en
  evidencia y tienen rollback;
- cada entrega está probada y solo se considera terminada al estar integrada en
  `origin/main`.

**Cobertura confirmada por el propietario — 2026-10-12:** conservar todas las
capacidades actuales de `bolus_ai`, mediante paridad o una alternativa funcional
equivalente y probada. Telegram puede sustituirse, pero no perder sus funciones;
el enlace con MyFitnessPal debe estar cubierto. «Opcional» describe la dependencia
en ejecución del camino local, no una exclusión del alcance final.

La finalidad confirmada es dejar de ejecutar `bolus_ai` en NAS y Render.
Next debe asumir la lógica y el estado operativo de la app; no basta una interfaz
móvil que siga llamando al backend Legacy para completar sus funciones. La
matriz debe identificar esas dependencias y su sustitución, distinguiéndolas de
las conexiones online con proveedores externos que sí siguen siendo necesarias.
La retirada de producción solo se realiza cuando corresponda a la transición
aprobada; este requisito no autoriza apagar NAS/Render ahora.

Usar `docs/audit/legacy-functional-inventory.md` como matriz de partida y
revalidar las capacidades contra el SHA remoto de Legacy fijado para cada lote.
Los snapshots históricos no demuestran por sí solos la cobertura actual.
Registrar por capacidad caso de uso, fuente/SHA, alternativa Next, estado y prueba;
incluir los flujos del bot y sus conexiones con otras integraciones que se
observen, sin suponer que MyFitnessPal depende de Telegram. La equivalencia
debe cubrir el recorrido completo, incluidos usos remotos y errores pertinentes.
Ampliar la matriz al implementar cada capacidad; no convertirla en otro bloqueo
para desarrollar recepción o cálculo de prueba. La sustitución final requiere
cobertura de todas las capacidades; cualquier pérdida necesita decisión expresa.

## 3. Reglas de ejecución transversales

### 3.1 Estados explícitos

Modelar las entradas clínicas con estados distinguibles, por ejemplo:

```text
No disponible | Inválida | Caducada | Válida(procedencia, instante, versión)
```

El nombre exacto se decidirá al diseñar el dominio. No usar `0`, `null`, valor
vacío o el último dato conocido como sustitución silenciosa. La UI debe explicar
qué falta y el motor debe devolver un bloqueo estable y comprobable.

### 3.2 Evidencia antes que paridad aparente

- La auditoría de Legacy es de solo lectura.
- Toda regla migrada enlaza a evidencia: ubicación/versión de Legacy, vector
  aprobado, decisión del propietario o ADR.
- Una diferencia no se oculta ajustando un esperado; se clasifica y resuelve.
- Los datos reales se minimizan/anonimizan antes de crear fixtures.

### 3.3 Entregas funcionales y ejecución proporcionada — 2026-10-11

Por petición del propietario, avanzar por capacidades completas y revisables.
Una entrega puede reunir dominio, persistencia, adaptador, UI y pruebas de un
mismo objetivo. Las fases organizan requisitos; no obligan a una PR por capa,
estado, método o decisión técnica. Separar trabajo sin relación y cambios
clínicos de refactors, dependencias o formato.

- Elegir un resultado observable y criterios de aceptación antes de programar.
  Resolver autónomamente decisiones técnicas reversibles dentro del alcance
  autorizado y de los contratos vigentes.
- Crear un ADR breve cuando cambie la arquitectura, un contrato relevante o una
  decisión de seguridad. Ampliar el ADR existente cuando corresponda; no exigir
  otro ADR ni una ronda de aprobación por cada paso técnico rutinario.
- Agrupar las preguntas clínicas o de alcance que sí necesiten al propietario,
  con opciones concretas. Reutilizar aprobaciones registradas; una petición de
  simplificar el proceso no aprueba reglas clínicas ni amplía autoridad.
- Mientras falte una decisión, bloquear solo la capacidad que dependa de ella y
  seguir con trabajo seguro del objetivo. No sustituir el objetivo por nuevas
  mejoras de diagnóstico o endurecimiento sin un defecto concreto, un riesgo
  identificado o un criterio de aceptación que las justifique.
- Ejecutar pruebas específicas durante el desarrollo y `scripts/verify.ps1`
  sobre la versión final antes de publicar. Repetir lo afectado si hay cambios,
  fallos o nueva evidencia; no repetir auditorías o suites sobre el mismo estado
  sin motivo. Las pruebas de dispositivo se aplican a cambios de Android que
  las requieran, no automáticamente a documentación.
- Mantener una sola evidencia por entrega: alcance, decisiones, comandos y
  resultados, riesgos y pendientes en el informe o PR correspondiente. El
  archivo de continuación enlaza esa evidencia y resume el siguiente objetivo;
  no necesita duplicar el informe en cada documento.
- Conservar revisión de PR, corrección de hallazgos válidos y CI aplicable antes
  de integrar. Una revisión adicional debe responder a un cambio, hallazgo o
  riesgo pendiente, sin abrir ciclos indefinidos por preferencias de estilo.

Siguen siendo obligatorios procedencia y aprobación de reglas clínicas,
fail-closed, pruebas de cálculo/persistencia/sincronización, aislamiento de
Legacy y autoridad única de tratamiento. No se empieza lógica clínica si su
puerta de entrada no está cumplida.

**Ampliación expresa del propietario — 2026-10-12:** desarrollar y ejecutar
lecturas reales y cálculos de prueba está autorizado antes de terminar la app.
Aplicar AGENTS.md §3, «Autorización de desarrollo y pruebas»: reglas candidatas
trazadas, resultados no utilizables para tratamiento y conservación de estados
de validación. La falta de aprobación terapéutica no bloquea implementar o
simular; no esperar al cierre del hito Dexcom para desarrollar el motor.
Los datos o reglas ausentes bloquean solo lo dependiente, sin inventar valores.
La autorización de tratamiento real continúa pendiente.

### 3.4 Artefactos estándar

Crear cuando la fase correspondiente los necesite:

```text
docs/
  adr/                         decisiones arquitectónicas
  audit/legacy-clinical.md     inventario clínico de solo lectura
  contracts/                   esquemas y contratos versionados
  safety/                      peligros, mitigaciones y gates
  validation/                  informes de paridad/sombra/beta
shared/bolus-engine/           única implementación clínica
android/                       cliente Android y adaptadores
ios/                           futuro cliente/binding iOS, sin duplicar fórmulas
tests/vectors/                 vectores aprobados y saneados
scripts/verify.ps1             verificación local única
```

No crear carpetas vacías por estética. Cada una nace con un artefacto usado y
probado.

## 4. Puertas globales de seguridad

Estas puertas se aplican además de los criterios de cada fase:

| Puerta | Debe demostrar | Si falla |
|---|---|---|
| G0 — Alcance | Solo se modifica Bolus AI Next | detener y revertir el cambio fuera de alcance |
| G1 — Procedencia | Toda regla/parámetro clínico tiene fuente y versión | bloquear implementación/recomendación |
| G2 — Entradas | Glucosa, IOB y perfil requeridos son válidos y vigentes | fail closed con motivo explícito |
| G3 — Determinismo | Mismas entradas/versiones producen mismo desglose | no integrar el motor |
| G4 — Durabilidad | Confirmación local atómica anterior a sync | no habilitar autoridad Next |
| G5 — Idempotencia | Reintentos/duplicados no duplican efectos | no conectar escritura remota |
| G6 — Autoridad | Existe exactamente un escritor de tratamiento real | detener rollout |
| G7 — Evidencia | Pruebas, revisión y trazabilidad completas | no integrar en `main` |
| G8 — Publicación | Commit verificado contenido en `origin/main` | entrega incompleta |

## 5. Fases y criterios de aceptación

### Fase 0 — Baseline, gobierno y aislamiento de Legacy

**Objetivo:** establecer una base reproducible antes de crear código de producto.

**Trabajo:**

1. Confirmar que `DanielGTdiabetes/bolus_ai` sigue siendo producción y que Next
   no tiene credenciales de escritura hacia ella.
2. Consultar `DanielGTdiabetes/bolus_ai` en GitHub como fuente técnica primaria,
   registrar el SHA de `main` y mantener una copia de auditoría separada con push
   deshabilitado, sin modificarlo ni ejecutar efectos externos.
3. Crear `AGENTS.md`, este plan, plantilla de ADR, registro inicial de riesgos y
   mapa de responsables/aprobaciones.
4. Elegir mediante ADR la tecnología del núcleo compartido, build y soporte
   Android/iOS. La decisión debe probar reutilización real, no prometer una
   reimplementación futura.
5. Crear CI mínimo y `scripts/verify.ps1` al introducir el primer toolchain.
6. Definir clasificación de datos, política de fixtures/logs y gestión de
   secretos.

**Criterios de aceptación:**

- alcance y prohibición de modificar Legacy constan en la raíz;
- incertidumbres clínicas están registradas, no resueltas con defaults;
- el ADR del stack demuestra ruta Android/iOS y motor único;
- verificación local y CI ejecutan el mismo conjunto esencial de checks;
- el primer commit de gobierno está integrado en `origin/main`.
- `docs/LEGACY_SOURCE_MAP.md` identifica las fuentes reales del SHA auditado y el
  procedimiento para refrescarlas de forma reproducible.

**No habilita:** cálculo, registro de tratamiento ni escrituras a Legacy.

### Fase 1 — Auditoría clínica y técnica de Legacy (solo lectura)

**Objetivo:** explicar exactamente el comportamiento de producción que se pretende
comparar, incluidos errores y ambigüedades; no asumir que todo comportamiento es
clínicamente correcto.

**Trabajo:**

1. Inventariar entradas, salidas y fuentes: glucosa, perfil, insulina/IOB,
   alimentos, hora/zona y confirmaciones.
2. Seguir el inventario de `docs/LEGACY_SOURCE_MAP.md` desde callers/API/UI hasta
   las funciones ejecutadas; contrastar código, tests, commits y documentación
   del GitHub en el mismo SHA.
3. Trazar el cálculo real: CR, ISF/CF, objetivos, DIA/curva, IOB, correcciones,
   fibra/grasa/proteína/Warsaw si existen, límites y redondeo.
4. Identificar parámetros por horario, unidades, precedencias, cachés, fallbacks y
   manejo de errores.
5. Separar cuatro categorías: comportamiento observado, documentación histórica,
   regla clínicamente aprobada y defecto/decisión pendiente.
6. Comparar explícitamente el backend Python con `android-companion` y cualquier
   transformación del frontend; no declarar canónica una implementación solo por
   su ubicación.
7. Crear vectores de referencia saneados con input, output/desglose, versión de
   Legacy, procedencia y aprobación.
8. Catalogar fallos posibles de Dexcom, MyFitnessPal, reloj, red, base de datos y
   sincronización.

**Criterios de aceptación:**

- `docs/audit/legacy-clinical.md` permite reproducir cada componente observado;
- el informe registra el SHA GitHub y rutas/símbolos por cada afirmación;
- las divergencias backend/Android/frontend y los fallbacks existentes están
  catalogados y no se han importado como defaults de Next;
- ninguna incógnita está rellenada con un valor supuesto;
- fixtures no contienen secretos ni datos identificables;
- los vectores tienen procedencia/versiones y revisión;
- existe una matriz requisito -> evidencia -> vector -> estado de aprobación;
- se sabe qué comportamientos deben igualarse, corregirse deliberadamente o
  quedar bloqueados.

**No habilita:** copiar ciegamente bugs o declarar una regla clínicamente válida
solo porque está en producción.

### Fase 2 — Contratos de dominio y modelo de seguridad

**Objetivo:** fijar tipos, estados y fronteras antes de implementar fórmulas.

**Trabajo:**

1. Diseñar contratos versionados para glucosa, perfil, evento de insulina,
   comida/revisión, solicitud y resultado de cálculo.
2. Hacer explícitos unidades, timestamps, zona/offset, procedencia, versiones y
   calidad/estado.
3. Definir códigos estables de bloqueo y advertencia.
4. Elaborar análisis de peligros: dato ausente/antiguo, reloj incorrecto,
   duplicados, historial IOB incompleto, perfil ambiguo, fallo de persistencia,
   doble escritor y replay de sincronización.
5. Definir la huella canónica de inputs/perfil/motor sin incluir secretos.

**Criterios de aceptación:**

- no hay sentinelas clínicos ambiguos;
- contratos inválidos fallan antes de entrar al motor;
- cada peligro de severidad relevante tiene mitigación y prueba prevista;
- serialización es determinista y compatible con fixtures multiplataforma;
- los contratos no dependen de Android, UI, red o base de datos.

### Fase 3 — Núcleo clínico compartido

**Objetivo:** implementar la única versión canónica de reglas aprobadas.

**Trabajo:**

1. Crear `shared/bolus-engine` conforme al ADR.
2. Implementar validación y cálculo como funciones deterministas con dependencias
   explícitas.
3. Migrar una regla cada vez, vinculada a evidencia y vectores.
4. Devolver desglose, bloqueos, versión y huella; nunca solo una dosis.
5. Añadir unit tests, golden tests y tests de propiedades/invariantes que no
   inventen límites clínicos.
6. Publicar bindings/contrato demostrable para Android y una prueba mínima de
   consumo futuro desde iOS según el ADR.

**Criterios de aceptación:**

- no existe otra implementación de fórmulas en Android, iOS o backend;
- vectores aprobados coinciden exactamente o según el redondeo documentado;
- cualquier diferencia aprobada está en ADR/informe y tiene tests;
- inputs ausentes, inválidos o no aprobados producen bloqueo explícito;
- motor ejecuta sin red, base de datos, reloj global ni UI;
- suite pasa en todas las plataformas/bindings declarados.

**Bloqueo obligatorio:** una regla no documentada queda sin implementar o devuelve
“regla no disponible”; no se aproxima.

### Fase 4 — Persistencia local y máquina de estados

**Objetivo:** hacer durable y auditable el flujo local.

**Trabajo:**

1. Implementar base local Android (Room/SQLite si el ADR lo confirma).
2. Modelar glucosa, perfil versionado, insulina, comidas/revisiones,
   recomendaciones, confirmaciones y outbox de sincronización.
3. Aplicar transacciones: confirmación + evento local + item de outbox de forma
   atómica.
4. Definir identidades estables, deduplicación, retención, exportación/backup y
   recuperación.
5. Crear migraciones versionadas y tests de cada ruta soportada.

**Criterios de aceptación:**

- reiniciar la app no pierde una confirmación persistida;
- un fallo entre confirmación y red no pierde ni duplica el evento;
- historial conserva hashes/versiones originales;
- duplicados y conflictos no se resuelven silenciosamente;
- migraciones se prueban con bases fixture sin datos reales;
- funcionamiento local no requiere cuenta ni servicio remoto.

### Fase 5 — Dexcom G7 local y primer hito Android offline

**Objetivo:** abrir Android y mostrar correctamente una lectura local de Dexcom G7
sin Internet.

**Trabajo:**

1. Auditar de solo lectura la integración Legacy y las opciones autorizadas de
   Android, reutilizando el transporte de la Dexcom instalada. La compatibilidad
   debe resolverse en Next sin intervenir en el productor ni en Legacy.
2. Implementar un adaptador de plataforma separado del dominio.
3. Normalizar y persistir valor, unidad, timestamp del dato/recepción, tendencia,
   origen e identidad.
4. Detectar permiso ausente, fuente no disponible, duplicado, desorden, timestamp
   futuro e invalidez/caducidad según política aprobada.
5. Mostrar valor, unidad, origen, hora, antigüedad y estado; no insinuar vigencia
   cuando no pueda determinarse.
6. Ejecutar pruebas sin Internet y tras reinicio con Wi-Fi y datos móviles
   apagados y Bluetooth activo, sin activar modo avión (decisión D1 del
   propietario en ADR 0023), preservando la conexión del sensor G7.

**Criterios de aceptación:**

- una prueba en dispositivo abre la app sin Internet y muestra una lectura local
  válida con metadatos correctos;
- lectura caducada/invalidada se distingue y no alimenta cálculo;
- pérdida de permisos/fuente produce estado explícito, no un valor almacenado
  presentado como nuevo;
- duplicados y orden temporal tienen tests;
- no existe dependencia de NAS, Render o Telegram en el camino de lectura.

**Este es el primer hito funcional.** Aún no habilita cálculo de bolo.

### Fase 6 — Perfil versionado e IOB local

**Objetivo:** disponer de los otros inputs críticos con integridad demostrable.

**Trabajo:**

1. Crear importación/edición/confirmación de perfil con unidades y periodos
   explícitos.
2. Validar completitud, solapamientos, huecos, zona horaria, vigencia y límites
   aprobados.
3. Persistir nuevas versiones sin mutar las históricas.
4. Implementar IOB únicamente con DIA/curva/eventos aprobados y el motor común.
5. Detectar historial insuficiente, duplicado o conflictivo y propagar
   `desconocido/bloqueado`.
6. Probar cambios horarios, cambios de perfil y fronteras temporales observadas en
   los vectores aprobados.

**Criterios de aceptación:**

- ningún cálculo usa perfil incompleto o ambiguo;
- cada resultado IOB enlaza eventos, perfil, algoritmo e instante;
- `IOB desconocido` jamás se transforma en `0 U`;
- paridad por componente con los vectores Legacy aprobados;
- reinicio y modo avión conservan perfil/IOB local verificable.

### Fase 7 — Cálculo local completo y revisión humana

**Objetivo:** completar el flujo local sin conceder todavía autoridad real a Next.

**Trabajo:**

1. Entrada manual de comida con unidades explícitas y validación.
2. Caso de uso que reúne snapshots válidos de glucosa, IOB, perfil y comida.
3. Mostrar desglose y procedencia; bloquear si cualquier requisito falla.
4. Separar claramente calcular, revisar, confirmar y registrar.
5. Persistir confirmación local atómica antes de ponerla en outbox.
6. Probar totalmente offline, rotación/reinicio y fallos de almacenamiento.

**Criterios de aceptación:**

- con el mismo snapshot/versiones se reproduce el mismo resultado;
- la UI no permite confirmar un resultado bloqueado o desactualizado;
- si cambian inputs después de calcular, se invalida o recalcula mediante acción
  explícita, nunca en silencio;
- un fallo de persistencia impide presentar el registro como completado;
- el flujo completo pasa en modo avión con fixtures aprobados;
- la compilación sigue marcada como no autoritativa para tratamiento real.

### Fase 8 — Enlace MyFitnessPal con independencia del cálculo local

**Objetivo:** importar nutrición sin convertir el servicio en dependencia clínica.

La capacidad es parte obligatoria de la sustitución funcional. La ausencia de
cuenta o red permite usar el respaldo manual; no permite dar por implementado el
enlace MyFitnessPal ni retirarlo del alcance.

**Trabajo:**

1. Auditar método autorizado, contratos, autenticación, límites y disponibilidad.
2. Importar a un borrador local normalizado con origen, identidad, timestamp y
   huella/versiones.
3. Presentar revisión/edición/descarte antes de incluirlo en un cálculo.
4. Diferenciar comida nueva, revisión y reimportación; deduplicar de forma
   explícita.
5. Ofrecer entrada manual cuando el servicio no esté disponible.

**Criterios de aceptación:**

- caída o ausencia de cuenta no impide el flujo manual/local;
- no se reutiliza una comida/revisión antigua como si fuera actual;
- una reimportación idéntica no duplica el hecho local;
- diferencias del proveedor son visibles antes de confirmar;
- tokens no aparecen en logs, fixtures o repositorio;
- el recorrido MyFitnessPal observado en Legacy tiene equivalente probado en
  Next, conservando sus casos de uso aunque cambie el canal de acceso.

### Fase 9 — Modo sombra y paridad operacional

**Objetivo:** comparar Next con producción sin efectos laterales.

**Trabajo:**

1. Definir emparejamiento de ejecuciones equivalentes y minimizar datos.
2. Ejecutar Next con los mismos inputs/versiones verificables que Legacy.
3. Comparar input por input, IOB, cada componente, bloqueos, redondeo y total.
4. Clasificar discrepancias: input distinto, versión/perfil, timing, regla, error
   Legacy, error Next o indeterminada.
5. Crear panel/informe de paridad y proceso de triage.
6. Demostrar con tests/controles que Next no escribe tratamientos reales.

**Criterios de aceptación:**

- Legacy es el único escritor y los resultados Next se marcan no accionables;
- toda comparación demuestra equivalencia de entradas o se clasifica como no
  comparable;
- ninguna discrepancia indeterminada se cuenta como coincidencia;
- defectos reproducibles añaden tests;
- métricas, duración mínima y umbrales de promoción son acordados por el
  propietario antes de evaluar la salida; no se inventan en este plan;
- informe de salida registra volumen, cobertura, discrepancias y resolución.

### Fase 10 — Sincronización idempotente y servicios auxiliares

**Objetivo:** replicar el estado local de forma segura sin situar la red en el
camino crítico.

**Trabajo:**

1. Definir contratos de eventos y claves idempotentes por destino.
2. Implementar outbox durable, reintentos, backoff, estados terminales y acción
   manual.
3. Tratar respuesta perdida, replay, duplicado, desorden y conflicto.
4. Conectar uno a uno los destinos aprobados (backup, Nightscout, panel,
   Telegram, NAS/Render), inicialmente sin autoridad clínica.
   Si se prescinde del bot Telegram, trasladar sus casos de uso a alternativas
   probadas antes de considerar cubierta esa capacidad. No asumir que todos
   son mensajes o que una notificación local cubre un flujo remoto.
5. Asegurar que sync no recalcula ni reescribe decisiones confirmadas.

**Criterios de aceptación:**

- repetir N veces un evento con la misma clave produce un único efecto lógico;
- reinicio/pérdida de red no pierde la cola;
- un destino caído no bloquea cálculo/revisión/registro local;
- conflicto queda visible y auditable, sin “última escritura gana” implícita;
- pruebas de caos cubren respuesta perdida y reordenación;
- cada integración puede deshabilitarse sin romper el flujo local.

### Fase 11 — Beta controlada y cambio gradual de autoridad

**Objetivo:** permitir uso real de Next solo bajo controles explícitos y
reversibles.

**Precondiciones:** fases anteriores aceptadas; informe de sombra aprobado;
criterios de promoción, responsables y rollback escritos; ninguna incógnita
clínica crítica abierta.
Para declarar la sustitución completa, la matriz funcional debe demostrar que
ninguna capacidad actual de Legacy queda sin equivalente, incluido el enlace
MyFitnessPal y los casos de uso del bot aunque se haya sustituido Telegram.

**Trabajo:**

1. Implementar feature gate y exclusión mutua de autoridad por usuario/flujo.
2. Empezar con cohorte definida por el propietario, no por el agente.
3. Confirmación humana explícita, observabilidad mínima segura y soporte.
4. Ensayar rollback sin perder hechos locales ni crear doble escritura.
5. Revisar cada ampliación con evidencia acumulada.

**Criterios de aceptación:**

- solo uno de Legacy/Next puede registrar tratamiento real en cada momento;
- estado de autoridad es visible y auditable;
- rollback probado restaura el flujo autorizado sin duplicar eventos;
- métricas/periodo/criterios definidos por el propietario se cumplen;
- incidentes y discrepancias están resueltos o aceptados explícitamente;
- cada ampliación de cohorte tiene aprobación registrada.

### Fase 12 — Promoción, estrategia iOS y retirada reversible

**Objetivo:** convertir Next en principal y reducir infraestructura auxiliar sin
perder reversibilidad ni portabilidad.

**Trabajo:**

1. Aprobar formalmente el cambio de autoridad y ejecutar rollout gradual.
2. Mantener Legacy como rollback durante el periodo decidido por el propietario.
3. Congelar, no borrar, código/configuración/histórico de NAS/Render cuando se
   apruebe; conservar exportaciones y procedimiento de restauración.
4. Validar que el motor/contratos/golden vectors se consumen desde el prototipo o
   cliente iOS según el ADR, sin duplicar lógica clínica.
5. Documentar operación offline, backup/restore, incidentes y recuperación.

**Criterios de aceptación:**

- Next funciona como autoridad única bajo la configuración aprobada;
- dependencias externas pueden caer sin impedir el camino crítico local;
- backup, restore y rollback se han ensayado;
- Legacy y servicios retirados permanecen recuperables durante la retención
  aprobada;
- iOS consume el mismo motor o binding aprobado y los mismos golden vectors;
- informe final y decisión de cierre están integrados en `origin/main`.

## 6. Orden recomendado de los primeros cambios

### Entrega de interfaz adelantada — 2026-09-12

Por petición del propietario tras PR #19 se adelanta la estructura visual de los
flujos de fases 6–8 y herramientas auxiliares, manteniendo intactas sus puertas
clínicas. [Auditoría](audit/legacy-ui-2026-09-12.md),
[ADR 0007](adr/0007-legacy-android-navigation.md) y
[verificación USB](validation/android-navigation-2026-09-12.md).

Criterios de este incremento: Inicio y navegación equivalente al frontend real,
contraste explícito con Companion, pantallas locales para los accesos observados,
estados ausentes/pending visibles, cálculo y tratamiento bloqueados, restauración
y Atrás, verificación local/USB/CI, integración y árbol limpio. No completa
recepción Dexcom, persistencia, perfil, IOB, motor, importación ni paridad clínica.

### Entrega de borradores de comida — 2026-09-13

Mis platos y la entrada manual desde Bolo disponen de creación/lectura y
corrección por revisiones locales (sin borrado). `shared/meal-drafts` separa plato,
borrador, recomendación y hecho clínico; SQLite Android persiste revisiones con IDs
estables y fallos explícitos. Ausencia no equivale a cero. No incorpora catálogo,
validación nutricional, cálculo, timestamps de ingesta, sync ni tratamiento. Véanse
[ADR 0008](adr/0008-local-meal-drafts.md) y la
[validación del incremento](validation/local-meal-drafts-2026-09-13.md).

### Entrega de selección para revisión en Bolo — 2026-09-26

Incremento preparatorio de fases 2, 4 y 7: selección durable por ID/revisión desde
Mis platos y Comidas, presentación literal de campos/origen/ausencias y detección
de revisiones posteriores sin actualización silenciosa. SQLite v2 añade el slot
de revisión sin reescribir comidas. Guardar una corrección exige reselección
explícita. Cálculo y tratamiento permanecen bloqueados; no completa validación
nutricional ni flujo clínico. Véanse [ADR 0009](adr/0009-local-meal-selection.md)
y [validación](validation/local-meal-selection-2026-09-26.md).

### Entrega de retirada de selección — 2026-09-26

Continuación del ciclo de revisión local de fases 2, 4 y 7: Bolo permite retirar
explícitamente la selección coincidente u obsoleta. El puerto compartido y SQLite
confirman la ausencia solo tras persistir; reintentos son idempotentes y las
revisiones de comida se conservan. Pruebas cubren ausencia, rollback, reinicio,
reselección y lecturas en vuelo. Mantiene cálculo y tratamiento bloqueados, sin
reglas nutricionales nuevas. Véanse la ampliación del [ADR 0009](adr/0009-local-meal-selection.md)
y la [validación](validation/local-meal-selection-removal-2026-09-26.md).

### Entrega de restauración de revisiones — 2026-09-27

Continuación de fases 2, 4 y 7: una revisión anterior se restaura tras
confirmación explícita como contenido de partida del editor. Guardar crea la
revisión siguiente con procedencia `restored_from`, mismo control de conflicto e
idempotencia. SQLite v3 migra desde v1 y v2 sin reescribir filas. La selección de
Bolo no cambia. Cálculo y tratamiento siguen bloqueados. Véanse el
[ADR 0011](adr/0011-restore-meal-revision.md) y la
[validación](validation/local-meal-revision-restore-2026-09-27.md).

### Entrega de perfil clínico local — 2026-09-27

Primer paso de la fase 6 (trabajo 1 y 3): captura local del perfil como
versiones inmutables con unidad y zona declaradas, franjas completas en el
modelo, ausencia distinta de cero, huella canónica, origen auditado, restauración
como versión nueva y conflicto explícito. Un cambio de unidad nunca reinterpreta
valores. Base propia `clinical-profile.db` v1, comidas intactas. Sin límites,
DIA, conversión, propuestas, exportación ni uso clínico: cálculo y confirmación
siguen bloqueados. Véanse el [ADR 0012](adr/0012-local-clinical-profile.md) y la
[validación](validation/local-clinical-profile-2026-09-27.md).

### Entrega del editor de franjas del perfil — 2026-09-28

Continuación de la fase 6: el editor del perfil clínico permite dividir, unir
(solo valores exactamente iguales), mover límites compartidos y editar el valor
de cada franja, con cobertura 00:00–24:00 garantizada por construcción, 24 h y
resolución de 1 minuto. Franjas adyacentes iguales se conservan. Cambiar de
unidad conserva las fronteras de ISF y objetivo y pasa sus valores a «Sin
configurar». Máximo de 48 franjas solo para dividir. Indicador «Modificada» solo
de editor. Sin esquema nuevo, sin límites clínicos ni uso por el motor. Véanse el
[ADR 0013](adr/0013-clinical-profile-segment-editor.md) y la
[validación](validation/profile-segment-editor-2026-09-28.md).

### Entrega de confirmación de datos del perfil, parte 1 — 2026-10-03

Continuación de la fase 6 (trabajo 1 y 2): completitud estructural del perfil
sin límites clínicos, eventos append-only de confirmación y revocación con
identidad de operación, orden por `seq` y estado observado, validación conjunta
del historial, política común idempotente y `clinical-profile.db` v2 con
migración desde v1 verificada por definición y prueba de copia previa. Sin UI
nueva: la revisión, confirmación y revocación en pantalla y el texto de Bolo son
la parte 2. Cálculo y tratamiento siguen bloqueados en todos los estados. Véanse
el [ADR 0014](adr/0014-clinical-profile-confirmation-eligibility.md) y la
[validación](validation/profile-confirmation-domain-2026-10-03.md).

### Entrega de confirmación de datos del perfil, parte 2 — 2026-10-03

Pantalla de la parte 2 del ADR 0014 sobre el dominio de la parte 1, sin cambios
de esquema ni de reglas: estados E1 a E11 con sus textos, revisión de solo
lectura desde una lectura nueva con todas las franjas y los `0` destacados,
confirmar y retirar como acciones separadas con `operation_id` conservado en
reintentos y recreación, resolución de operaciones pendientes por identidad,
historial de confirmaciones, retiradas y superadas, y Bolo con «Perfil · no se
usa para calcular» sin leer el perfil. Cálculo y tratamiento siguen bloqueados.
Integrada mediante la PR #33 (merge commit `8940498`, Verify 37131464837 en
verde). Véase la [validación](validation/profile-confirmation-ui-2026-10-03.md).

### Entrega del contrato de indisponibilidad v2 — 2026-10-03

Implementación del [ADR 0015](adr/0015-profile-unavailability-contract.md)
(fases 2 y 6), autorizada por el propietario con D1 a D10: contrato v2 aditivo
en el núcleo compartido (53 combinaciones admitidas, elevación total de las 52
de v1, gramática y límites del detalle, rechazos con identificador estable,
copias defensivas y unión de detalles sin recorte), módulo común
`shared/profile-unavailability` que traduce `ProfileGateState` según las
secciones 6.1 y 6.2, y `ReadOverview` con `input.profile.policy_not_approved`
estático (D7). v1, SQLite, huellas, serialización y confirmaciones sin cambios.
Ningún consumidor usa el traductor. iOS no verificado. Aprobada por el
propietario con la decisión D11 (rechazo de fallos ajenos a la lectura) e
integrada mediante la PR #36 (merge commit `a57d2e5`, Verify 37142410544 en
verde). Véanse el [contrato](contracts/unavailable-input-v2.md) y la
[validación](validation/profile-unavailability-v2-2026-10-03.md).

### Entrega del primer consumidor del informe del perfil — 2026-10-04

Implementación de la opción A del
[ADR 0016](adr/0016-profile-unavailability-consumer.md) (fases 2 y 6), con A1 a
A6 y A4 precisada: Ajustes → Cálculo muestra, en un bloque técnico plegado, el
informe v2 del estado que ya presenta, derivado en cada render del modelo de la
pantalla. Solo se captura el rechazo conocido del traductor. Sin lecturas
nuevas ni textos nuevos. Bolo, `ReadOverview`, el motor, SQLite y el contrato
no cambian. Cálculo y tratamiento siguen bloqueados. Integrada mediante la PR
#39 (merge commit `c583e6a`, Verify 37177820636 en verde). Véase la
[validación](validation/profile-unavailability-screen-2026-10-04.md).

### Entrega del informe del perfil en Bolo y Diagnóstico — 2026-10-04

Implementación del [ADR 0017](adr/0017-bolo-profile-unavailability-details.md)
(fases 2 y 6), aceptado con B2 a B10 y la ampliación a Diagnóstico:
«Detalles del bloqueo» de Bolo y Diagnóstico muestra un único informe v2 con
glucosa, IOB y comida elevadas y las causas reales del perfil. E1 antes de la
primera lectura, sin reintentos, sin modificar versiones, franjas ni eventos
(la apertura de SQLite puede crear o migrar el esquema) y sin textos nuevos. Solo esas
pantallas y Ajustes → Cálculo inician lecturas del perfil. `ReadOverview`, el
motor, SQLite y el contrato no cambian. Cálculo y tratamiento siguen
bloqueados. `verify.ps1` comprueba el manifiesto empaquetado de los APK de
instrumentación. Aprobada por el propietario e integrada mediante la PR #42
(merge commit `929d5c1`, Verify 37901021591 en verde). Véase la
[validación](validation/bolo-profile-details-2026-10-04.md).

### Entrega del parser estructural Dexcom G7 — 2026-10-11

Preparación de la fase 5 (trabajo 3, parte estructural) según el
[ADR 0018](adr/0018-dexcom-g7-payload-parser.md), aceptado con D1 a D4:
`shared/dexcom-g7-payload` lee una copia tipada del broadcast observado y el
paquete autenticado, rechaza el mensaje completo ante cualquier defecto, lista
campos desconocidos por nombre, colapsa duplicados idénticos y rechaza los
conflictivos. El valor no tiene rango y toda lectura queda
`NOT_APPROVED_FOR_USE`. Sin consumidor, receiver, permisos ni persistencia:
`PendingDexcomSource` y la APK no cambian. Véase la
[validación](validation/dexcom-g7-payload-parser-2026-10-11.md).

### Entrega de la composición de recepción Dexcom G7 — 2026-10-11

Continuación de la fase 5 (trabajo 2 y estados del trabajo 4) según el
[ADR 0019](adr/0019-dexcom-g7-reception-composition.md): Android autentica al
emisor, solo después copia el `Bundle` sin convertir tipos, llama al parser
con el paquete autenticado y traduce el resultado a `authentication_failed`,
`parse_failed` o `policy_not_approved`. Sin receiver, permisos, persistencia
ni UI. Véase la
[validación](validation/dexcom-g7-reception-composition-2026-10-11.md).

### Entrega del registro local de observaciones Dexcom G7 — 2026-10-11

Continuación de la fase 5 (persistencia del trabajo 3, duplicados del trabajo
4) según el [ADR 0020](adr/0020-dexcom-g7-observation-log.md), con E1 a E4 del
propietario: base propia `dexcom-observations.db` append-only con mensajes,
rechazos sin contenido y lecturas con huella SHA-256 del transmisor,
duplicados contados, conflictos enlazados a la primera observación y fallo de
escritura como `persistence_failed`. Sin receiver ni consumidor. Véase la
[validación](validation/dexcom-g7-observation-log-2026-10-11.md).

### Entrega de la vista del registro Dexcom en Diagnóstico — 2026-10-11

Fase 5 (estado del trabajo 5) según el
[ADR 0021](adr/0021-dexcom-log-diagnostics-view.md), con F1 y F2 del
propietario: Diagnóstico lee el registro del ADR 0020 en cada entrada y
muestra, plegados, solo recuentos, rechazos por código, última recepción y
emisor. Nunca valores de glucosa. Leer no crea el fichero. Véase la
[validación](validation/dexcom-log-diagnostics-2026-10-11.md).

### Entrega del receiver Dexcom G7 desactivado — 2026-10-11

Fase 5 (trabajo 2), incremento preparatorio según el
[ADR 0022](adr/0022-dexcom-g7-receiver-disabled.md), con R1 a R3 del
propietario: `DexcomG7Receiver` declarado con `android:enabled="false"`,
activable solo por `adb`, sin el permiso del productor. Comprueba la acción,
autentica antes de leer y solo guarda lo autenticado. Con la política `Pending`
rechaza todo emisor sin leer ni abrir el registro. Diagnóstico muestra el
estado del componente y de la política. No valida la recepción con Dexcom real:
en ese incremento se dejaron pendientes release reproducible, opt-in de
identidad, anclas y permiso. La rectificación de alcance Dexcom de este plan
sustituye la exigencia de cambiar el productor por adaptar Next al envío actual.
Véase la [validación](validation/dexcom-g7-receiver-disabled-2026-10-11.md).

### Fallos de almacenamiento del receiver Dexcom G7 — 2026-10-11

Corrección tras revisar `main` en `ccfb753` (R10 del
[ADR 0022](adr/0022-dexcom-g7-receiver-disabled.md)): una excepción al abrir,
escribir o cerrar el registro en el hilo de escritura ya no puede cerrar el
proceso. Se entrega `DexcomReceipt.StorageFailed` con un código estable por
etapa y la glucosa sigue bloqueada como `persistence_failed`. Sin cambios en la
política (`Pending`) ni en la lógica clínica. Véase la
[validación](validation/dexcom-g7-receiver-storage-failure-2026-10-11.md).

### Fallos de la fase síncrona del receiver Dexcom G7 — 2026-10-11

Continuación de R10 (R11 del
[ADR 0022](adr/0022-dexcom-g7-receiver-disabled.md), decisiones 1a a 5a del
propietario con los ajustes de alcance y etapas): una excepción en
`DexcomG7Intake.accept` (autenticación, lectura de extras, parser o reloj,
cada una en su propio límite) ya no puede cerrar el proceso desde el hilo principal. Se
entrega `DexcomReceipt.IntakeFailed` con un código estable por etapa, sin
guardar nada. Un fallo de autenticación no lee extras, no abre el registro ni
lee el reloj. La glucosa sigue bloqueada (`authentication_failed`,
`parse_failed` o `clock_anomaly`). Los `Error` de la JVM no se capturan. Política `Pending` y
lógica clínica sin cambios. Véase la
[validación](validation/dexcom-g7-receiver-intake-failure-2026-10-11.md).

### Entrega de recepción por permiso, presentación y cálculo de prueba — 2026-10-12

Implementa los pasos 1 a 6 del [ADR 0023](adr/0023-dexcom-existing-transport-trust.md)
y el [ADR 0024](adr/0024-candidate-engine-test-calculation.md): puerta por
permiso con anclas I-2b y bloqueo durable, registro v2 con procedencia,
presentación de la última lectura en Inicio y Bolo, motor candidato único con
paridad exacta en 12 vectores de Legacy `bcac891` y cálculo de prueba en Bolo.
Evidencia y comprobaciones pendientes del Pixel (P1 a P6) en la
[validación](validation/dexcom-permission-reception-and-test-calculation-2026-10-12.md).

### Entrega de límites del cálculo en el perfil — 2026-10-12

[ADR 0025](adr/0025-profile-calculation-limits.md): paso de redondeo, bolo máximo
y corrección máxima pasan a ser límites del perfil en el esquema de contenido 2.
Se capturan en el editor, se versionan, se confirman con la versión y el cálculo
de prueba los toma de ella. `clinical-profile.db` v3 migra desde v1 y v2 sin
rellenar nada. Las versiones de esquema 1 dejan los límites como desconocidos y
bloquean solo los pasos que los necesitan. Motor `0.3.0-candidate`.
Comprobaciones y pendientes del Pixel en la
[validación](validation/profile-limits-2026-10-12.md).

### Entrega de IOB candidato en el motor — 2026-10-12

[ADR 0026](adr/0026-candidate-iob-from-dose-history.md): `CandidateIob` calcula
el IOB desde un historial de dosis explícito con las curvas de Legacy `bcac891`
(Walsh, bilineal, Fiasp, NovoRapid y lineal) y el reparto del bolo extendido.
Paridad exacta en 19 vectores capturados. Sin defaults de DIA, curva ni pico.
Exige cobertura desde `ahora - max(DIA, duración efectiva de la curva) - extendido máximo declarado`; historial
ausente, insuficiente, duplicado, futuro o incoherente bloquea, y los fallbacks
silenciosos de Legacy pasan a bloqueos. Motor `0.4.0-candidate`. Aún no hay
productor: Bolo sigue con IOB manual. Fase 6, puntos 4 y 5, solo en el motor.
La ventana usa la duración efectiva de las tablas sin estirar (regresión del
falso cero con DIA 4,99 h). `verify.ps1` y la CI reproducen los vectores de
Legacy desde el SHA fijado y exigen resultados no terapéuticos con validación
pendiente.

### Entrega de acción de la insulina en el perfil — 2026-10-12

[ADR 0027](adr/0027-profile-insulin-action.md): DIA (h), curva y pico (min
enteros) pasan al esquema de contenido 3, sin defaults ni rangos, versionados y
confirmables con el resto de la versión. `clinical-profile.db` v4
(`profile_insulin_curve`) migra desde v1, v2 y v3 sin rellenar nada. Las
versiones anteriores dejan la acción desconocida. Aún no se traduce a
`InsulinAction`: Bolo sigue con IOB manual hasta que exista el historial.
Pruebas del Pixel A1–A3 superadas (401 JVM y 181 instrumentadas en la
verificación completa). La base real era v2 vacía: actualización a v4
verificada sin relleno; A4 queda no comprobada (no había perfil real v3) por decisión del propietario, que autorizó integrar la PR de prueba.
Evidencia y límites en la
[validación](validation/profile-insulin-action-2026-10-12.md).

### Entrega de historial local de dosis e IOB calculado en Bolo — 2026-11-28

[ADR 0028](adr/0028-local-dose-ledger-and-calculated-iob.md): por decisión del
propietario el historial de dosis es local y lo alimenta Bolo. Módulo común
`shared/insulin-history` (eventos append-only con clave de idempotencia: inicio
del registro, dosis y anulación), `insulin-doses.db` v1 y elección en Bolo entre
IOB a mano e IOB calculado por `CandidateIob` con la acción de la insulina del
perfil. El IOB conserva su procedencia en la huella del bolo. Registro sin
empezar, ilegible o que no cubre toda la acción bloquea; nunca es `0 U` (desde
el 2026-12-04 el que no cubre toda la acción calcula con lo que tiene,
[ADR 0055](adr/0055-short-history-computes-as-legacy.md)). Las
entradas son anotaciones locales sin autoridad de tratamiento y sin
sincronización. Fase 6, puntos 4 y 5, y fase 7 en modo de prueba.
`verify.ps1 -DeviceTests` pasó en el Pixel con 189 pruebas instrumentadas; el
recorrido manual en Bolo queda pendiente
([validación](validation/local-dose-ledger-2026-11-28.md)).

### Entrega de fibra y Warsaw en el cálculo — 2026-11-28

[ADR 0029](adr/0029-fiber-and-warsaw-candidate-rules.md): descuento de fibra y Warsaw (grasa y proteína)
de Legacy `bcac891` en el motor único, con paridad exacta en 23 vectores
nuevos. Reglas en el esquema de contenido 4 del perfil, sin defaults; un factor
`0` desactiva la regla. Fibra, grasa y proteína son entradas explícitas: vacío
bloquea, nunca vale cero. Bolo las toma del formulario o de la revisión de
comida. Motor `0.5.0-candidate`. LC-008 cubierto salvo la entrega dual.

### La fibra no se resta — 2026-12-25

[ADR 0127](adr/0127-fibre-is-not-deducted-twice.md), decisión del propietario:
los hidratos de todas sus fuentes ya vienen sin fibra, así que el motor deja de
restarla. Divergencia declarada de Legacy; sube el bolo de las comidas con mucha
fibra. Los dos ajustes de fibra se conservan guardados, sin leerse ni mostrarse.
Motor `0.15.0-candidate`, reglas v8, códec v9. Vectores de Legacy intactos.

### Decisión sobre MyFitnessPal — 2026-11-28

El propietario descarta Health Connect para la fase 8: en su uso real llega
con mucho retraso y no funciona bien. El enlace se hará como el de Hermes en
Legacy, con la sesión (cookies) de MyFitnessPal, pero dentro del móvil y sin
servidor: ni NAS, ni Render, ni el EVO-X2. Antes de implementarlo hay que
auditar en solo lectura `scripts/hermes/mfp_sync_trigger.py`,
`scripts/hermes/sync_to_bolus.py` y `docs/HERMES_MYFITNESSPAL_BOLUS_SYNC.md`.
Las cookies nunca entran en logs, fixtures ni en el repositorio. El host BMAX
ya no existe; lo sustituye el EVO-X2, y cualquier mención al BMAX es histórica.
Auditoría, condición de no interferir con `bolus_ai` y diseño propuesto en el
[ADR 0032](adr/0032-myfitnesspal-session-on-device.md). El adaptador del mini
PC quedó auditado en ese ADR.

Primera entrega hecha el 2026-11-28: módulo común `shared/mfp-import`, sin red
ni sesión. Interpreta el texto de la página del diario, da fallos con código
estable, identidad `mfp:<fecha>:<comida>`, revisión SHA-256 y lectura estable
(dos cargas iguales, máximo tres). Un valor ilegible, negativo o de una columna
no configurada es desconocido, nunca `0`, y el total de una comida es
desconocido si lo es algún alimento. Cubre de la fase 8 la parte de dominio de
los puntos 2 y 4 (identidad, huella, comida nueva, revisión y reimportación).
Segunda entrega escrita el 2026-11-28: enlace Android en Ajustes del móvil,
apagado por defecto. Permiso de red usado solo por la sesión `WebView`,
limitada por código a los hosts de MyFitnessPal; lectura a petición con la
lectura estable del módulo común; importación comida a comida a un borrador
con la identidad de MyFitnessPal, sin cambiar el esquema de comidas; valores
desconocidos sin dato, nunca `0`. Probada en JVM y en el Pixel con datos sintéticos
(`OK (198 tests)`,
[validación](validation/mfp-link-device-2026-11-28.md)) y con la sesión real
del propietario: inicio de sesión, lectura, importación y Hermes leyendo
después ([validación](validation/mfp-link-real-session-2026-11-28.md)). El día
se confirma con la dirección o con el campo de fecha de la propia página, y se
admite `challenges.cloudflare.com` solo como recurso.

Tercera entrega escrita el 2026-11-29
([ADR 0035](adr/0035-mfp-read-on-exit-and-review-notice.md)): equivalente del
disparo automático y del aviso de revisión de Legacy. Con su propio
interruptor, apagado por defecto, un servicio de accesibilidad que solo recibe
cambios de ventana y no puede leer contenido detecta la salida de la app de
MyFitnessPal; Next lee el día actual con la misma sesión y la misma lectura
estable, guarda cada comida en su borrador y lanza una notificación local que
abre ese borrador. Validada ese día en el Pixel: `OK (214 tests)` y recorrido
real con el propietario (salida detectada, lectura en segundo plano, borrador y
aviso; [validación](validation/mfp-read-on-exit-2026-11-29.md)).

Cierre de la fase 8, 2026-11-29
([validación](validation/mfp-phase8-closure-2026-11-29.md)):

- **Fibra.** Ya no es una decisión pendiente. El propietario lo recordó ese
  día: «la fibra ya la leíamos de MyFitnessPal»; su diario tiene la columna
  desde el 2026-11-28. Sin regla nueva: si la columna faltara, la fibra queda
  sin dato y Bolo la pide.
- **Página real saneada.** Estructura leída de la sesión de Next en el Pixel
  con un guion de solo estructura (`scripts/mfp/`), fixture con contenido
  sintético y pruebas del analizador en JVM y en el `WebView` del Pixel. El
  analizador lee la página real sin cambios. La versión `/es/` usa el punto
  como separador de miles; no se lee (`mfp.page.columns_not_recognized`) y no
  se añadirán traducciones sin tratar ese formato.
- **Pixel.** Teclado y cortina dentro de MyFitnessPal no disparan lectura;
  Hermes sigue importando en `bolus_ai` con las dos lecturas simultáneas; una
  lectura fallida (sin red) avisa y la siguiente correcta retira el aviso.
- **Defecto corregido.** Android puede dejar el servicio de accesibilidad
  activado pero sin enlazar tras detener la app; la pantalla lo mostraba como
  activado. Ahora dice `mfp.exit.watch_not_running`.

**La fase 8 queda cubierta.** Sus criterios de aceptación tienen prueba, y el
recorrido de Legacy (salir de MyFitnessPal, lectura, aviso, revisión) tiene
equivalente validado en el teléfono sin NAS, Render ni EVO-X2. Sin comprobar:
una sesión rechazada real (cubierta con páginas sintéticas) y la convivencia
con Hermes durante días. iOS sigue sin verificar.

### Entrega de modo sombra por repetición — 2026-11-28

[ADR 0030](adr/0030-shadow-replay-of-legacy-calculations.md): Legacy guarda un
rastro de cada cálculo en `treatments.calculation_trace`, pero ninguna lectura
lo devuelve. La herramienta fuera de línea repite esos cálculos en el motor
único y los clasifica (coincide, coincide con matices, difiere, no comparable).
Extractor que minimiza los datos, paquete `engine.shadow` y módulo
`tools/shadow-replay`. Sin red y sin escritura. Fase 9, puntos 1 a 5.
Ejecutada el 2026-11-28 con los 325 cálculos reales de Legacy: 318 comparables,
318 coincidencias, 0 diferencias y 7 no comparables por reducción de ejercicio
([validación](validation/shadow-replay-real-data-2026-11-28.md)). Falta la
comparación de lo escrito en Dexcom y Nightscout.

### Entrega de reducción por ejercicio — 2026-11-28

[ADR 0031](adr/0031-exercise-reduction-candidate-rule.md): tabla de reducción
por intensidad y minutos de Legacy `bcac891` en el motor único, con paridad
exacta en 23 vectores nuevos. Motor `0.6.0-candidate`. Ejercicio como entrada
explícita en Bolo; previsto con datos desconocidos bloquea. La sombra repite el
ejercicio desde el desglose de Legacy: los 7 cálculos reales que faltaban
coinciden, y con ellos los 325 guardados en Legacy.

### Entrega de techo de IOB y aviso de apilamiento — 2026-11-28

[ADR 0033](adr/0033-iob-ceiling-and-stacking-warning.md): techo de IOB
(`max_iob_u`) y aviso de apilamiento (`min_bolus_interval_min`) de Legacy
`bcac891` en el motor único, con paridad exacta en 28 vectores nuevos. Motor
`0.7.0-candidate`, conjunto v4, códec v5. Los dos son campos del perfil
(esquema de contenido 5), sin defaults: `0` desactiva la regla; un techo sin
declarar bloquea el cálculo en ese paso y nunca significa «sin límite». El
aviso solo avisa, como en Legacy, y dice cuándo no pudo comprobarse. El último
bolo sale del registro local de dosis. La sombra repite el techo. Un perfil
guardado antes debe declarar el techo en una versión nueva para volver a
calcular.

### Entrega de IOB y último bolo en Inicio, y de Historial — 2026-12-03

[ADR 0036](adr/0036-home-summary-and-dose-history.md): Inicio deja de mostrar
textos fijos. El IOB es el del motor único con la acción de la insulina de los
ajustes y el registro local de dosis; el último bolo y la actividad reciente
salen de ese registro; el COB sigue sin dato porque Next no tiene regla de COB.
Cada valor ausente dice su causa y nunca se muestra como `0`. Historial lista
el registro por días, en solo lectura, con totales de insulina por día y de los
últimos 7 días, dosis anuladas marcadas y el registro del cálculo desplegable.
Sin esquema ni regla nuevos. Fase 7; cobertura parcial de LF-009, LF-010 y
LF-029 (Legacy `e48c4ab`). Frente al Historial de Legacy faltan los
macronutrientes por registro, el periodo a medida, la edición y «Guardar como
favorito»: dependen de guardar la comida con su hora junto a la dosis.

### Entrega de registro de comidas y COB — 2026-12-03

[ADR 0037](adr/0037-meal-log-and-candidate-cob.md). Decisión del propietario
de ese día: el COB de Next es el de `bolus_ai`. Modelo lineal de 4 h de Legacy
`e48c4ab` en el motor único (`engine.cob.CandidateCob`), con paridad exacta en
10 vectores capturados y bloqueo si el historial no cubre las 4 h, tiene una
entrada futura o es desconocido. Módulo común `shared/meal-log` y `meal-log.db`
v1: comidas con su hora, append-only, con nutrientes desconocidos como
desconocidos. En Bolo se empieza el registro, se anota una comida sin bolo y la
comida de un cálculo se anota con su dosis. Inicio muestra el COB; Historial,
las comidas y sus totales. No portados: fusión de duplicados entre fuentes y
`carbcurves` (el propietario confirmó que producción usa el lineal por
defecto).

### Entrega de bolo dual y plan de la segunda dosis — 2026-12-03

[ADR 0038](adr/0038-dual-delivery-and-second-dose-plan.md). El motor devuelve
el reparto como Legacy (16 vectores, `bcac891`; motor `0.8.0-candidate`,
conjunto v5, códec v6) y `DualSplit` reproduce el plan por porcentaje de la web
(14 vectores, `e48c4ab`). Decisiones del propietario: reparto por porcentaje,
un solo tiempo, caducidad de 6 h y auto-activación por grasa y proteína.
Ajustes de bolo dual en el esquema de contenido 6 del perfil, sin defaults.
Bolo elige la entrega; al registrar se anota la dosis de ahora y un plan en
`dual-plans.db`; Inicio muestra la segunda dosis pendiente (poner o cancelar;
«Recalcular» se quitó con el ADR 0091) y una notificación local avisa a su hora. La dosis prevista no
entra en el IOB hasta anotarse.

### Estrategia Warsaw en Ajustes — 2026-12-04

[ADR 0048](adr/0048-warsaw-strategy-in-settings.md). A petición del
propietario, «Automática» / «Factor simple» deja la fila «Hidratos» de Bolo y
pasa a Ajustes → Cálculo, junto a fibra y Warsaw. Esquema de contenido 7 del
perfil y `clinical-profile.db` v6 (migración desde v1–v5, probada en
dispositivo); sin valor por defecto: los ajustes guardados antes la tienen
desconocida y solo bloquea la comida con grasa y proteína que la necesita, con
su causa. bolus_ai (`e48c4ab`) calcula siempre en automática porque ningún
cliente envía `strategy`. Motor `0.10.0-candidate`, códec v7.

### Gráfica de pronóstico, fase 1 — 2026-12-04

[ADR 0040](adr/0040-forecast-chart-activity-lane.md). El propietario pidió la
gráfica nueva del plan [`FORECAST_CHART_PLAN.md`](FORECAST_CHART_PLAN.md).
`engine.forecast.CandidateActivityLane` lleva el IOB y el COB candidatos hacia
delante cada 5 min hasta cero con los calculadores canónicos (bit a bit con
sus vectores de Legacy; sin reglas nuevas ni cambio de versión del motor).
Inicio y Predicción muestran «Lo que queda por actuar» y la gráfica marca las
dosis y comidas anotadas. No se dibuja glucosa futura: la banda es la fase 3.

### Gráfica de pronóstico, fases 2 y 3 — 2026-12-05

[ADR 0057](adr/0057-forecast-band-what-usually-happens.md). El propietario
aceptó las decisiones 3 a 6 del plan (percentiles 10–90 con mediana, 20 casos,
2 horas, siembra desde bolus_ai). `engine.forecast.GlucoseOutcomes` cuenta lo
que hizo de verdad la glucosa tras situaciones parecidas (lectura guardada y
lectura guardada un horizonte después), por contexto, y mide candidatos contra
ello. Inicio y Predicción dibujan la banda «Glucosa futura» desde la glucosa
actual con su número de casos y su origen, o dicen cuántos faltan; Diagnóstico
muestra el banco de medida. Siembra única con agregados de bolus_ai
(`e48c4ab`), leída en solo lectura y llevada al móvil fuera del repositorio.
Informativa: no entra en ninguna dosis; versión del motor sin cambios.

### Gráfica de pronóstico, fase 4 — 2026-12-05

[ADR 0063](adr/0063-forecast-formula-candidates.md). `engine.forecast.FormulaCandidates`
mide en el banco de Diagnóstico el núcleo de la fórmula observada en bolus_ai
(`e48c4ab`), el término de insulina solo y el núcleo con cada curva, a partir
del IOB y del COB candidatos y de los ajustes de ahora; el banco cuenta además
las hipos anunciadas que no ocurren. Ninguna fórmula se dibuja: el propietario
fijó el criterio el 2026-12-05 (decisión 7 del plan, ADR 0063) y en la primera
lectura ninguna lo cumple; se vuelve a leer con 60 días de registros.
Informativa; versión del motor sin cambios.

### Gráfica de pronóstico, recorrido de la última comida — 2026-12-07

[ADR 0093](adr/0093-meal-path-on-the-trend-line.md), con «Sí, siembra» y «Sí,
constrúyelo» del propietario y la
[medición](audit/legacy-meal-response-2026-12-07-e48c4ab8.md) de ese día.
`engine.forecast.MealPath` (reglas `meal-path-v1`) suma a la línea de
tendencia, tras una comida con hidratos anotados, el recorrido típico de su
franja y tramo de 30 min, movido por los hidratos de esa comida frente a los
habituales; si falta algo, la línea es la de antes y Diagnóstico dice por qué.
Siembra única de agregados en `meal-path-seed.db` v1 (en la copia local). La
tarjeta dice lo mismo; solo se mueve la línea. Informativo
(`usableForTreatment = false`), sin cambio de versión del motor; no cuenta
dosis, grasa ni proteína, no anuncia hipoglucemias ni simula un bolo.

### Aviso de «Estado basal» y propuesta de ajuste de la basal — 2026-12-07

[ADR 0096](adr/0096-basal-status-notice-and-adjustment-proposal.md), con el
«Ambas» del propietario. Parte 1, implementada: notificación local «Revisa tu
basal» cuando «Estado basal» (ADR 0054) encuentra hipoglucemias nocturnas o la
glucosa al levantarse alta o baja, una vez por hallazgo, valorando el día de la
última noche terminada; sin dosis, sin reglas nuevas y sin avisar si algo no se
puede leer. Parte 2, implementada: con «Sugerir ajuste de la basal» marcado en
Ajustes → Cálculo (esquema de contenido 13, apagado por defecto), Basal y el
aviso dicen en texto cuánto subir o bajar la basal según guías de DM1
(Osakidetza, DAFNE, NHS Tayside, CUH, UHB) con las decisiones del propietario:
−2 U tras una hipo nocturna o un ayuno por debajo de 70 mg/dL; +2 U con 3
mañanas por encima de 130 mg/dL, noches que suben más de 27 mg/dL, sin bajas y
5 días con la dosis (Toujeo). La sugerencia tiene su propio episodio de aviso;
`basal-status-notice.db` v2 (migra la v1), fuera de la copia local. Regla
candidata `guideline-basal-titration-candidate-v1`; nunca cambia ni rellena la
basal.

### Curva de absorción según la comida — 2026-12-07

[ADR 0095](adr/0095-carb-absorption-curve-by-meal.md), con el «Ok» del
propietario a «interruptor apagado por defecto y en recta solo la comida a la
que le falten datos». `CandidateCob` gana el modelo `carbcurves` de Legacy
`e48c4ab` (reglas `legacy-cob-carbcurves-candidate-v1`, 15 vectores bit a bit
con `capture_cob_curve_vectors.py`): la curva de cada comida depende de su
fibra, grasa y proteína y dura de 2 a 6 h. Interruptor «Curva de absorción
según la comida» en Ajustes → Cálculo (esquema de contenido 12), nunca activo
por defecto; desmarcado, el COB, su huella y la gráfica son los de antes, byte
a byte. Con él, la celda COB de Inicio y las gráficas «Lo que queda por actuar»
y «¿Y si…?» siguen la curva; una comida con un nutriente sin anotar va en
recta de 4 h, sola. Diagnóstico → «Cálculo de Bolo» dice el modelo y la curva
de cada comida. Informativo (`usableForTreatment = false`): no entra en el
bolo, el IOB, Autosens ni la línea de «Glucosa futura».

### Curva Walsh: modelo exponencial publicado — 2026-12-07

[ADR 0097](adr/0097-walsh-curve-published-exponential-model.md), con el «Sí,
corrígela» del propietario. `InsulinCurves` da a `walsh` la insulina restante
y la actividad del modelo exponencial de oref0 y Loop en lugar de las de
Legacy, que actúan al máximo al ponerla e infravaloran el IOB. Afecta al IOB
de Inicio y Bolo, a las gráficas «Lo que queda por actuar» y «¿Y si…?», a
Autosens y a la comprobación de ISF; las demás curvas no cambian. Motor
`0.14.0-candidate`. Los vectores de Legacy siguen comprobando su fórmula con
`LegacyWalshReference` (solo pruebas); los que cambian quedan listados como
divergencia declarada. En Ajustes la curva se llama «Exponencial (Walsh)», y la
gráfica ya no monta la etiqueta de una hora sobre «Ahora». Candidata
(`usableForTreatment = false`).

### Aviso de hipoglucemia a pantalla completa — 2026-12-07

[ADR 0098](adr/0098-hypo-risk-full-screen-alert.md), a petición del
propietario: interruptor «Aviso a pantalla completa» en Ajustes → Avisos
(apagado por defecto, fuera de la copia local). Con él, el aviso del episodio
«Riesgo de hipoglucemia» del ADR 0053 sale por un canal propio con vibración y
sin sonido y abre, con el móvil bloqueado, una pantalla que parpadea en rojo con
la última glucosa, su antigüedad y su flecha y los tres botones del aviso. El
motor y las reglas de los avisos no cambian. Ajustes → Avisos dice si Android
niega la pantalla completa o si el aviso no puede saltarse No molestar.

### Gráfica de pronóstico, línea de tendencia — 2026-12-05

[ADR 0076](adr/0076-glucose-trend-line.md), a petición del propietario
(«Apliquemos lo en la app»). `engine.forecast.GlucoseTrend` ajusta por mínimos
cuadrados, en el teléfono y con sus lecturas guardadas, el modelo que ganó en
la medición (nivel de ahora y cambio de los últimos 15 y 30 min). La tarjeta
«Glucosa futura» de Inicio y Predicción dibuja la línea con su margen; sin
línea queda la banda con la causa. Diagnóstico añade el ajuste y su medida en
el último cuarto del periodo. Informativa (`usableForTreatment = false`), sin
cambio de versión del motor ni de ningún cálculo. No anuncia hipoglucemias ni
simula un bolo.

### Gráfica de pronóstico, medición de dos candidatos más — 2026-12-05

[Medición](audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md) autorizada
por el propietario («Sí, lánzala») contra cuatro meses de bolus_ai (`e48c4ab`),
en solo lectura y sacando solo agregados, con la decisión 7 revisada (decisión
9 del plan). La fórmula corregida con lo observado se descarta. Un modelo
ajustado con sus lecturas (nivel y cambio reciente) gana a «se queda igual» a
30, 60 y 120 min en los tres contextos, con un mes que el ajuste no vio.
Consultas y ajuste en `scripts/shadow/forecast_personal_model.sql` y
`forecast_personal_fit.py`. La medición no cambia el motor; la línea llegó
después con el ADR 0076.

### Gráfica de pronóstico, fase 5 (solo el carril) — 2026-12-05

[ADR 0068](adr/0068-forecast-what-if-lane.md). `CandidateActivityLane` admite
una dosis y unos hidratos hipotéticos en el instante del cálculo y los pasa por
los mismos calculadores de IOB y COB. Bolo enseña «Con este bolo» bajo el
resultado (del bolo dual, solo la parte de ahora) y Predicción el formulario
«¿Y si…?», que no guarda ni anota nada. No se dibuja glucosa futura: la
simulación de `/whatif` no se reproduce; el propietario aceptó esa diferencia
funcional el 2026-12-05 (decisión 8 del plan:
«Si la diferencia soporta más que una curva errónea y no fiable, adelante»). Sin reglas nuevas ni cambio de
versión del motor.

### Bolo solo con el cálculo — 2026-12-04

[ADR 0047](adr/0047-bolus-screen-only-the-calculation.md). A petición del
propietario, Bolo deja solo el cálculo y un botón para registrar el total.
Empezar los registros y anotar dosis o comidas a mano pasan a Historial; los
límites del perfil, la identidad del motor y la huella pasan a Diagnóstico.
Solo presentación: motor, bloqueos y persistencia sin cambios. La estrategia
Warsaw sigue en Bolo hasta decidir su campo en el perfil.

### Punto de inyección junto al total, basal rellenada y respuesta al tocar — 2026-12-06

[ADR 0077](adr/0077-site-by-total-basal-prefill-press-feedback.md), tras el uso
en el Pixel: en Bolo, el punto de inyección con su mapa y el botón que anota la
dosis van justo debajo del total y «Calcular bolo» lleva el resultado arriba;
«Anotar basal» empieza con las unidades de la última dosis del registro (en
blanco sin ella y tras guardar); los botones responden al toque con vibración,
rebote y una onda visible también cuando la pantalla se reconstruye; bajo la
línea de tendencia solo queda la estimación. «Más» pierde las pantallas que
solo enlazaban o repetían otras («Centro móvil», «Sin conexión», la página de
Nightscout, Ajustes → Logs); «Ajustes del móvil» pasa a «MyFitnessPal»,
«Estado de sincronización» a «Diagnóstico» y «Predicción» a «¿Y si…?», sin la
gráfica que ya está en Inicio. Sin cambios en el motor.

### Valores poco plausibles e IOB de respaldo — 2026-12-06

[ADR 0088](adr/0088-implausible-values-confirmation-and-fallback-iob.md),
decisiones del propietario «Glucosa y dosis» y «Solo como respaldo». Bolo
pregunta «¿Es correcta la glucosa?» por una glucosa escrita fuera de
40–400 mg/dL antes de enseñar el resultado y «¿Es correcta esta dosis?» por un
total de más de 12 U antes de poder anotarlo, con «Sí, es correcto» y
«Corregir»; la respuesta vale para ese resultado y un recálculo vuelve a
preguntar. El IOB ya no se elige: es el del registro siempre que el motor lo
calcula, y solo cuando no puede Bolo dice la causa y ofrece escribirlo; un
número escrito queda marcado con `iob.typed_fallback`. Lo confirmado y el IOB
escrito van al resultado y a la auditoría (códec v6 solo entonces). Motor sin
cambios; sin nada que declarar, petición, huella y auditoría son las de antes.
Pendiente: cifras para hidratos e IOB, y la glucosa con perfil en mmol/L.

### Bolo dual automático por grasa y proteína — 2026-12-06

[ADR 0089](adr/0089-auto-dual-by-fat-and-protein-thresholds.md), modifica el
punto 2 del ADR 0056 a petición del propietario. Con la estrategia Warsaw
«Automática» e hidratos > 0, Bolo vuelve a empezar con «Bolo dual» cuando la
grasa o la proteína conocidas llegan a la cantidad que la persona guarda en
Ajustes → Cálculo → «Bolo dual» (casilla «Bolo dual automático por grasa y
proteína», que propone los 15 g y 20 g de Legacy `e48c4ab`,
`BolusPage.jsx:261`); con «Factor simple» o sin elegir, nunca. Esquema de
contenido del perfil 10 con dos filas más de `profile_limits`:
`clinical-profile.db` sigue en v6, pero una versión anterior de la app no lee
lo guardado después (copiar el archivo antes de instalar). Solo cambia la
preselección; el motor, la huella y la auditoría no cambian. Pruebas:
`ProfileDualAutoTest`, `DualSplitTest`, `DualDeliveryTest`, `DualAutoFormTest`;
en dispositivo, escritas y sin ejecutar, `ClinicalProfileDualAutoDeviceTest` y
`ClinicalProfileDeviceTest`.

### Escritura externa en Dexcom y Nightscout — 2026-12-06

[ADR 0092](adr/0092-external-writes-nightscout-and-dexcom.md), relevo
autorizado por el propietario para parar `bolus_ai` en NAS y Render. Next
anota en la app de Dexcom la insulina rápida (las dos partes de un dual), la
lenta y los hidratos, y envía a Nightscout los tratamientos (con anulación y
corrección) y la glucosa de Dexcom, desde una cola local derivada de los
registros (`shared/external-sync`, `external-sync.db` v1). Interruptores en
Ajustes → Dexcom y Ajustes → Nightscout, apagados por defecto y también tras
restaurar; solo lo anotado desde su encendido se envía solo y lo anterior se
envía a mano desde Historial o Basal. Estado, Diagnóstico y cada anotación
dicen dónde fue y por qué espera. Sin cambios en el motor ni en los registros.
Pendiente: el propietario para `bolus_ai` y la comprobación en el Pixel
(«Comprobación en el móvil» del ADR).

### Recordatorio de bolo olvidado — 2026-12-06

[ADR 0086](adr/0086-missed-bolus-reminder.md): capacidad nueva, sin
equivalente en `bolus_ai`. Una comida anotada de 15 g de hidratos o más sin
dosis anotada da, 30 minutos después de comer, una notificación local que solo
dice la comida y su hora y pide comprobar si la insulina ya se puso; abre
Historial y se puede deslizar. «Sin dosis anotada»: sin dosis enlazada, sin
dosis puesta desde la hora de la comida y sin dosis anotada después de la
comida; un registro de dosis ilegible o sin empezar no avisa. Una vez por
comida (también corregida), guardado en `missed-bolus.db` v1. Cifras del
propietario; límites conocidos: el prebolo anotado aparte y antes no cuenta, y
el aviso no caduca (decisión pendiente). Reglas en `shared/missed-bolus`; sin
cambios en el motor.

### Avisos de seguridad en Bolo — 2026-12-06

[ADR 0087](adr/0087-bolus-safety-warnings.md): junto al resultado de Bolo, la
comprobación de bajada rápida en sus tres estados (con aviso desde 2 mg/dL por
minuto, sin aviso, o sin comprobar con su causa) con la pendiente de los
avisos de glucosa, y la guía de hipoglucemia (regla del 15; nivel 2 bajo
54 mg/dL) cuando Bolo se para por glucosa baja. Se recalculan en cada repintado,
también con el tic de Bolo. Solo avisos: ni la dosis, ni su huella, ni su
auditoría cambian, y nada bloquea el botón. Reglas `bolus-safety-warnings-v1`,
candidatas; motor `0.12.0-candidate` sin cambios. El aviso de hipoglucemia
prevista tras la dosis queda parado: ningún pronóstico del motor cuenta una
dosis sin fórmula nueva.

### Flecha de tendencia y redondeo según la flecha — 2026-12-06

[ADR 0090](adr/0090-trend-arrow-on-screen-and-directed-rounding.md), a petición
del propietario. La flecha del sensor se ve tras el valor de la glucosa actual
en Inicio, en la tarjeta «Glucosa» de Bolo y en el widget (palabras para el
lector de pantalla; ninguna sin dirección o caducada), con una sola
normalización en el motor que también usa la espera antes de comer. Ajustes →
Cálculo gana «Redondeo según la flecha» y «Cambio máximo por la flecha»
(propone 0,5 U de Legacy `e48c4ab`): marcado, la parte de ahora se redondea
como el «Redondeo Inteligente (Techne)» de Legacy (`bolus_engine.py:74-136`,
`:353-359`), regla candidata `legacy-techne-rounding-candidate-v1`; desmarcado,
nada cambia. Motor `0.13.0-candidate` y reglas v7 sin cambios; esquema de
contenido del perfil 11 (dos filas más, `clinical-profile.db` sigue en v6;
copiar el archivo antes de instalar); auditoría v7 solo con la casilla
marcada (la v6 sigue siendo la del ADR 0088). 39 + 23 vectores capturados de Legacy. La sombra sigue sin comparar
los registros con Techne y flecha (la traza no trae el máximo ni el alcohol).
Pendiente del propietario: el artefacto binario de `floor` al bajar (2,4 U con
paso 0,1 da 2,3 U, igual que Legacy). Pruebas: `CandidateTrendRoundingTest`,
`SensorTrendsTest`, `ProfileTrendRoundingTest`, `TrendRoundingAppTest`; en
dispositivo, escritas y sin ejecutar, `ClinicalProfileTrendRoundingDeviceTest`
y `ClinicalProfileDeviceTest`.

### Bolo máximo en el paso de redondeo — 2026-12-06

[ADR 0085](adr/0085-max-bolus-on-the-step.md): un total recortado por el bolo
máximo baja al mayor múltiplo del paso de redondeo que no lo supera (7,3 U con
paso 0,5 U → 7,0 U), con aritmética decimal exacta; las partes de un reparto
siguen sumando el total. Ajustes → Cálculo no guarda un bolo máximo fuera del
paso y dice la causa en el campo; uno ya guardado no bloquea. El redondeo
sigue al paso más cercano (decisión del propietario). Divergencia declarada
de Legacy: reglas `legacy-backend-core-candidate-v7`, motor
`0.13.0-candidate`; ningún vector capturado llega a ella y la repetición en
sombra la clasifica como `DECLARED_DIVERGENCE`. Pendiente aparte: la regla de
fibra con fibra mayor o igual que los hidratos, que analiza el propietario.

### Límites de Autosens alrededor de 1 y Bolo que se repinta solo — 2026-12-06

[ADR 0084](adr/0084-autosens-bounds-around-one-and-bolus-self-refresh.md):
cierra dos puntos que el ADR 0082 dejó observados. Ajustes → Cálculo no deja
guardar límites de Autosens que no contengan el 1 (ratio neutro, «sin ajuste»)
y el motor único rechaza esos límites en sus tres reglas con
`autosens.ratio_bounds.exclude_neutral`: los ya guardados dejan Autosens sin
ajuste y Bolo dice por qué, sin recortar nada. Reglas de Autosens `v2`; motor
`0.12.0-candidate` sin cambios, y con Autosens apagado todo es byte a byte lo de
antes. Mientras Bolo está a la vista se repinta cada 30 s con un planificador
inyectable: la antigüedad de la glucosa avanza, la tarjeta «Glucosa» dice
también la de Dexcom, y un resultado cuya lectura o glucosa escrita caduca se
descarta y se calcula otra vez con `invalidateIfChanged`. Se para al salir de
Bolo y en `onPause`.

### Selector de hora en rueda — 2026-12-06

Aviso del propietario: al mover una franja horaria en Ajustes → Cálculo, la
esfera del reloj de 24 horas no le dejaba marcar las 16:00. Todo selector de
hora de Next (franjas, basal, historial) pasa a ser una rueda de horas 00–23 y
minutos, con un único atributo del tema. Solo presentación: el texto `HH:MM`
sigue siendo lo que lee el modelo y las reglas de las franjas no cambian
(`ClinicalProfileDeviceTest.theTimePickerIsAWheelOfTwentyFourHours`).

### Auditoría de seguridad del cálculo — 2026-12-06

[ADR 0082](adr/0082-safety-audit-typed-glucose-and-supplement-wait.md):
auditoría del motor y de cómo Android monta sus entradas. Una prueba de
invariantes con 80 000 peticiones generadas no encuentra ningún total negativo,
por encima del bolo máximo ni con glucosa menor de 70. Corregido alrededor: la
glucosa escrita que no es un número bloquea en lugar de dosificar la comida sin
comprobar; la escrita a mano vale 10 minutos y enseña su antigüedad; anotar la
dosis vacía el formulario de Bolo; el suplemento por cetonas espera 2 horas
desde cualquier insulina rápida; las partes de un reparto suman siempre el
total; la basal de un día es la suma de sus dosis y una dosis con fecha
posterior deja la dosis diaria sin calcular. Motor `0.12.0-candidate`, reglas
de los modos `v2`. Con modos y Autosens apagados y entradas válidas los
resultados son los de antes.

### Modo enfermo y modo alcohol — 2026-12-06

[ADR 0079](adr/0079-sick-and-alcohol-modes.md): Bolo tiene los interruptores
«Modo enfermo» y «Alcohol», e Inicio dice cuáles están activos. Con el modo
enfermo y cetonas de 1,5 a 3,0 (o más de 3,0) con glucosa por encima de
11 mmol/L, la corrección se sustituye por el 10 % (o el 20 %) de la dosis
diaria, como mucho cada 2 horas, con sus avisos, consejos y un recordatorio
cada 2 horas; las cetonas son un test externo de sangre o de orina, y «sin
medir» nunca es 0: sin medidor y con glucosa por encima de 216 mg/dL se pone una
dosis extra del 10 % una vez por episodio. Todo en mg/dL; con ajustes en mmol/L
el modo enfermo no calcula. Con el modo alcohol, durante
24 horas no se suma corrección positiva. Las dosis y comidas anotadas con un
modo lo llevan y quedan fuera de «Comprobar ISF» y Autosens. Reglas candidatas
de guías publicadas (Legacy no cambia ninguna dosis); con los modos
desactivados el cálculo y su auditoría son los de antes byte a byte.
Registros: `insulin-doses.db` v4, `meal-log.db` v3 y `temporary-modes.db` v1.

### Textos sin nombrar bolus_ai — 2026-12-06

[ADR 0078](adr/0078-no-project-names-on-screen.md): ningún texto de la app
nombra `bolus_ai`, «Legacy» ni «Hermes». Las ayudas de Resumen de la noche,
Basal, Estadísticas, Suministros, Avisos, MyFitnessPal, Ajustes → Cálculo y la
Base de alimentos dicen lo que hace Next sin compararlo; el desglose del bolo
dice «ref.» ante el SHA de origen y la tarjeta de «lo que suele pasar» habla de
«datos importados». `verify.ps1` impide que vuelvan. Sin cambios en el motor ni
en lo que se persiste.

### Widget de la pantalla de inicio — 2026-12-06

[ADR 0083](adr/0083-home-screen-glucose-widget.md): un widget de Android con la
glucosa actual de la tarjeta de Inicio (misma lectura, vigencia de 10 minutos,
causas y color), su antigüedad y hora de medida, la hora de su propio dibujo y
el botón «Bolo»; tocar la glucosa abre Inicio. Caducada o ausente, no hay
número: se dice la causa. Se repinta con cada mensaje Dexcom, con una alarma
inexacta que no despierta el teléfono cada minuto (antes si la cifra caduca) y
cada 30 minutos por el sistema. No calcula, no muestra dosis, no usa la red ni
escribe. `GlucoseWidgetBlockTest` en JVM; sin probar todavía en el Pixel.

### Listas acotadas: pocas a la vista y el resto se busca — 2026-12-06

[ADR 0081](adr/0081-bounded-lists.md): Historial («Últimos 7 días»), el
historial de basal, Comidas guardadas, Mis platos y las sugerencias de ISF
resueltas muestran las 10 más recientes, sin «Ver más» infinito. Lo demás se
busca: por fechas en Historial y Basal (resultado de 10 en 10) y por nombre en
Comidas y Mis platos. Los totales y sumas por día siguen contándolo todo. Solo
presentación y orden de lectura de las comidas (última guardada primero); sin
cambios en el motor ni en lo que se persiste.

### Bolo de corrección, «Todo ahora» y punto de inyección a la vista — 2026-12-05

[ADR 0056](adr/0056-bolus-correction-delivery-sites-details.md): «Solo
corrección» en Hidratos y botón «Calcular solo corrección (sin hidratos)»; Bolo
empieza siempre en «Todo ahora» salvo que el perfil pida el dual por defecto; la
fila «Punto de inyección» de Bolo y Basal sale desplegada con «Toca: …» y el
mapa; «Detalles del bloqueo» solo en Diagnóstico. Sin cambios en el motor.

### «Comprobar ISF» — 2026-12-05

[ADR 0059](adr/0059-isf-check.md): Ajustes → Análisis compara el ISF del perfil
con lo que bajó la glucosa tras las correcciones limpias de 7, 14 o 30 días,
con la regla candidata de `bolus_ai` en el motor único (63 vectores) y los
registros del teléfono. Es una comprobación: no escribe en el perfil ni entra
en ningún cálculo. Autosens y las sugerencias de ISF quedan cubiertos por los
ADR 0071 a 0074 (sección siguiente).

### Autosens en la app — 2026-12-05

[ADR 0074](adr/0074-autosens-in-the-app.md), con las reglas del
[ADR 0071](adr/0071-autosens-and-dynamic-isf-rules.md), los ajustes del
[ADR 0072](adr/0072-profile-schema-9-autosens-settings.md) y las sugerencias
del [ADR 0073](adr/0073-isf-suggestions.md): con el interruptor de Ajustes →
Cálculo activado, Bolo calcula el ISF dinámico por TDD, el Autosens local y su
híbrido con los registros y la gráfica del teléfono, divide ratio e ISF por el
resultado y lo explica («Autosens ×0,70 · …» o la causa de ×1); la auditoría
pasa a v4 solo entonces. Desactivado o sin elegir, el bolo es el de antes byte
a byte. Ajustes → Análisis gana la tarjeta «Autosens» con «Calcular ahora», y
tras anotar una dosis el asesor guarda una sugerencia de ISF por tramo y día
que solo «Aceptar» aplica. Reglas candidatas, `usableForTreatment = false`.
Con esto LF-017 queda cubierta.

### Secuencia de capacidades

La secuencia inicial siguiente queda como referencia de dependencias, no como
una lista que deba reiniciarse ni una obligación de dividir cada capacidad:

1. Gobierno: `AGENTS.md`, plan, ADR/risk templates.
2. Toolchain: ADR del motor compartido y esqueleto mínimo compilable.
3. Verificación: `scripts/verify.ps1` y CI.
4. Auditoría: inventario Legacy sin efectos laterales.
5. Contratos: estados de glucosa/perfil/IOB y códigos de bloqueo.
6. Vectores: formato, procedencia y primer conjunto aprobado.
7. Motor: primera regla aprobada con paridad y fail-closed.
8. Android: persistencia mínima; después adaptador Dexcom local.

Cada cambio debe indicar fase, criterio cubierto, pruebas, riesgos y pendientes.

### Prioridad de continuación — 2026-10-12

Estado en `main`: hay recepción Dexcom por permiso con presentación en Inicio y
Bolo (ADR 0023), motor candidato único con cálculo de prueba en Bolo (ADR 0024)
y límites del cálculo en el perfil versionado (ADR 0025). La recepción real se
probó en el Pixel sin Internet antes y después de reiniciar. I-3 demostró la
necesidad de `QUERY_ALL_PACKAGES`, ya añadido; la puerta abre con los cuatro
titulares aprobados. Véase la [evidencia actual](validation/pixel-dexcom-and-calculation-2026-10-12.md),
que sustituye el estado pendiente de las validaciones anteriores. Nada de esto
autoriza tratamiento.
`scripts/verify.ps1 -DeviceTests` pasó con 176 pruebas instrumentadas y 374
unitarias, incluidos los límites del perfil de PR #58.

1. Teléfono: completar el cálculo con perfil real confirmado (P6) y la
   actualización sobre un perfil v2 real existente (P7 de la
   [validación de límites](validation/profile-limits-2026-10-12.md)). Las
   migraciones con archivos sintéticos están cubiertas por la suite. B1 dispone
   de evidencia preliminar, pero sigue sin aprobación del informe; no repetir
   la decisión I-3 ni las pruebas de recepción ya registradas sin cambios que
   lo justifiquen.
2. Sin depender del teléfono: el IOB candidato (ADR 0026), DIA, curva y pico en
   el perfil (ADR 0027) y el historial local de dosis con IOB calculado en Bolo
   (ADR 0028) y fibra/Warsaw (ADR 0029) están hechos, y también el techo de IOB (`max_iob_u`) y el aviso por
   intervalo mínimo entre bolos (ADR 0033). Sigue la entrega dual o
   extendida, y después el enlace MyFitnessPal por sesión en el móvil.
3. Mantener la matriz de `docs/audit/legacy-functional-inventory.md` en cada
   entrega, incluidos MyFitnessPal y los casos de uso del bot.

La validación offline real mantiene Bluetooth activo, Wi-Fi y datos móviles
apagados y sin modo avión (ADR 0023, D1). No se modifican Dexcom, Legacy ni la
app del reloj. La retransmisión del reloj es de contingencia cuando falla Dexcom
y necesita su propio contrato.

## 7. Comandos iniciales para Codex

Ejecutar en PowerShell antes de cada encargo:

```powershell
Set-Location E:\projects\Bolus-ai-next
git fetch --prune origin
git status --short --branch
git log -5 --oneline --decorate
Get-Content -Raw .\AGENTS.md
Get-Content -Raw .\docs\ARCHITECTURE.md
Get-Content -Raw .\docs\EXECUTION_PLAN.md
Get-Content -Raw .\docs\LEGACY_SOURCE_MAP.md
```

Si la tarea necesita información de Legacy, resolver también el SHA remoto con
los comandos de `docs/LEGACY_SOURCE_MAP.md` y anotarlo en el informe/commit.

Si el árbol no está limpio, Codex debe identificar y preservar los cambios
existentes. Si `HEAD` no parte de `origin/main`, debe aclarar la rama/alcance antes
de mezclar trabajo.

Para iniciar una rama cuando proceda:

```powershell
git switch main
git pull --ff-only origin main
git switch -c codex/<capacidad>-<descripcion-corta>
```

No ejecutar `pull`, cambio de rama o rebase sobre cambios locales no entendidos.

## 8. Comandos de verificación y entrega

Antes del commit:

```powershell
Set-Location E:\projects\Bolus-ai-next
if (Test-Path .\scripts\verify.ps1) { & .\scripts\verify.ps1 }
if ($LASTEXITCODE -ne 0) { throw "Verificación fallida" }
git diff --check
git status --short
git diff
```

Después de revisión y aprobación aplicables:

```powershell
git add -- <archivos-del-cambio>
git diff --cached --check
git diff --cached
git commit -m "docs: add executable safety-first implementation plan"
git fetch origin
```

Integrar mediante la protección/revisión configurada para el repositorio. No usar
`push --force` ni saltarse checks. Una vez que el cambio deba estar en `main`,
comprobar el estado publicado:

```powershell
Set-Location E:\projects\Bolus-ai-next
git fetch origin
$delivered = git rev-parse HEAD
git merge-base --is-ancestor $delivered origin/main
if ($LASTEXITCODE -ne 0) { throw "Entrega incompleta: HEAD no está en origin/main" }
$remote = git rev-parse origin/main
Write-Output "Entregado: $delivered"
Write-Output "origin/main: $remote"
git status --short --branch
```

Si CI existe, verificar además que el commit exacto de `origin/main` está verde.
Una ejecución anterior o de otro SHA no sirve como evidencia.

## 9. Definición de terminado

Una fase o cambio no termina por existir localmente. Termina cuando:

- satisface todos sus criterios aplicables y puertas globales;
- no introduce defaults/suposiciones clínicas ni debilita fail-closed;
- Legacy no fue modificado ni recibió escrituras;
- tests y verificaciones aplicables pasan con evidencia del SHA entregado;
- decisiones, riesgos y discrepancias quedan documentados;
- revisión clínica/propietario se obtuvo cuando corresponde;
- el commit está integrado en `origin/main` y la copia local queda limpia.

Si cualquiera de estas condiciones falta, informar “pendiente” o “bloqueado” con
la causa exacta; nunca declarar finalización parcial como completa.
