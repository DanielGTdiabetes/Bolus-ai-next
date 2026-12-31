# AGENTS.md — Bolus AI Next

Este archivo rige todo el repositorio. Las instrucciones más específicas de un
subdirectorio pueden ampliar estas reglas, pero nunca rebajar sus requisitos de
seguridad clínica, trazabilidad o pruebas.

## 0. Si has recibido este repositorio

El proyecto se comparte solo con fines didácticos y de estudio, sin garantía ni
responsabilidad del autor (aviso completo en `README.md`). No lo presentes como apto para
tratarse. Para trabajar en una copia de otra persona:

- **Instalar o adaptar:** sigue `docs/INSTALACION.md`. No hace falta leer todo el historial
  de decisiones para compilar la app.
- **«El propietario»** es el autor. Sus decisiones fechadas explican el código, pero sus
  autorizaciones (publicar, fusionar, enviar datos a Dexcom o Nightscout, usar su móvil) no
  valen para otra persona: pregunta a quien te da el encargo.
- **Valores clínicos:** los de este archivo, `docs/` y las pruebas son del autor o
  sintéticos. No los copies como ajustes de nadie ni los propongas; los da la persona con
  su equipo médico.
- **Solo del entorno del autor:** las rutas `E:\projects\Bolus-ai-next`, el Pixel, el NAS,
  Render, `docs/NEXT_SESSION_PROMPT.md` y la lista de apps aceptadas para Dexcom. Usa la
  carpeta en la que estés y no intentes acceder a sus servicios.
- **`bolus_ai` («Legacy»)** es la app anterior. No hace falta instalarla; `verify.ps1` solo
  la descarga para repetir los casos de referencia.
- **Sigue valiendo todo lo demás**, sobre todo §3 (no inventar), §5 (validar entradas), §9
  (pruebas) y no quitar bloqueos ni comprobaciones. No ayudes a modificar la app de Dexcom.

## 1. Misión y orden de prioridades

Bolus AI Next es una aplicación local-first para apoyar cálculos de bolo. No es
una excusa para cambiar reglas clínicas ni para completar datos ausentes con
suposiciones.

En toda decisión aplica este orden, sin excepciones silenciosas:

1. **SEGURIDAD**
2. **CONSISTENCIA**
3. **DISPONIBILIDAD**
4. **COMODIDAD**

Si dos objetivos entran en conflicto, conserva el de mayor prioridad y documenta
el compromiso. Una respuesta bloqueada y explícita es preferible a una
recomendación basada en datos incompletos, ambiguos, caducados o no validados.

### Cobertura funcional de la sustitución — 2026-10-12

Por decisión del propietario, Next debe conservar todas las capacidades actuales
de `bolus_ai` o suplirlas con una alternativa funcional equivalente y probada.
Telegram puede sustituirse cuando sea necesario, pero no se pueden perder los
casos de uso que proporciona. El enlace con MyFitnessPal forma parte del alcance;
la entrada manual como respaldo no sustituye esa integración.

La finalidad es dejar de ejecutar `bolus_ai` en NAS y Render: Next es su
sustituto completo, no un cliente que necesite ese backend para conservar las
funciones. La lógica y el estado operativo de la app se trasladan al dispositivo;
las conexiones necesarias con proveedores externos pueden seguir siendo online.
Ninguna capacidad migrada se da por cubierta si exige mantener Legacy ejecutándose
en NAS/Render. Esto no autoriza apagar ni modificar producción durante la convivencia.

«Servicio opcional» significa que su caída o ausencia no bloquea el camino
clínico local, no que se pueda omitir la funcionalidad de la sustitución final.
Mantener la cobertura en el inventario funcional existente: fuente/SHA, caso de
uso, alternativa Next, estado y prueba. Comprobar flujos completos, incluidos
los usos remotos del bot que se identifiquen; una pantalla o aviso local no
demuestra por sí solo equivalencia. No declarar Next sustituto completo mientras
queden capacidades sin cubrir. Una pérdida funcional requiere decisión explícita
del propietario; esta instrucción no la autoriza ni aprueba reglas clínicas.
Actualizar la cobertura al implementar cada capacidad, sin frenar entregas
independientes para repetir una auditoría completa.

## 2. Límite absoluto con Bolus AI Legacy

- `DanielGTdiabetes/bolus_ai` y sus despliegues son producción durante la
  convivencia.
- El GitHub `https://github.com/DanielGTdiabetes/bolus_ai` es la fuente técnica
  primaria para conocer Legacy. Antes de extraer una conclusión, resolver y
  registrar el SHA exacto de `main`; no basarse solo en una copia local que pueda
  estar desactualizada.
- Este repositorio puede **leer y auditar** Legacy como referencia cuando el
  propietario facilite acceso, pero no debe modificar su código, datos,
  configuración, secretos, infraestructura, despliegues ni comportamiento.
- Consultar primero el mapa reproducible de `docs/LEGACY_SOURCE_MAP.md`. Ampliarlo
  cuando aparezca una fuente relevante, indicando ruta, símbolo/contrato, SHA y
  qué afirmación sustenta.
- Código, tests, commits, issues y documentación de Legacy son **evidencia de lo
  que existe**, no aprobación clínica automática. Si discrepan, conservar la
  discrepancia y resolverla; no elegir silenciosamente la variante más cómoda.
- Legacy contiene implementaciones y fallbacks históricos que pueden divergir.
  No copiar módulos completos ni portar literales clínicos por semejanza. Extraer
  contratos y vectores saneados, y reimplementar solo reglas trazadas y aprobadas
  en el motor único de Next.
- No ejecutar contra Legacy migraciones, escrituras, pruebas destructivas,
  tratamientos simulados ni llamadas con efectos laterales.
- Cualquier modificación de Legacy exige una petición explícita del propietario,
  alcance separado, copia de seguridad y plan de reversión.
- No copiar secretos, tokens, datos personales o historiales clínicos reales a
  este repositorio, fixtures, logs, incidencias o commits.
- Durante el modo sombra, Legacy conserva la autoridad de tratamiento y Next no
  registra, sincroniza ni dispara tratamientos reales.

## 3. Regla clínica fundamental: no inventar

Nunca introducir un valor clínico por defecto, un fallback clínico ni una
suposición implícita. Esto incluye, sin limitarse a:

- ratio de hidratos;
- ISF/CF;
- objetivo o rango objetivo;
- DIA, curva de acción o parámetros de insulina;
- IOB, incluida la suposición `IOB = 0`;
- unidades, zona horaria o interpretación de timestamps;
- vigencia máxima de glucosa o perfil;
- límites, dosis máximas, incrementos o reglas de redondeo;
- reglas de fibra, grasa/proteína, Warsaw u otras reglas nutricionales;
- tratamiento de tendencias, predicciones o glucosa futura.

Cada regla o parámetro clínico debe tener procedencia documentada y estado de
validación. Puede proceder de un perfil introducido y confirmado por el usuario,
de una regla observada y aprobada de Legacy o de una decisión clínica explícita;
nunca de la intuición del agente.

Si falta una definición necesaria:

1. modelar el dato como ausente/desconocido, no como cero;
2. bloquear la recomendación afectada (fail closed);
3. devolver un motivo estable y comprensible;
4. crear una decisión pendiente o pedir confirmación al propietario;
5. añadir una prueba que preserve ese bloqueo.

Las constantes técnicas no clínicas (por ejemplo, tamaño de página de una lista)
deben distinguirse claramente de parámetros clínicos.

### Autorización de desarrollo y pruebas — 2026-10-12

El propietario autoriza implementar y ejecutar lecturas reales y cálculos de
prueba durante el desarrollo de Next, sin esperar a terminar toda la app ni a
aprobar su uso terapéutico. Se pueden implementar reglas observadas y trazadas
como candidatas de prueba, conservando versión, procedencia y validación pendiente.
Esta autorización prevalece sobre puertas anteriores que impidan desarrollar
o simular únicamente por faltar aprobación para tratamiento. No repetir esa
consulta en cada paso ni imponer el cierre de Dexcom antes de desarrollar el motor.

