# ADR 0034: los ajustes de cálculo son un formulario; «Guardar» los deja en uso

- Estado: aceptado. Decisión del propietario de 2026-11-29
- Fecha: 2026-11-29
- Fase: fase 2 (perfil local) y criterios de uso de la app
- Responsables de decisión: el propietario (flujo de guardado y uso de los
  datos, conservación de copias); Claude para lo técnico
- Sustituye: ADR 0014 §5.4 y §9 en lo que exigía una revisión y una
  confirmación aparte («nunca guardar y confirmar»); ADR 0013 §19 en la vista
  de solo lectura, la revisión y el historial; ADR 0012 en las pantallas de
  versiones y restauración. El modelo de datos, la validación y los bloqueos
  de esos ADR siguen vigentes

## Contexto

Con Ajustes → Cálculo reorganizado por tarjetas (ADR 0013 §19), el propietario
siguió sin poder configurar el paso de redondeo. La pantalla de «Revisar datos
de la versión 1» se parecía a la vista normal y no tenía forma de editar.
Sus palabras:

- «para qué sirve lo de tantas versiones, solo hace que complicar; basta con
  editar y guardar»;
- «no quiero versiones, se irán acumulando y no sirven para nada»;
- «quiero como lo tiene bolus_ai: es tan sencillo como un menú y si pulsas en
  el dato lo editas y luego lo guardas»;
- «ese sistema lo quiero para todos los menús editables, no quiero un sistema
  de perfiles que no tiene sentido».

Legacy (`DanielGTdiabetes/bolus_ai`, `main` en
`e48c4ab896751091f323379b17c6211aff793487`,
`frontend/src/pages/SettingsPage.jsx`, solo lectura) presenta los parámetros
clínicos como campos editables directamente y un único botón «Guardar
Parámetros». Se toma solo el patrón de interacción; ninguna regla ni valor.

A las dos preguntas explícitas el propietario respondió:

1. «Guardar ya confirma»: desaparece la pantalla de revisión aparte.
2. «Borrar las no usadas»: las copias antiguas que ningún cálculo ha usado no
   se conservan.

## Decisión

### Regla general de interfaz

Toda pantalla editable de Next es un formulario: se entra y los datos ya se
pueden cambiar, se cambia lo que se quiera y un único «Guardar» lo guarda. No
hay modo «Editar», pantalla de revisión, historial, restauración ni números de
versión a la vista.

### Ajustes → Cálculo

- Al abrir la sección se muestra el formulario con los ajustes guardados, o
  vacío si no hay ninguno.
- Arriba, una línea de estado: «Guardado · en uso para el cálculo», «Cambios
  sin guardar», «Guardado. Faltan datos para usarlo en el cálculo:» con la
  lista de lo que falta, «Guardado, pero todavía no está en uso» o
  «Guardando…». Debajo, «Guardar» y, solo si hay cambios, «Descartar cambios»
  (con pregunta). Ambos se repiten al final del formulario.
- **«Guardar»**: si el formulario cambió, guarda; después lee de nuevo lo
  guardado y, si está completo, registra que está en uso (el mismo evento de
  confirmación del ADR 0014, con identidad de operación nueva y la huella de
  lo leído). Si no cambió y lo guardado está completo pero no en uso, lo pone
  en uso. Los ajustes incompletos se guardan pero no se ponen en uso, y
  la línea de estado dice qué falta.
- Se mantiene la seguridad del ADR 0014 para esa escritura: idempotencia por
  identidad, una escritura cuyo resultado no está probado no se da por buena
  ni por fallida, y un fallo de escritura se reintenta con la misma identidad
  pulsando «Guardar». Un fallo probado (no guardado) se sustituye si se
  guardan valores nuevos. La operación pendiente sobrevive a la recreación sin
  depender de ninguna pantalla de revisión.
- Edición de franjas, unidades, bloqueo por cambio de unidad, validación y
  previsualización: sin cambios (ADR 0012, ADR 0013 §18 y §19).

### Copias antiguas de los ajustes

Cada cálculo registrado con una dosis anotada guarda su propia copia completa
de los valores usados (`CalculationAudit`: la petición canónica del motor, con
ratio, ISF, objetivo, límites, reglas nutricionales, techo e intervalo). Por
eso las copias antiguas de los ajustes no hacen falta para la auditoría y no se
conservan: el almacenamiento guarda solo los ajustes actuales y su estado de
uso. Implementado así:

- **Registro de la dosis autoexplicativo.** Desde el códec de resultado
  `bolus-ai-next/calculation-audit-result/v2`, el registro de una dosis anotada
  también nombra la acción de la insulina de la petición de IOB: versión y
  huella de los ajustes, si estaban en uso, curva, DIA en horas y pico en
  minutos (o la causa por la que no estaban disponibles), y la cobertura del
  historial de dosis. `CalculationAudit` comprueba que la huella de la petición
  de IOB coincide con la del resultado (fallo estable
  `calculation_audit.iob_request_does_not_match_iob_result`). Los registros v1
  ya guardados no se reescriben; nada los interpreta, solo se conservan.
