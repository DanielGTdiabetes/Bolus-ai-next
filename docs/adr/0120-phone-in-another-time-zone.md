# ADR 0120: decir que el móvil está en otra zona horaria que la guardada

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde;
  prueba de dispositivo escrita, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Responsables de decisión: el propietario, que pidió las ocho mejoras del lote
  («prepara para hacerlas todas»); Claude lo técnico
- Evidencia clínica requerida: ninguna. No hay ninguna cifra clínica: se
  comparan dos relojes y se dice en qué difieren
- Fuente de Legacy: ninguna; es una capacidad nueva de Next
- Relacionado: ADR 0014, 0016 y 0017 (quién lee los ajustes), ADR 0024 (cálculo),
  ADR 0066 (hora de la comida), ADR 0070 (copia local), ADR 0096 (estado de la
  basal), ADR 0108 (resultado en su pantalla)

## Contexto

Bolo elige el ratio, la sensibilidad y el objetivo con la hora de la zona
guardada en Ajustes → Cálculo (`TestCalculation.localMinute`). Las pantallas
enseñan las horas del móvil. De viaje las dos se separan y nada lo decía: a las
09:30 de Canarias, Bolo usa el tramo de las 10:30. La hora de la comida escrita
a mano (ADR 0066) no lleva zona, así que «Ahora» y la misma hora escrita pueden
elegir tramos distintos.

## Decisión

### 1. Comparación

`CompareZones` (`shared/clinical-profile`), pura: dos zonas difieren si su
desfase respecto a UTC es distinto **en el instante dado**. Madrid y París no
avisan nunca; Madrid y Canarias, siempre; Madrid y Argel, solo en verano. Una
zona sin declarar, sin leer o no reconocida conserva la causa que ya da el
cálculo (`profile.time_zone.*`) y nunca cuenta como «la misma»; la del móvil no
reconocida da `phone.time_zone.unrecognized`.

### 2. En pantalla

«El móvil está en Atlantic/Canary, 09:30. Los tramos siguen la hora de
Europe/Madrid, 10:30.»

- **Bolo:** bajo la fila «Hora de la comida», fuera de ella para que se vea
  también plegada. Con la hora escrita a mano añade que esa hora elige el tramo
  tal cual. Al tocarla se abre Ajustes → Cálculo en el campo de la zona. Va en
  el formulario; la pantalla del resultado no cambia.
- **Ajustes → Cálculo:** junto a la zona, sobre la **guardada**, que es la que
  siguen los tramos hasta «Guardar». El botón que ya había pasa a llamarse
  «Usar la zona del móvil · …»: rellena el campo, y guarda el «Guardar» de
  siempre. Se oculta si el campo ya dice esa zona.

Nada cambia la zona solo, nada bloquea, y ni la petición, ni su huella, ni la
auditoría conocen la zona del móvil (`verify.ps1` lo comprueba).

### 3. Aviso

Un aviso local cuando aparece la diferencia, como mucho uno por pareja de zonas
hasta que las horas vuelven a coincidir; entonces se retira y se olvida lo
dicho. Dice la diferencia («1 h más») y no las horas, que serían viejas al
leerlo después. Al tocarlo se abre la zona en Ajustes. No lleva botones.

Se mira al abrir Next, al leer o guardar los ajustes y con cada lectura de
Dexcom. **No lee los ajustes:** usa los que `MainActivity` ya tiene en memoria,
y para las lecturas de Dexcom recuerda la última zona vista en un archivo propio
(`zone-notice`), con las parejas ya dichas. Ese archivo no va en la copia local
y ningún cálculo lo lee. Se anota antes de mostrar; si no se puede anotar, o con
los avisos de Next apagados, no se muestra ni se da por dicho.

**Sin receptor de `TIMEZONE_CHANGED`.** No hace falta: Android cambia la zona
por defecto de los procesos vivos, así que cada pintado y cada lectura de
Dexcom (unos 5 minutos) ven ya la nueva, y quien calcula ha abierto Next, que
mira antes. Un receptor solo adelantaría el aviso esos minutos, a cambio de otro
componente con filtro del sistema.