Los resultados de prueba se identifican como no utilizables para tratamiento en
los datos (resultado del motor, registro de auditoría, códigos estables) y en la
documentación; las lecturas reales conservan sus estados y limitaciones, sin
convertirlas en entradas clínicamente validadas. No inventar fórmulas, datos, IOB, umbrales ni
defaults; una ausencia bloquea solo el cálculo o componente que la necesita.
Usar el motor único, pruebas proporcionales y datos minimizados. No registrar ni
sincronizar tratamientos reales, modificar productores o Legacy, ni conceder
autoridad clínica a Next. Esa promoción requiere validación final y autorización.

### Avisos de política en la interfaz — 2026-11-28

Decisión del propietario: Next es una app privada y sus pantallas no repiten
avisos de política de validación («no aprobada para uso», «vigencia sin política
aprobada», «no utilizar para tratamiento», «cálculo todavía bloqueado» y
similares). La decisión solo cambia la presentación:

- no cambia bloqueos fail-closed, códigos estables, lo que se persiste ni el motor;
- se muestra siempre la causa real de un dato ausente, retenido o bloqueado y la
  antigüedad de una lectura; nunca un dato antiguo sin su antigüedad;
- Diagnóstico y los detalles técnicos plegados pueden conservar sus líneas;
- no concede autoridad de tratamiento ni aprueba reglas clínicas: eso sigue
  exigiendo validación final y autorización.

Las reglas de este archivo y de los ADR que pedían esos textos en pantalla
(§7, ADR 0014 §9.1, ADR 0023 B1 y C5, ADR 0024 §4) se leen con esta decisión.

### Uso en paralelo sin bloqueos de pantalla — 2026-12-03

Decisión del propietario: usa Next y `bolus_ai` a la vez para comparar
resultados y funciones, y pide ir quitando los bloqueos de las pantallas («ves
desactivando todos los bloqueos; la intención es ir utilizando las dos en
paralelo para comparar resultados y funciones»). En consecuencia:

- Bolo no muestra el aviso «Cálculo bloqueado» ni botones desactivados de
  «Calcular» y «Confirmar»; el cálculo del motor único es «Cálculo del bolo».
  Una función que aún no existe lo dice como causa real, sin botón bloqueado.
- No cambian los bloqueos fail-closed por datos ausentes, caducados o
  inválidos, los códigos estables, lo que se persiste ni el motor
  (`usableForTreatment` sigue en `false` y las reglas, candidatas).
- Durante la comparación `bolus_ai` conserva la autoridad de tratamiento y es
  el único que escribe en Dexcom y Nightscout. Next sigue sin emitir ni
  sincronizar nada; anotar una dosis o una comida en Next es una nota local.
- La promoción de Next a autoridad (y el relevo de la escritura externa) sigue
  exigiendo la autorización expresa del propietario; esta decisión no la da.
  El relevo de la escritura externa lo autoriza «Relevo de la escritura
  externa — 2026-12-06», más abajo; la autoridad de tratamiento, no.

### Campos en blanco y cálculo sin glucosa — 2026-12-04

Decisión del propietario (ADR 0039), para que Next calcule como `bolus_ai` en
el uso en paralelo:

- en el formulario manual de Bolo, hidratos, fibra, grasa y proteína en blanco
  cuentan como `0`; un valor no numérico sigue bloqueando y una comida elegida
  conserva como desconocido lo que no tenga anotado;
- sin glucosa utilizable no se calcula corrección, la comida se dosifica y el
  resultado lleva un aviso visible de que no se ha comprobado la glucosa;
- el IOB desconocido bloquea, nunca `0` (lo del historial insuficiente lo
  cambia la decisión siguiente).

Son, con la decisión siguiente, las únicas excepciones a «ausente no es cero»
de esta sección y de §5; no se extienden por analogía a otros datos.

### Registro recién empezado — 2026-12-04

Decisión del propietario (ADR 0055), tras probar en el Pixel («es una regla
ilógica», «no hace falta ni que avise», «quiero que funcione ya
completamente»): un registro de dosis o de comidas que lleva abierto menos que
su ventana (acción de la insulina, 4 horas de hidratos) ya no bloquea. El IOB
y el COB se calculan con lo que haya anotado, como en `bolus_ai`, sin aviso en
pantalla; el resultado y la auditoría conservan el código
`iob.history.shorter_than_action` o `cob.history.shorter_than_window`.

- Sigue bloqueando un registro sin empezar, sin leer, ilegible o incoherente,
  y una acción de la insulina ausente o inválida: nunca `0`.
- §5, «bloquear si no se puede demostrar que el historial requerido es
  suficiente», se lee con esta decisión para la ventana de cobertura.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Ajustes como formulario — 2026-11-29

Decisión del propietario (ADR 0034): toda pantalla editable de Next es un
formulario como el de bolus_ai: se toca el dato, se cambia y un único
«Guardar» lo guarda. En Ajustes → Cálculo, «Guardar» además deja en uso los
ajustes completos; no hay revisión ni confirmación aparte, ni versiones,
historial o restauración a la vista. Las copias antiguas de los ajustes que
ningún cálculo usa no se conservan: cada cálculo registrado guarda su propia
copia de los valores. La decisión no cambia la validación, los bloqueos
fail-closed ni la ausencia de valores por defecto, y no concede autoridad
clínica. §5 («cambios de perfil como nuevas versiones») se cumple por dentro:
cada guardado es una versión nueva con número nunca reutilizado, pero solo se
conserva la actual con su estado de uso (base de datos v5, ADR 0034); nunca se
muestra. Lo mismo rige para Mis platos y Comidas: se toca la tarjeta, se edita
y «Guardar» guarda; sin historial, restauración ni números de revisión, y solo
se conserva la revisión actual de cada comida y la elegida para Bolo mientras
lo esté (`meal-drafts.db` v4, ADR 0034, «Comidas»).

### Autosens — 2026-12-05

Decisión del propietario (ADR 0071 a 0074): «lo que quiero es que quede
completo todo, nada de parcial». Con el interruptor de Ajustes → Cálculo
activado, Bolo aplica el ratio híbrido de Autosens (ISF dinámico por TDD y
Autosens local) a ratio e ISF, como `bolus_ai`. Sobre los límites: «utiliza
como punto de partida los que ya tiene bolus_ai que son los ya probados»; el
formulario propone al activar Autosens los que él usa allí (0,7, 1,2 y
180 min, ADR 0072) y solo se guardan con «Guardar». Es la única excepción a
«no inventar» de esta decisión; la dosis diaria habitual no se propone.

- Desactivado o sin elegir, el bolo, su huella y su auditoría (v3) son los de
  antes, byte a byte; nunca se activa por defecto.
- Las reglas son candidatas (`usableForTreatment = false`); Next sigue sin
  autoridad de tratamiento.
- Lo que falta (lecturas, registros, ISF, pico de la insulina) deja el
  componente afectado sin ajuste con su causa; nunca un ratio inventado.
- Solo «Aceptar» de una sugerencia de ISF escribe en Ajustes (ADR 0073).
- `AutosensInputs.kt` es el único caso de uso que lee el registro de basal
  (excepción al ADR 0046, ADR 0074 §1).

### Textos sin nombres propios del proyecto — 2026-12-06

Decisión del propietario (ADR 0078): «debe de desaparecer toda referencia a
bolus_ai; si la app la utilizara otra persona no se sabe de qué le estás
hablando». Ningún texto de la app (pantallas, ayudas, avisos, notificaciones)
nombra `bolus_ai`, «Legacy» ni «Hermes»: dice qué hace Next, no a qué se
parece. `verify.ps1` lo comprueba.

- Solo cambia la presentación: código, comentarios, documentación, trazabilidad
  (SHA de origen, que en pantalla va como «ref.») y lo que se persiste no cambian.
- Se conserva el dato que el texto daba: «se guarda solo en este móvil y no se
  sincroniza con ninguna otra app» sigue diciéndose donde se decía.
- Diagnóstico enseña como dato el origen que declara el archivo de siembra
  importado; no es un texto de la app.
- No cambia quién tiene la autoridad de tratamiento ni quién escribe en Dexcom
  y Nightscout durante el uso en paralelo.

### Modo enfermo y modo alcohol — 2026-12-06

