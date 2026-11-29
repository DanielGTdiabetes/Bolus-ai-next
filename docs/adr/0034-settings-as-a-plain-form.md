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
eso las copias antiguas de los ajustes no hacen falta para la auditoría y se
eliminarán: el almacenamiento conservará solo los ajustes actuales y su estado
de uso. Requiere una migración de la base de datos (hoy los disparadores
impiden borrar versiones) con sus pruebas, y se entrega en un cambio aparte.
Hasta entonces las copias siguen guardándose por dentro y nunca se muestran.

Limitación conocida a resolver en ese cambio: el registro de auditoría guarda
el resultado del IOB y su huella, pero no la curva ni la DIA usadas en texto.
Se añadirán al registro antes de borrar las copias, para que una dosis
anotada siga explicándose sola.

## Lo que no cambia

- No se inventa ningún valor: un campo vacío es «Sin configurar» y bloquea el
  paso del cálculo que lo necesita (AGENTS.md §3).
- «En uso» no es aprobación clínica ni autoridad de tratamiento: el cálculo
  sigue siendo de prueba y con validación pendiente.
- Los registros ya guardados (versiones y confirmaciones) no se reescriben.

## Pruebas

Pruebas de dispositivo del formulario: guardar pone en uso, incompleto se
guarda sin ponerse en uso, descartar devuelve lo guardado, doble pulsación
registra un solo uso, operación en curso tras recreación, lectura no probada y
reintento con la misma identidad, fallo de escritura reintentado, conflicto
con otra escritura y ajuste a pantalla con letra grande en ambos temas. La
revocación sigue probada en la capa de casos de uso.