## Las demás funciones que dependen de una zona

| Función | Zona que usa hoy | De viaje |
|---|---|---|
| Tramos de Bolo, Autosens, «Comprobar ISF» y franjas de Predicción | La guardada | Siguen la hora de casa hasta cambiarla. Lo dice este ADR |
| Hora de la comida escrita a mano | Ninguna: elige el tramo tal cual | Puede no ser el tramo de «Ahora». Lo dice la línea de Bolo |
| Recordatorio de basal | La del móvil | Suena a la misma hora local: entre dos basales pasan más o menos horas, las del viaje. La alarma ya puesta suena a la hora de antes hasta que se abre Next |
| Día de la basal | La del móvil al anotarla; se guarda la fecha | No cambia después |
| Dosis diaria de Autosens y modo enfermo | Bolos, por bloques de 24 h; basal, por fecha contada en la zona guardada | La basal anotada en un día que en casa aún no ha empezado no cuenta hasta que empieza: como si no se hubiera anotado todavía |
| **«Estado basal», su aviso, «Impacto cambios» y «Sugerir ajuste de la basal»** | La del móvil **de ahora**, también para las noches pasadas | **Las noches de los días anteriores se releen de 00:00 a 06:00 de la zona nueva.** Ver abajo |
| Resumen de la noche | La del móvil | Noche y hora del aviso locales; la noche del viaje mezcla las dos |
| Descanso de los avisos de glucosa | La del móvil | Sigue la noche local |
| Glucosa al levantarme | La del móvil | Día y hora locales |
| Día del aviso de suministros | La del móvil | Como mucho un aviso de más o de menos ese día |
| Estadísticas | Ventanas en horas, sin zona | Solo cambian las fechas y horas escritas |
| Totales y periodos de Historial | La del móvil | Los días pasados se agrupan con la zona nueva; las anotaciones no cambian |
| Comidas de hoy de MyFitnessPal | La del móvil | «Hoy» es el día local |
| Segunda dosis, bolo olvidado, modos y envíos externos | Instantes, sin zona | Nada |

**Hallazgo, corregido después por el ADR 0123.** Tras un salto grande, una hipoglucemia de las 10:00 de
Madrid del día anterior cae a las 04:00 de Nueva York y cuenta como nocturna.
Con «Sugerir ajuste de la basal» marcado puede salir «bajar 2 U» sin que hubiera
hipoglucemia de noche; una subida de día puede contar igual hacia el otro lado.
Afecta a las 3 noches que mira la regla y solo es texto. No se cambia aquí: Next
no guarda en qué zona se pasó cada noche, así que corregirlo pide decidir qué
noches valen después de un viaje, que es la regla del ADR 0096 y la decide el
propietario: lo hizo el mismo día (ADR 0123). No se ha encontrado ningún otro caso que pueda confundir sobre la
insulina.

## Límites

- Las zonas se nombran con su identificador (`Atlantic/Canary`), el mismo que
  pide el campo de Ajustes.
- Sin recepción de Dexcom, el aviso llega al abrir Next.
- iOS: la comparación y la regla del aviso son del módulo compartido; el
  adaptador necesitará la zona del sistema y su aviso local.

No aprueba reglas clínicas ni concede autoridad de tratamiento
(`usableForTreatment` sigue en `false`).

## Pruebas

- `ZoneComparisonTest` (compartida): mismo desfase con otro nombre, cambio de
  hora en una sola zona, desfases de media hora y de cuarto, medianoche, zona sin
  declarar o no reconocida, un aviso por pareja y vuelta a la misma hora.
- `ZoneNoticeAppTest`: base de zonas de la plataforma, misma causa y misma hora
  que el cálculo, textos, qué recuerda y qué dice cada comprobación, y petición y
  huella idénticas byte a byte con y sin la línea.
- `ZoneDifferenceDeviceTest` (Pixel, sin ejecutar): línea de Bolo, su salto a la
  zona, botón, «Guardar» y apertura desde el aviso.