Decisión del propietario (ADR 0079): «propon segun informacion que encuentres
de datos fiables como deberian de actuar de vrrdad esos modos y lo
implemnetas». Como `bolus_ai` no cambia ninguna dosis en esos modos, sus
reglas vienen de guías publicadas citadas en el ADR (DAFNE, TREND-UK, NHS
Scotland, Leeds, HSE): suplemento del 10 o 20 % de la dosis diaria en lugar de
la corrección según cetonas y glucosa, y corrección positiva retenida 24 h con
alcohol.

- Cetonas en blanco son «sin medir», nunca `0`; una dosis diaria, unas
  cetonas, un último suplemento o una tienda de modos desconocidos bloquean
  con su causa.
- Desactivados, el bolo, su huella y su auditoría son los de antes, byte a
  byte; nunca se activan por defecto.
- Las reglas son candidatas (`usableForTreatment = false`); los consejos son
  solo texto y Next sigue sin autoridad de tratamiento.

### Auditoría de seguridad del cálculo — 2026-12-06

Decisiones del propietario (ADR 0082) tras la auditoría del motor («se busca
la máxima seguridad con el cálculo»):

- la glucosa escrita a mano vale 10 minutos, «como Dexcom»; después cuenta
  como caducada y su antigüedad se ve siempre. Una glucosa escrita que no es
  un número bloquea: no es la ausencia del ADR 0039;
- anotar la dosis vacía el formulario de Bolo: nada escrito sobrevive al bolo;
- el suplemento por cetonas espera 2 h desde cualquier insulina rápida
  anotada; un último bolo desconocido lo retiene, nunca se supone;
- las partes de un reparto suman siempre el total (divergencia declarada de
  `bolus_ai` bajo el bolo máximo);
- la basal de un día es la suma de sus dosis, y una dosis con fecha posterior
  a ahora deja la dosis diaria sin calcular.

No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Confirmación de valores poco plausibles e IOB de respaldo — 2026-12-06

Decisiones del propietario (ADR 0088), «Glucosa y dosis» y «Solo como
respaldo»:

- Bolo pregunta, sin bloquear, por una glucosa escrita fuera de 40–400 mg/dL
  (el intervalo del Dexcom G7) antes de enseñar el resultado, y por un total
  de más de 12 U (la cifra con la que pregunta `bolus_ai`) antes de poder
  anotarlo: «Sí, es correcto» o «Corregir». La respuesta vale para ese
  resultado; un cambio o un recálculo pregunta otra vez. Para hidratos e IOB
  no hay cifra: no se pregunta ni se inventa umbral;
- el IOB es siempre el del registro de dosis cuando este lo calcula; solo si
  no puede (sin empezar, sin leer, ilegible, incoherente, acción de la
  insulina ausente o inválida) Bolo dice la causa y ofrece escribirlo. En
  blanco sigue desconocido y bloquea; un número escrito, también 0, queda
  marcado (`iob.typed_fallback`). Un registro recién empezado calcula;
- lo confirmado y el IOB escrito van con su código al resultado y a la
  auditoría; sin ellos, petición, huella y registro son los de antes, byte a
  byte.

No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Bolo dual automático por grasa y proteína — 2026-12-06

Decisión del propietario (ADR 0089, modifica el punto 2 del ADR 0056): «pedí
que por defecto siempre estuviera el bolo simple, porque estaba siempre el dual
[…] y eso era correcto porque lo tenía en modo automático y no en simple»; a
«¿Vuelvo a preseleccionar el dual automáticamente con 15 g de grasa o 20 g de
proteína, salvo con la estrategia en simple?»: «Sí, pero voy a subir los
valores para que se activen a valores más altos».

- Con la estrategia Warsaw «Automática» e hidratos > 0, Bolo empieza con «Bolo
  dual» si la grasa o la proteína conocidas llegan a la cantidad guardada en
  Ajustes → Cálculo; con «Factor simple» o sin elegir, nunca. «Bolo dual por
  defecto» = 1 sigue preseleccionándolo siempre, y la elección de la persona
  gana y sobrevive al repintado.
- Las cantidades son ajustes del perfil (esquema de contenido 10) sin valor en
  el código; el formulario propone al marcar la casilla los 15 g y 20 g de
  `bolus_ai` y solo se guardan con «Guardar». Vacía, una cantidad no activa
  nada; solo se valida que sea mayor que 0.
- Una grasa o proteína desconocida no activa nada ni bloquea. Solo cambia la
  preselección: total, Warsaw, motor, huella y auditoría son los de antes.

No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Recordatorio de bolo olvidado — 2026-12-06

Decisión del propietario (ADR 0086): «30 min, desde 15 g». Una comida anotada
de 15 g de hidratos o más sin dosis anotada da una notificación local 30
minutos después de comer. Son las dos únicas cifras de la capacidad; no se
añaden ventanas, márgenes ni caducidades.

- El aviso es solo texto: dice la comida y su hora y pide comprobar si la
  insulina ya se puso; nunca propone, calcula ni pide una dosis.
- «Sin dosis anotada» exige que el registro de dosis se pueda leer y cubra la
  hora de la comida; si no, no avisa. Unos hidratos ilegibles no avisan y no
  cuentan como `0`.
- Una vez por comida, también corregida. El prebolo anotado aparte y antes de
  la comida no se tiene en cuenta (límite declarado en el aviso).
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Avisos de seguridad en Bolo — 2026-12-06

Decisiones del propietario (ADR 0087), con fuentes publicadas: aviso de
glucosa bajando rápido desde 2 mg/dL por minuto («una flecha o más», guía del
Dexcom G7), con la pendiente de los avisos de glucosa; y, cuando Bolo se para
por glucosa baja, la guía de la regla del 15 (15 g y volver a medir en
15 minutos; bajo 54 mg/dL, ayuda o glucagón; ADA 2026 §6, SEEN 2020).

- Solo avisos: la dosis, su huella y su auditoría no cambian y nada bloquea el
  botón; las reglas son candidatas (`usableForTreatment = false`).
- Sin lecturas suficientes, vigentes, sin huecos ni duplicadas, el aviso dice
  «sin comprobar» y su causa; nunca «sin bajada» por defecto.
- El aviso de hipoglucemia prevista tras la dosis (menos de 70 o 54 mg/dL en
  30 minutos) está parado: ningún pronóstico del motor cuenta la dosis y no se
  inventa una fórmula para ello.

### Bolo máximo en el paso — 2026-12-06

Decisión del propietario (ADR 0085), «Bajar al múltiplo y validar»:

- un total recortado por el bolo máximo baja al mayor múltiplo del paso de
  redondeo que no lo supera (máximo 7,3 U con paso 0,5 U → 7,0 U); nunca
  sube. Divergencia declarada de `bolus_ai`, que deja el máximo tal cual;
- Ajustes → Cálculo no guarda un bolo máximo que no sea múltiplo del paso y
  dice la causa en el campo; uno ya guardado no bloquea: el motor baja al
  múltiplo y lo deja en los hechos del paso;
- el redondeo sigue al paso más cercano, como `bolus_ai`, y las partes de un
  reparto siguen sumando el total.

No cambia la ausencia de valores por defecto ni la regla de fibra, y no
concede autoridad de tratamiento.

### Flecha de tendencia y redondeo según la flecha — 2026-12-06

Decisión del propietario (ADR 0090, modifica el B5 del ADR 0023): «La flecha
de tendencia creo que nos hemos olvidado de ella??»; «Debe de verse en
pantalla y sí que debería de tener impacto, en bolus ai lo que hacíamos era
cambiar el redondeo»; «si la flecha iba hacia abajo redondeo negativo, si
subía redondeo hacia arriba» y «además que se muestre en la pantalla en el
valor de la glucosa».

- Inicio, Bolo y el widget muestran la flecha tras el valor de una lectura
  actual (↑↑ ↑ ↗ → ↘ ↓ ↓↓), dicha en palabras al lector de pantalla; sin
  dirección o caducada, ninguna flecha.
