# ADR 0105: Bolo vuelve a Inicio al anotar, Inicio dice el punto del último bolo y el aviso del resumen abre el resumen

- Estado: **aceptado e implementado el 2026-12-12**
- Fecha: 2026-12-12
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario informó de los tres detalles; Claude
  decidió el alcance dentro de sus palabras y lo técnico. Citas literales:
  - «cuando indica la notificación del resumen nocturno si acepto o le doy a la
    notificación del móvil, me lleva a la pantalla de la configuración de la
    notificación, tal vez eso no se debería de ver cuando se haga esa acción,
    solo verse el resumen».
  - «hay menús que al aceptar, como puede ser la calculadora de bolos, se quedan
    en esa pantalla y le falta el detalle de salir de esa pantalla, porque
    realmente no hace falta ya estar ahí si ya has aceptado el bolo».
  - «el mapa corporal solo sale una vez antes de aceptar el bolo, cuando lo
    aceptas ya no puedes saber en qué punto era (si se te olvida)».
- Modifica: **ADR 0061** (el formulario «Aviso del resumen» va plegado bajo el
  resumen); **ADR 0082** (anotar la dosis, además de vaciar el formulario, lleva
  a Inicio); **ADR 0036** (Inicio dice el punto del último bolo).
- Evidencia clínica requerida: ninguna. Solo navegación y presentación: no
  cambian el motor, los bloqueos fail-closed, lo que se persiste, la huella ni
  la auditoría.

## 1. El aviso del resumen abre el resumen

«Resumen de la noche» pintaba el resumen y, debajo, el formulario completo del
aviso (hora y reglas de hipo e hiper), que ocupaba casi toda la pantalla. Ahora
el formulario es una tarjeta plegada (`morning:form`) cuya cabecera dice el
estado guardado («Aviso diario a las 08:00», «Sin aviso» o la causa de que no
se pueda leer). Se abre al tocarla y se abre sola cuando hay algo que contestar:
un «Guardar» rechazado, el «Guardado» recién pulsado, o un aviso con hora
guardada que el móvil no va a mostrar por tener las notificaciones desactivadas.
El cuerpo se construye siempre: los campos conservan su etiqueta y su valor.

## 2. Bolo vuelve a Inicio al anotar la dosis

Con la dosis anotada y todas las notas que la acompañan guardadas (punto de
inyección, aguja, comida y plan de la segunda dosis), Next abre Inicio, donde
están el último bolo, su punto y la tarjeta de la segunda dosis. Si alguna de
esas notas no se guardó, Bolo se queda abierto con su causa, que salir borraría
(`AfterDose.leavesBolus`). «Anotar basal» no cambia: lo está tocando otro
cambio (ADR 0104).

## 3. Inicio dice el punto del último bolo

Bajo IOB, COB y «Último bolo», Inicio muestra «Punto del último bolo: …» con el
punto anotado con esa dosis. Una dosis corregida (ADR 0045) conserva el punto de
la nota que corrige. Sin punto anotado con esa dosis, o con el registro de
puntos sin leer o ilegible, no hay línea: nunca el punto de otra dosis, el
marcado en el mapa ni el sugerido. «Mapa corporal» sigue diciendo el último
punto de cada insulina.

## Alternativa iOS

Las tres decisiones son de presentación y navegación sobre los mismos registros
compartidos (`shared/injection-sites`, `shared/insulin-history`); el cliente iOS
las repite en su interfaz sin lógica nueva.

## Pruebas

- JVM: `ActivitySummaryTest` (punto del último bolo, dosis corregida, sin punto,
  registro ilegible), `BolusLayoutTest` (cuándo se sale de Bolo).
- Dispositivo: `AutosensDeviceTest` (tras anotar se está en Inicio),
  `MorningSummaryDeviceTest` (el aviso abre el resumen con el formulario
  plegado y se abre al tocarlo).