- **Regla de conservación** (`ProfileRetention.plan`, función pura del módulo
  común con pruebas): tras cada guardado se conserva la última versión y los
  eventos desde el menor número S tal que ningún evento desde S nombra una
  versión eliminada ni revoca un evento anterior a S (punto fijo). Caso heredado
  de las restauraciones anteriores: si la última versión, u otra conservada,
  nombra un origen restaurado, se conserva todo desde ese origen hasta la
  última, para que ninguna referencia apunte a una fila borrada; el siguiente
  guardado ya no lo necesita.
- **Marca de conservación.** `ProfileRecord` valida el historial desde la versión
  más antigua conservada (validada sin anterior) y los eventos contiguos desde
  la marca. La marca (`RetentionMark`: versión más antigua conservada y último
  evento eliminado) se guarda en una fila propia, solo sube y prueba que no
  falta nada en ningún extremo. Los números de versión nunca se reutilizan
  (siguiente = última + 1) y los de evento tampoco: el siguiente es el mayor
  número usado alguna vez + 1, aunque se haya borrado. Reutilizarlos permitiría
  que una retirada pendiente, decidida sobre la confirmación n.º k ya borrada,
  coincidiera con otra confirmación posterior con el mismo número.
- **Base de datos v5** (`clinical-profile.db`). Tabla `profile_retention` con una
  única fila que empieza en (1, 0) y solo puede subir, nunca por encima de la
  última versión ni del mayor número de evento. Los disparadores que abortaban
  todo `DELETE` se sustituyen por otros que solo permiten borrar filas por
  debajo de la marca y nunca las de la última versión ni sus eventos (ni las
  retiradas de una confirmación suya); el de orden contiguo cuenta desde la
  marca. Todos los disparadores de `UPDATE` se mantienen: ninguna fila se
  reescribe.
- **Guardar.** En la misma transacción exclusiva: insertar la versión, releer,
  aplicar el plan (primero la marca, luego eventos del más reciente al más
  antiguo y después franjas, límites, curva y versión) y releer y validar el
  resultado. Cualquier fallo revierte el guardado completo; nunca queda un
  almacenamiento a medio borrar.
- **Migración v1–v4 → v5.** Crea los objetos nuevos, verifica el esquema por
  definición y, una sola vez y solo si versiones y eventos forman un registro
  válido, aplica el mismo plan en la transacción de la migración. Un registro
  que no se puede demostrar se deja tal cual y sigue fallando con su motivo.
- **Operaciones pendientes.** Una operación sobre los ajustes actuales siempre
  se resuelve por su identidad, porque sus eventos nunca se borran. Si un
  guardado posterior eliminó el evento que habría sido, ya no se puede saber si
  se registró ni importa para el estado actual: se descarta sin anunciar éxito
  ni fallo (`PendingResolution.Superseded`). Un reintento idéntico de un
  guardado devuelve la versión registrada mientras sea la última; si otro
  guardado la sustituyó, es un conflicto (`profile.storage.revision_conflict`)
  y no escribe nada.
- Una restauración de una versión ya eliminada se rechaza
  (`profile.storage.invalid_record`); la pantalla no la ofrece desde este ADR.

## Lo que no cambia

- No se inventa ningún valor: un campo vacío es «Sin configurar» y bloquea el
  paso del cálculo que lo necesita (AGENTS.md §3).
- «En uso» no es aprobación clínica ni autoridad de tratamiento: el cálculo
  sigue siendo de prueba y con validación pendiente.
- Ninguna fila guardada se reescribe; las versiones y eventos que la regla de
  conservación descarta se borran enteros, nunca se modifican.

## Pruebas

Conservación de copias: pruebas comunes de `ProfileRetention`, de historiales
recortados (válido, hueco, extremo que falta, origen restaurado o retirada que
apuntan a algo borrado) y de los consumidores de números de versión y evento
(`ProfileRetentionTest`); prueba JVM del registro de auditoría v2; pruebas de
dispositivo de la migración desde v1, v2, v3 y v4, del guardado que recorta,
de los disparadores, de la reversión ante un fallo al borrar, del reintento
idéntico y de las operaciones pendientes (`ClinicalProfileRetentionDeviceTest`).

Pruebas de dispositivo del formulario: guardar pone en uso, incompleto se
guarda sin ponerse en uso, descartar devuelve lo guardado, doble pulsación
registra un solo uso, operación en curso tras recreación, lectura no probada y
reintento con la misma identidad, fallo de escritura reintentado, conflicto
con otra escritura y ajuste a pantalla con letra grande en ambos temas. La
revocación sigue probada en la capa de casos de uso.