- Con «Redondeo según la flecha» marcado en Ajustes → Cálculo, la parte de
  ahora se redondea hacia abajo con la flecha bajando y hacia arriba subiendo,
  salvo por debajo de 100 mg/dL, si el cambio no pasa del «Cambio máximo por
  la flecha»; plana, sin flecha, con glucosa a mano, caducada o en mmol/L, o
  en modo alcohol, al más cercano con su causa. Es la regla de `bolus_ai`
  («Techne»), con las diferencias declaradas en el ADR.
- Nunca activa por defecto; el formulario propone 0,5 U al marcarla y solo se
  guarda con «Guardar». Desmarcada o sin elegir, el bolo, su huella y su
  auditoría son los de antes, byte a byte. Ningún texto la llama «Techne».
- La regla es candidata (`usableForTreatment = false`); no concede autoridad
  de tratamiento.

### Relevo de la escritura externa — 2026-12-06

Decisión del propietario (ADR 0092): «Voy a proceder a parar el contenedor del
NAS de bolus_ai y parar el servicio de Render. Procede a hacer la conexión con
Nightscout y la escritura en Dexcom para sustituir a bolus_ai.» y «Recuerda que
la basal también se escribe en Dexcom, puedes comprobar bolus_ai cómo lo hace,
paro los contenedores cuando me avises.» Autoriza el relevo de la escritura
externa de §7 y de «Uso en paralelo sin bloqueos de pantalla»:

- Next envía a Dexcom (insulina rápida, insulina lenta e hidratos) y a
  Nightscout (bolos y comidas, y la glucosa de Dexcom) lo anotado en sus
  registros, con los contratos de `bolus_ai` y las divergencias del ADR.
- Cada interruptor nace apagado, también tras restaurar una copia; al
  encenderlo y guardar se guarda el instante y solo lo anotado desde entonces
  se envía solo. Lo anterior se envía a mano, anotación por anotación, con la
  misma clave y las mismas reglas («¿se puede hacer la prueba con la comida de
  hoy…?»). Nunca dos escritores a la vez: el propietario para `bolus_ai` antes
  de encender.
- Los envíos se derivan de los registros en una cola local con clave estable;
  un reintento no duplica, un fallo dice su causa y nada bloquea el camino
  local ni el cálculo.
- No aprueba reglas clínicas ni concede autoridad de tratamiento: el motor no
  cambia y `usableForTreatment` sigue en `false`.

### Basal y glucosa al levantarme con un «Guardar» — 2026-12-12

Decisión tomada con el informe del propietario (ADR 0104): «En bolus_ai esto
se hacía con una sola opción, él directamente al aceptar la insulina añadía la
glucosa» y «¿puedo indicarle la hora y ella añadirá el valor de mi glucosa de
ese momento?».

- «Anotar basal» lleva la casilla «Anotar también la glucosa al levantarme»:
  marcada, su único «Guardar» anota la dosis y la lectura Dexcom de la hora de
  la dosis. Nace sin marcar y recuerda cómo se dejó. Un día que ya tiene
  glucosa al levantarse no recibe otra desde la dosis.
- En «Glucosa al levantarme», cambiar la hora trae la lectura Dexcom de esa
  hora; un valor escrito por la persona no se sustituye.
- «La lectura de una hora» es la última guardada hasta ese minuto en el mismo
  día local, siempre con su hora y su antigüedad a la vista. No hay cifra de
  cercanía y no se inventa; sin lectura, o sin poder leer Dexcom, no se anota
  nada y se dice la causa.
- No cambia el motor ni la regla de «Impacto cambios»; no concede autoridad de
  tratamiento.

### Añadido a una comida — 2026-12-12

Decisión del propietario (ADR 0107): a «¿Quieres que añada a Next ese "añadir
hidratos a la comida" que calcule solo el extra, sin corrección?», «Sí,
añádelo»; y «un recálculo, que pueda venir también del escáner o de
myfitnesspal o manualmente como lo hace ahora el bolo».

- La tarjeta de la comida de Bolo lleva «Comida completa» / «Añadido a una
  comida». Nunca se preselecciona; vale con hidratos a mano o de la comida
  elegida, y se vacía con el formulario al anotar la dosis.
- Declarado, lo indicado se dosifica como siempre y una corrección positiva no
  se suma; la corrección negativa y la parada por glucosa baja siguen, y el
  redondeo es al paso más cercano. El cálculo no lee ningún límite de minutos.
- Con una dosis anotada en los últimos 90 minutos (cifra del propietario:
  «90 minutos», para cubrir una comida con su postre), Bolo sugiere marcarlo;
  nunca lo marca solo y esa cifra no entra en ningún cálculo.
- Sin declarar, la petición, la huella y la auditoría son las de antes, byte a
  byte. La regla es candidata (`usableForTreatment = false`).
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Comidas en espera, resultado en su pantalla y glucosa al levantarme — 2026-12-17

Decisiones del propietario (ADR 0108 y 0109): «no debería pasar que se
perdiera» (la comida de MyFitnessPal); «quedaría mejor que fuera un cambio de
pantalla, al calcular […] siempre que pueda volver atrás»; y la glucosa al
levantarme no se sustituye sin preguntar.

- Bolo ofrece las comidas de MyFitnessPal de hoy que aún no tienen bolo, con o
  sin su notificación; nunca elige ni calcula ninguna sola.
- Con un resultado, Bolo enseña solo el resultado: datos usados, total, avisos,
  botón de anotar y mapa. «Atrás», «Cambiar datos» y la pestaña Bolo vuelven al
  formulario con lo escrito y descartan el resultado.
- «Guardar» en «Glucosa al levantarme» pregunta antes de sustituir la de un día
  que ya tiene una.
- No cambian el motor, los bloqueos ni los registros; no concede autoridad de
  tratamiento.

### Segunda dosis y botones de los avisos — 2026-12-06

Decisión tomada con el informe del propietario (ADR 0091): «no es correcto
que vuelva a calcular un bolo como si lo hiciera de inicio […] si no
eliminamos el botón».

- La tarjeta de la segunda dosis no ofrece «Recalcular»: cantidad editable,
  «Poner X U ahora» y «Cancelar». No se calcula de nuevo la segunda parte: no
  hay regla aprobada para ello.
- El aviso de la segunda dosis se comprueba con la alarma, con cada lectura de
  Dexcom y al abrir Next, y se muestra una sola vez por plan; sin permisos
  nuevos ni alarmas exactas.
- Un botón pulsado en un aviso lo quita en el acto, aunque guardar la
  respuesta falle (que se anota en el registro técnico); Compañero no ofrece
  «Entendido» para un episodio ya entendido.
- No cambian umbrales, episodios, reparto del dual ni el motor; no concede
  autoridad de tratamiento.

### Curva de absorción según la comida — 2026-12-07

Decisión del propietario (ADR 0095): a «¿La implemento así: interruptor
apagado por defecto y en recta solo la comida a la que le falten datos?»,
«Ok». Con «Curva de absorción según la comida» marcado en Ajustes → Cálculo,
el COB de Inicio y las gráficas de hidratos siguen la variante `carbcurves` de
`bolus_ai` (fibra, grasa y proteína de cada comida; de 2 a 6 h).

- Desmarcado o sin elegir, el COB, su huella y la gráfica son los de antes,
  byte a byte; nunca se activa por defecto.
- Una comida con la fibra, la grasa o la proteína sin anotar va en la recta de
  4 h, sola: nunca como si el nutriente fuera `0` (divergencia declarada de
  `bolus_ai`, que pasa todo a recta o cuenta `0`).
- El COB sigue sin entrar en el bolo, el IOB, Autosens ni «Glucosa futura»;
  la regla es candidata (`usableForTreatment = false`) y no concede autoridad
  de tratamiento.

### Curva Walsh: modelo exponencial publicado — 2026-12-07

Decisión del propietario (ADR 0097), tras ver que el IOB de Inicio no cuadraba
con lo que quedaba de su bolo: a «¿Corrijo la curva Walsh con la fórmula
publicada […]?», «Sí, corrígela». La curva `walsh` de `bolus_ai` no tiene el
factor `t` en la actividad: la insulina actúa al máximo al ponerla y el IOB
sale por debajo del real (0,98 U en lugar de 2,23 U a los 97 min de 4 U, DIA
5,5 h, pico 75 min).

- `walsh` es el modelo exponencial de oref0 y Loop, con la misma `τ`, en el
  IOB, las gráficas de lo que queda por actuar, Autosens y la comprobación de
  ISF. Divergencia declarada de `bolus_ai`; los vectores de Legacy se
  conservan y prueban su fórmula aparte.
- Un pico desde la mitad de la DIA sigue bloqueando
  (`iob.action.walsh_peak_incompatible`); nada se rellena ni se supone.
- El código guardado sigue siendo `walsh`; en pantalla, «Exponencial
  (Walsh)». Motor `0.14.0-candidate`.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Sugerencia de ajuste de la basal — 2026-12-07

Decisión del propietario (ADR 0096, parte 2): a «¿Hay recomendación de algún
tipo para variar la insulina basal […]?», «Ambas»; y, con las guías de DM1 del
ADR, «2 U fijas», «−2 U», «130 mg/dL», «Mirar la subida nocturna» y «Toujeo».

- Con «Sugerir ajuste de la basal» marcado en Ajustes → Cálculo, Basal y el
  aviso de «Estado basal» sugieren en texto bajar 2 U tras una hipo nocturna o
  un ayuno por debajo de 70 mg/dL, y subir 2 U con 3 mañanas por encima de
  130 mg/dL, noches que suben más de 27 mg/dL, sin bajas y 5 días con la dosis.
- Nunca activa por defecto; nunca cambia, rellena ni anota la basal. Lo que no
  se puede leer o falta deja la sugerencia sin calcular con su causa.
- La regla es candidata (`usableForTreatment = false`); no concede autoridad
  de tratamiento.

### Aviso de hipoglucemia a pantalla completa — 2026-12-07

Decisión del propietario (ADR 0098): «¿Se puede crear un aviso de alarma más
llamativo que se vea con el móvil bloqueado o incluso en modo descanso? Ya no
digo de sonido, sino que parpadee o marque una advertencia […]» y «que se pueda
activar o desactivar»; disparador, el mismo episodio «Riesgo de hipoglucemia»;
con vibración y sin sonido.

- Interruptor «Aviso a pantalla completa» en Ajustes → Avisos, con el único
  «Guardar» del formulario; nace apagado, ausente es apagado y no entra en la
  copia local. Solo actúa con los avisos de glucosa activados.
- Solo cambia cómo se ve el aviso del riesgo de hipoglucemia que ya sale: canal
  propio con vibración y sin sonido, pantalla completa que parpadea en rojo
  sobre el bloqueo con la última glucosa, su antigüedad y su flecha, y los tres
  botones del aviso. Apagado, o para otro episodio, el aviso es el de antes.
- Sin cifras nuevas: el motor, sus umbrales, el modo, el descanso, el
  aplazamiento y las repeticiones no cambian. Next no cambia ajustes del
  sistema: dice si falta el permiso de pantalla completa o el de saltarse No
  molestar y abre la página del sistema.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Registro de ejercicio — 2026-12-25

Decisión del propietario (ADR 0115): «prepara para hacerlas todas» y, a la
pregunta del interruptor para que el aviso de baja salte antes, «100 durante,
80 después». El ejercicio se anota en Historial (hora, minutos o en marcha,
intensidad) y se guarda solo en el móvil.

- No entra en el bolo, el IOB, el COB, Autosens ni la comprobación de ISF, y no
  se envía a Dexcom ni a Nightscout.
- «Avisar antes de una baja con ejercicio» (Ajustes → Avisos) nace apagado. Con
  él, el riesgo de hipoglucemia avisa con 100 mg/dL o menos durante el ejercicio
  anotado y con 80 mg/dL o menos hasta 15 horas después (EASD/ISPAD 2020). Son
  sus únicas cifras; la previsión a 20 minutos y lo demás no cambian.
- El aviso adelantado nunca calla el de siempre: responderlo no silencia la
  regla fija, y un registro ilegible deja el límite de 75 mg/dL con su causa en
  Estado.
- Un ejercicio en marcha cuenta hasta que la persona lo termina; Compañero lo
  enseña. No se inventa una duración máxima.
- La regla es candidata (`usableForTreatment = false`); no concede autoridad
  de tratamiento.

### Rescate de hipoglucemia y nuevo aviso — 2026-12-25

Decisión del propietario (ADR 0113 y 0114); para el aviso que vuelve eligió
«Bajo 54 y a los 15 min». Las cifras son las del ADR 0087: 15 g, 15 minutos,
70 y 54 mg/dL; no se añade ninguna.

- «He tomado hidratos» (aviso de hipoglucemia, su pantalla completa, Compañero
  y la guía de glucosa baja de Bolo) anota los hidratos en el registro de
  comidas con la marca de rescate. Propone 15 g; nada se guarda sin «Guardar».
- La marca es un campo, nunca un nombre: una corrección la conserva. Un rescate
  cuenta en el COB y se envía como cualquier comida, y nunca da el aviso de
  comida sin dosis, la revisión después de comer ni una comida en espera.
- 15 minutos después, una sola notificación «Vuelve a mirar la glucosa» con la
  lectura, su antigüedad y su flecha, o su causa. Solo texto, nunca una dosis.
- Un riesgo de hipoglucemia ya contestado vuelve a avisar: una vez por episodio
  por debajo de 54 mg/dL, y a los 15 minutos de «Entendido» o «Descartar» si
  sigue por debajo de 70 sin subir. «30 min» son 30 minutos de silencio: solo
  una lectura nueva por debajo de 54 los rompe. Un dato viejo nunca reabre.
- Es un paso aparte del motor de avisos, cuyos vectores de Legacy no cambian.
  Regla candidata (`usableForTreatment = false`); no concede autoridad de
  tratamiento ni cambia el bolo, su huella ni su auditoría.

### Noches de la basal tras un cambio de zona — 2026-12-25

Decisión del propietario (ADR 0123, modifica el ADR 0096): «Sí, añádelo. Guardo
los cambios de zona y esas noches dejan de contar para la basal».

- Next anota cuándo ve el móvil en otra zona horaria. Las noches pasadas en una
  zona con otra hora, y la del viaje, no cuentan para «Estado basal» y su aviso,
  «Impacto cambios» ni «Sugerir ajuste de la basal»; al volver, cuentan otra vez
  las pasadas enteras allí.
- Si falta una noche que la función necesita, dice «Sin calcular por cambio de
  zona». No hay mínimos ni márgenes nuevos.
- Se guarda lo observado (última comprobación en una zona y primera en la otra),
  nunca un instante supuesto. Un registro ilegible deja las funciones sin
  calcular con su causa; nunca es «sin cambio».
- Sin cambio de zona, los resultados son los de antes. Bolo, Autosens y el motor
  no leen el registro; no concede autoridad de tratamiento.

### Mi plato — 2026-12-25

Decisión del propietario (ADR 0121): «puedo ir acumulando o crear mi plato, por
ejemplo, una ensalada, peso tomate, luego la lechuga, luego el pepino, etc.».
Un solo plato en curso recibe alimentos de la foto, el catálogo, el código de
barras y a mano, y va a Bolo como una comida.

- Lo que ya tiene su dosis anotada no vuelve nunca al plato; un postre
  posterior es un plato solo con el postre. «Añadido a una comida» sigue sin
  preseleccionarse.
- Si el plato cambia, Bolo descarta el resultado y deja de usar lo anterior.
- Un nutriente que falta en un alimento deja su total desconocido, nunca `0`.
- Cada peso es solo del alimento nuevo: la báscula se tara al añadirlo, y un
  peso que podría ser de otro recipiente no se usa y dice su causa.
- No cambia el motor ni concede autoridad de tratamiento.

### Código de barras — 2026-12-25

Decisión del propietario (ADR 0117), «prepara para hacerlas todas»: Escanear
lee el código de un envase, trae sus valores de Open Food Facts y su porción va
a «Mi plato» o a un borrador.

- Solo sale del móvil el código, al leerlo o al pulsar «Buscar», con un agente
  genérico y a un único anfitrión.
- Son datos de voluntarios: se comparan con la etiqueta y se corrigen. Lo que
  falta es «Sin dato», nunca `0`; lo imposible se rechaza con su causa.
- Gramos y mililitros no se convierten. La regla de fibra (ADR 0029) no cambia.
- Nada se calcula ni se anota solo; no concede autoridad de tratamiento.

### El botón de un aviso vale para todo el episodio — 2026-12-25

Decisión del propietario (ADR 0122), tras ver que otras alarmas volvían antes
de los 30 minutos: «Sí, corrígelas». Cambia lo que hacen los botones según los
ADR 0053, 0114 y 0115.

- «30 min» son 30 minutos de silencio para todos los avisos de esa baja o de
  esa alta, aunque la glucosa oscile o una lectura falte, llegue tarde o falle;
  solo los rompe una lectura por debajo de 54 mg/dL. La recuperación se enseña
  sin sonido.
- Una bajada rápida, una subida o un aviso adelantado con ejercicio pospuestos
  que pasan a riesgo de hipoglucemia suenan una vez.
- «Entendido» o «Descartar» en una baja aguanta hasta 15 minutos a 80 mg/dL o
  más sin caer. Antes suena por debajo de 54, a los 15 minutos si sigue por
  debajo de 70 sin haber subido, o si había remontado y vuelve a bajar de 70.
- «Entendido» o «Descartar» en una alta aguanta hasta 30 minutos seguidos por
  debajo de 180 mg/dL. Una subida tras una comida da una sola alarma.
- Una lectura que falta o falla nunca cierra una baja. Lo que no se puede saber
  (estado ilegible, reloj atrasado, más de 30 minutos sin lecturas tras
  «Entendido») acaba el silencio, nunca lo alarga.
- La app evalúa y contesta solo con `AlertEvents`, alrededor del motor de
  avisos, cuyos vectores de Legacy no cambian. Regla candidata

### Basal en un viaje con cambio de hora — 2026-12-25

Decisión del propietario (ADR 0124): a «Next te dirá cuánta basal y a qué hora,
sin anotar nada por ti», «Sí, añádelo». Regla de expertos publicada
(doi 10.1186/2251-6581-12-59), con ejemplos de glargina y nada sobre Toujeo:

- menos de 5 horas de diferencia, menos de 3 días o cambio de hora de verano: la
  dosis de siempre a la hora de casa. Oeste, 5 o más: mitad a la hora de casa y
  mitad a esa hora en el destino. Este, 5 o más: una dosis × (0,9 − horas / 24) y
  luego la de siempre en el destino. Se redondea hacia abajo a unidades enteras,
  también cada mitad; no se añaden más cifras.
- Con 12 horas justas se pregunta el sentido; la dosis y la hora de siempre solo
  se proponen de lo anotado o del recordatorio, a la vista. Lo que falta, dos
  basales al día o un registro ilegible no se guarda y dice su causa.
- Lo anotado se ve junto al plan y nunca lo recalcula. El recordatorio de basal
  suena cuando sonaba, pero con un viaje en curso dice la dosis del plan o
  ninguna: nunca la entera cuando toca media.
- Solo es texto: no anota, no rellena «Anotar basal» ni entra en Bolo, IOB,
  Autosens ni «Sugerir ajuste de la basal». Regla candidata
  (`usableForTreatment = false`); no concede autoridad de tratamiento.

### Calculadora de emergencia — 2026-12-25

Pedida por el propietario (ADR 0125, LF-008): «nos falta la función de la
calculadora manual o de emergencias». Un bolo solo con números escritos a mano,
para cuando fallan los ajustes o los registros del móvil.

- Llama al motor único; no tiene fórmula propia ni lee sensor o registros. Solo
  los ajustes en uso proponen ratio, ISF, objetivo y límites; lo que no tengan
  se escribe, sin valores por defecto.
- Todos los campos son obligatorios y el IOB en blanco nunca es `0`. Al caducar
  la glucosa (10 minutos) se borran también hidratos e IOB.
- No anota, guarda ni envía nada. Regla candidata
  (`usableForTreatment = false`); no concede autoridad de tratamiento.

### «Compañero» se llama «Notificaciones» — 2026-12-25

Decisión del propietario: «Quiero aprovechar para cambiar el nombre del menú
"compañero" a notificaciones». Ningún texto de la app dice ya «Compañero»; en
este archivo, los ADR y el código ese nombre designa la misma pestaña. Solo
cambia la presentación.

### Rediseño de las pantallas — 2026-12-25

Decisión del propietario (ADR 0126): «hemos creado un nuevo diseño de
pantallas, revísalo y adáptalo a la app, que no perdamos nada y no choque con
nada». Solo cambia la presentación.

- Un dibujo solo pinta lo que ya calculó el motor o lo que se escribió; la vista
  no calcula nada clínico. Lo que falta no se dibuja, nunca como `0`.
- El color nunca va solo y los textos de seguridad siguen completos.
- Desde 600 dp de ancho, las mismas tarjetas van en dos columnas; desplegar el
  móvil no crea, quita, borra ni recalcula nada.

### La fibra se sigue restando — 2026-12-25

Decisión del propietario (ADR 0029, enmienda): «Ahora funciona bien, déjalo
documentado. La fibra se resta y se obtiene independientemente de los
hidratos».

- Bolo resta `fibra × factor` de los hidratos cuando la fibra supera el umbral
  y es menor que los hidratos, con el factor y el umbral de Ajustes → Cálculo,
  como hasta ahora. La fibra es un dato aparte: viene de MyFitnessPal, de la
  foto, del código de barras o escrita a mano.
- Vale igual aunque los hidratos ya vengan sin fibra. Un cambio que la quitaba
  (PR 179) se cerró sin integrar: no volver a proponerlo ni preguntarlo salvo
  que lo pida el propietario.
- No cambia el motor ni ningún ajuste; no concede autoridad de tratamiento.

### «Cómo fue» cada comida — 2026-12-27

Decisiones del propietario (ADR 0128): «Apruebo los límites», «Programo la ficha
sin botón y cerrada a las 5 h; sin "La última vez" todavía», «podrían ser también
configurables en algún menú de ajustes» y «que hubiera sido mejor con un bolo doble
que con uno simple, ¿como recomendación?»; y «Aviso en las 3 primeras horas,
editable» para el 180.

- En Historial, una comida con su dosis lleva «Cómo fue»: qué hizo la glucosa en
  las 4 horas siguientes, o hasta la siguiente comida si llega antes («valora solo
  hasta la próxima comida»; un rescate no lo es). No hay botón para decir cuándo se empieza a comer.
- Los límites (bajó de 70; pasó de 180 en las 3 primeras horas, sin haber empezado
  por encima; acabó más de 40 sobre el objetivo; subió 30 pronto o
  tarde) son los aprobados y se cambian en Ajustes → Análisis con «Guardar». Las
  ventanas de tiempo no son ajustes.
- Una dosis posterior sin comida es «Hizo falta corregir», con hora y unidades; la
  segunda parte de un dual no lo es. Lo que la siguiente comida no deja ver queda
  sin comprobar. Ejercicio, un modo o lecturas que
  faltan dejan el bolo sin juzgar, con su causa: nunca «Nada que señalar».
- La única pista es el bolo dual, sin unidades: bolo simple que volvió a subir tarde
  sin subir pronto. No dice cuánta insulina faltó ni que se esperó poco.
- El objetivo se lee del cálculo guardado con la dosis; sin él, lo que lo necesita
  queda sin comprobar.
- No cambia ningún cálculo; la regla es candidata y no concede autoridad de
  tratamiento.

### Fiasp o NovoRapid en cada dosis — 2026-12-27

Decisiones del propietario (ADR 0129): «Tengo recetadas esas dos insulinas
rápidas», «prepara después la elección de Fiasp o NovoRapid, por defecto fiasp» y
«la insulina antigua ha sido todo fiasp».

- La insulina se elige en Ajustes → Cálculo («Insulina rápida que uso»), no en cada
  bolo («no es habitual estar cambiando en cada bolo»). Sin guardar otra es Fiasp y
  toda dosis nueva se anota con ella; la pregunta antes de anotar la nombra. Una
  dosis suelta de la otra se cambia en Historial → Editar.
- Las dosis anteriores no se reescriben: sin insulina guardada se leen como Fiasp.
- Los envíos no la leen; el IOB sí desde «Curva propia de NovoRapid», más abajo.
  Cambia también la línea «Espera antes de comer» de Bolo, con un tiempo por insulina: «Sí, añádela», propuesta de
  5 min con Fiasp y 15 con NovoRapid, editables. La espera guardada antes es la de
  Fiasp; la de una insulina nunca vale para la otra, y la propuesta solo se escribe
  si la persona la pide y se guarda con «Guardar».
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

### Curva propia de NovoRapid — 2026-12-27

Decisión del propietario (ADR 0130), con las cifras de antes y después calculadas
con sus ajustes: «Sí, pico de 75 min»; «Añado la curva solo para NovoRapid,
editable en Ajustes; Fiasp sigue igual».

- Una dosis anotada como NovoRapid actúa con la curva exponencial (ADR 0097), la
  DIA de Ajustes y su propio pico, «Pico con NovoRapid», en el IOB, el bolo, las
  gráficas, Autosens y «Comprobar ISF».
- Vacío, ese pico es 75 min: la cifra aprobada por el propietario para esta regla,
  y la única excepción a «no inventar» de esta decisión. Un pico sin curva posible
  con la DIA bloquea mientras la dosis actúe, con su causa.
- Fiasp y las dosis anteriores siguen con la acción de Ajustes: su IOB, su bolo, su
  huella y su auditoría son los de antes, byte a byte.
- La regla es candidata (`usableForTreatment = false`); no concede autoridad de
  tratamiento.

### Años de datos en el móvil — 2026-12-27

Decisión del propietario (ADR 0131): «Pruebo con 5 años inventados, optimizo lo
lento y muestro el tamaño; no borro nada».

- Ningún registro se borra ni se resume solo; hacerlo exige otra decisión suya,
  con lo que se borra y lo que se conserva a la vista.
- `DoseLedger.read()` no trae los textos de los cálculos: quien los necesite usa
  `calculation(id)`. Un texto no leído nunca cuenta como vacío.
- «Espacio en el teléfono» (Ajustes → Datos) solo mide.
- No cambian el motor, las huellas ni la auditoría; no concede autoridad de
  tratamiento.

## 4. Arquitectura obligatoria

### 4.1 Local-first

- El camino crítico `entradas válidas -> cálculo -> revisión -> confirmación ->
  registro local` debe funcionar sin Internet, NAS, Render, Telegram,
  MyFitnessPal, Nightscout ni otros servicios remotos.
- Una operación confirmada se persiste durablemente en local antes de intentar
  sincronizarla.
- Una caída de red puede reducir capacidades externas, pero no debe corromper el
  estado local ni hacer pasar datos antiguos por actuales.
- Toda degradación debe ser visible y específica. No ocultar errores de origen,
  permisos, autenticación, reloj, parseo o persistencia bajo “sin conexión”.
- La base local es la fuente de verdad operativa del dispositivo. La
  sincronización replica hechos; no reinterpreta decisiones ya confirmadas.

### 4.2 Un único motor clínico reutilizable

- Debe existir una sola implementación canónica del cálculo en
  `shared/bolus-engine` (o en la ubicación aprobada por un ADR equivalente).
- Android, el futuro cliente iOS, UI, importadores y servicios auxiliares llaman
  al mismo motor; no duplican fórmulas clínicas.
- El motor es determinista, puro en lo posible, independiente de UI, red, reloj
  global, base de datos y SDKs de plataforma.
- Todas las entradas relevantes son explícitas: valores, unidades, instantes,
  zona/offset cuando corresponda, procedencia, versión del perfil y versión de
  reglas.
- La salida incluye componentes del cálculo, reglas aplicadas, avisos/bloqueos,
  versión del motor y huella de las entradas. No solo devuelve una cifra.
- El motor no administra sincronización ni ejecuta tratamientos.
- Toda elección de tecnología del núcleo compartido debe demostrar cómo se
  reutilizará en Android e iOS. Si esto no está resuelto, registrar un ADR antes
  de crear lógica clínica.

### 4.3 Capas y dependencias

Dirección permitida:

```text
UI / adaptadores de plataforma
             |
       casos de uso
        /         \
motor clínico   puertos de persistencia/integración
                     |
         Room/SQLite, Dexcom, MFP, sync, etc.
```

- Las capas internas no importan frameworks de UI o clientes de red.
- Los datos externos se validan y normalizan en el límite; el motor nunca recibe
  DTOs crudos de proveedores.
- Acceso a reloj, identificadores y red mediante dependencias inyectables para
  permitir pruebas deterministas.
- Cambios estructurales relevantes requieren un ADR breve en `docs/adr/`.

## 5. Validación estricta de entradas

No se puede solicitar una recomendación hasta validar de forma explícita:

### Glucosa

- valor y unidad reconocida sin conversión ambigua;
- timestamp del dato y timestamp de recepción;
- procedencia e identificador cuando exista;
- antigüedad calculada con un reloj inyectado;
- vigencia conforme a una política **aprobada**, nunca inventada;
- duplicados, orden temporal y timestamps futuros/anómalos;
- estado inequívoco: válida, ausente, caducada, inválida o fuente no disponible.

Una lectura caducada o inválida puede mostrarse con su estado, pero no tratarse
como glucosa actual para calcular.

### IOB

- nunca transformar desconocido, error de cálculo o historial incompleto en
  `0 U`;
- verificar integridad y ventana del historial necesario;
- usar la DIA/curva y la versión de perfil validadas para el instante calculado;
- conservar procedencia, instante de cálculo y versión del algoritmo;
- detectar eventos duplicados y conflictos de identidad;
- bloquear si no se puede demostrar que el historial requerido es suficiente.

### Perfil clínico

- esquema y versión explícitos;
- unidades explícitas y coherentes;
- intervalos temporales completos, no solapados y sin ambigüedad de zona horaria;
- todos los campos requeridos presentes y dentro de restricciones **aprobadas**;
- vigencia temporal y huella inmutable de la versión usada;
- cambios de perfil como nuevas versiones, sin reescribir el perfil usado por un
  cálculo histórico.

No inventar rangos “razonables” para validar. Si los límites aún no han sido
aprobados, validar estructura/coherencia, marcar la decisión pendiente y bloquear
la funcionalidad que dependa de ellos.

## 6. Persistencia, eventos y sincronización

- Persistir entradas normalizadas, recomendación/desglose, confirmación del
  usuario y versión/hash de perfil y motor suficientes para auditoría.
- Diferenciar recomendación, confirmación, registro y sincronización; no son el
  mismo evento.
- Las migraciones de base de datos son versionadas, probadas hacia delante y,
  cuando sea viable, con prueba de recuperación mediante copia de seguridad.
- No borrar ni sobrescribir silenciosamente historial clínico.
- Toda operación sincronizable lleva un identificador estable/idempotency key.
- Reintentos con la misma clave producen el mismo efecto lógico; no duplican
  bolos, comidas ni eventos.
- Resolver conflictos de forma explícita y auditable. Nunca usar “última escritura
  gana” para datos clínicos sin una decisión documentada y pruebas.
- La sincronización no recalcula ni modifica una recomendación o confirmación
  histórica. Si hace falta corregir, crear un nuevo evento enlazado.
- La cola local sobrevive reinicios, backoff y pérdida de red, y distingue fallos
  reintentables de fallos que requieren intervención.

## 7. Modo sombra y autoridad de escritura

- Por defecto, Next empieza sin autoridad para tratamiento real.
- En modo sombra usa entradas equivalentes y compara, como mínimo: identidad y
  versión de inputs, perfil, IOB, componentes, redondeo, bloqueos y resultado.
- Las comparaciones no pueden alterar la decisión de Legacy ni crear efectos
  laterales clínicos.
- Los datos deben marcar inequívocamente los resultados de sombra como no
  accionables/no autoritativos. La interfaz no repite ese aviso en cada pantalla
  (§3, «Avisos de política en la interfaz»), pero nunca ofrece una acción de
  tratamiento a partir de ellos.
- Registrar discrepancias con datos minimizados o seudonimizados y clasificación
  de causa; no registrar secretos ni datos personales innecesarios.
- Una discrepancia no se “arregla” copiando el resultado de Legacy: se explica,
  reproduce y cubre con una prueba.
- El cambio de autoridad exige criterios aprobados, mecanismo de exclusión mutua,
  despliegue gradual, observabilidad y rollback ensayado. Nunca pueden coexistir
  dos escritores de tratamiento real para el mismo flujo.
- La escritura externa en Dexcom y Nightscout pasa a Next con «Relevo de la
  escritura externa — 2026-12-06» (§3, ADR 0092): exclusión por el instante de
  encendido de cada interruptor, despliegue por interruptor, estado en Estado y
  Diagnóstico, y vuelta atrás apagándolos. La autoridad de tratamiento sigue
  sin cambiar.

## 8. Estrategia Android e iOS

- Android es el primer cliente y debe validar recepción local de Dexcom y uso
  offline antes del cálculo completo.
- iOS es un consumidor futuro del mismo modelo de dominio, contratos, fixtures y
  motor clínico; no una reimplementación de fórmulas.
- Aislar integraciones específicas de plataforma detrás de interfaces/puertos.
- No bloquear el diseño del dominio con APIs exclusivas de Android.
- Cada capacidad dependiente del sistema operativo debe declarar su alternativa
  iOS, limitación conocida o decisión pendiente en un ADR.
- Golden vectors y contratos serializados son multiplataforma y se ejecutan para
  cada binding/plataforma soportada.

## 9. Pruebas obligatorias

Todo cambio de comportamiento incluye pruebas proporcionales al riesgo. Para
lógica clínica, persistencia o sincronización, las pruebas son condición de
entrega, no trabajo posterior.

Cobertura mínima por tipo de cambio:

- motor: unitarias deterministas, golden vectors de Legacy aprobados, límites,
  unidades, redondeo y estados fail-closed;
- validación: ausente, inválido, caducado, futuro, duplicado, unidad desconocida,
  perfil incompleto y IOB desconocido/incompleto;
- persistencia: CRUD relevante, reinicio, transacciones y migraciones desde cada
  versión soportada;
- sincronización: reintento, duplicado, reordenación, respuesta perdida,
  conflicto, reinicio y ejecución offline;
- Dexcom/integraciones: contratos con fixtures saneados, permisos/errores y prueba
  en modo avión; ninguna prueba automatizada escribe en producción;
  para la recepción con el sensor Dexcom G7 real, el propietario ha decidido
  el 2026-10-11 probar sin Internet con Wi-Fi y datos móviles apagados,
  manteniendo Bluetooth activo y sin activar modo avión, para no desconectar
  el sensor (ADR 0023, D1). Esta excepción no elimina la prueba offline;
- sombra: paridad por componente, clasificación de discrepancias y ausencia de
  efectos laterales;
- UI crítica: estado de antigüedad/origen, bloqueos visibles y confirmación
  explícita;
- regresión: cada defecto clínico corregido añade un caso que fallaba antes.

Reglas de fixtures:

- usar datos sintéticos o anonimizados aprobados;
- declarar unidades y timestamps completos;
- no fabricar golden vectors “esperados” a mano si deben representar Legacy:
  capturarlos mediante el proceso de auditoría, revisarlos y registrar su origen;
- no actualizar snapshots/golden files solo para hacer pasar una prueba sin
  explicar y aprobar el cambio clínico.

Cuando exista el arnés del proyecto, `scripts/verify.ps1` será la entrada única de
verificación local en Windows y ejecutará formato/lint, compilación, pruebas y
comprobaciones de arquitectura pertinentes. Hasta crearlo, cada PR debe enumerar
los comandos reales ejecutados; no escribir “tests pasan” sin evidencia.

## 10. Flujo de trabajo para agentes

Antes de editar:

1. leer este archivo, `README.md`, `docs/ARCHITECTURE.md` y
   `docs/EXECUTION_PLAN.md`; si el cambio usa Legacy, leer también
   `docs/LEGACY_SOURCE_MAP.md`;
2. comprobar `git status --short --branch` y preservar cambios ajenos;
3. actualizar referencias con `git fetch --prune origin`;
4. identificar la fase, criterios de aceptación y riesgos clínicos;
5. buscar ADRs y contratos relacionados;
6. declarar las incógnitas que impidan trabajar sin suposiciones.

Antes de usar información de Legacy, comprobar además el GitHub remoto:

```powershell
$legacyUrl = "https://github.com/DanielGTdiabetes/bolus_ai.git"
$legacyMain = (git ls-remote $legacyUrl refs/heads/main).Split()[0]
if (-not $legacyMain) { throw "No se pudo resolver bolus_ai/main" }
Write-Output "Legacy audit SHA: $legacyMain"
```

Toda nota, vector o informe derivado debe incluir ese SHA. Si cambia durante una
auditoría, terminar el lote con el SHA fijado y abrir una comparación separada;
no mezclar resultados de versiones distintas.

Durante el trabajo:

- mantener el cambio pequeño, revisable y vinculado a una fase/criterio;
- preferir tipos/estados explícitos a sentinelas como `0`, cadena vacía o `null`
  ambiguo;
- separar cambios clínicos de refactors, dependencias y formato;
- no añadir telemetría con información clínica identificable;
- no incluir secretos ni endpoints privados;
- documentar decisiones y actualizar pruebas en el mismo cambio;
- detener la implementación clínica cuando falte una regla aprobada, pero seguir
  con trabajo seguro no dependiente (tipos, interfaces, pruebas de bloqueo,
  documentación).

Antes de entregar:

1. revisar el diff completo y los archivos sin seguimiento;
2. ejecutar `scripts/verify.ps1` cuando exista y las pruebas específicas del
   cambio;
3. comprobar que el modo offline y fail-closed no se han debilitado;
4. comprobar que Legacy no fue modificado ni recibió escrituras;
5. dejar trazabilidad de comandos, resultados, riesgos y decisiones pendientes;
6. verificar que el commit publicado está contenido en `origin/main`.

## 11. Git, revisiones y publicación

- `main` representa el estado estable e integrado; no dejar trabajo final solo en
  el directorio local o en una rama sin publicar.
- Empezar desde `origin/main` actualizado y usar una rama corta por cambio salvo
  que el propietario indique trabajar directamente en `main`.
- No usar `push --force`, reescribir historia compartida, borrar ramas remotas o
  saltarse protecciones.
- Commits pequeños y descriptivos; no mezclar cambios no relacionados.
- No confirmar artefactos generados, secretos ni datos clínicos reales.
- Los cambios clínicos exigen revisión explícita del propietario y evidencia de
  paridad/seguridad. Que el código compile no constituye aprobación clínica.
- Resolver fallos; no omitir pruebas, desactivar checks ni rebajar validaciones
  para integrar.
- Antes de publicar, actualizarse respecto de `origin/main` y revalidar.
- Tras integrar, ejecutar `git fetch origin` y demostrar que el commit entregado
  es ancestro de `origin/main`.

Un cambio está **terminado** únicamente cuando:

1. cumple sus criterios de aceptación;
2. documentación y pruebas obligatorias están incluidas;
3. la verificación local y CI aplicable están en verde;
4. no quedan riesgos clínicos ocultos ni supuestos presentados como hechos;
5. el commit revisado está publicado e integrado en `origin/main`;
6. `git status --short` está limpio en la copia de trabajo de entrega.

## 12. Comandos base (PowerShell)

Inicio de una tarea:

```powershell
Set-Location E:\projects\Bolus-ai-next
git fetch --prune origin
git status --short --branch
git log -5 --oneline --decorate
```

Verificación previa a entrega (añadir las pruebas específicas):

```powershell
Set-Location E:\projects\Bolus-ai-next
if (Test-Path .\scripts\verify.ps1) { & .\scripts\verify.ps1 }
git diff --check
git status --short
git diff --stat origin/main...HEAD
```

Comprobación final tras integración:

```powershell
Set-Location E:\projects\Bolus-ai-next
git fetch origin
$commit = git rev-parse HEAD
git merge-base --is-ancestor $commit origin/main
if ($LASTEXITCODE -ne 0) { throw "El commit entregado no está en origin/main" }
git status --short
```

No ejecutar comandos de publicación si las pruebas fallan, el árbol contiene
cambios no entendidos o falta una aprobación clínica necesaria.
