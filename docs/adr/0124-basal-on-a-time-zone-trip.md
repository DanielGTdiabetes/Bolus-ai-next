# ADR 0124: la basal en un viaje con cambio de hora

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde;
  pruebas de dispositivo escritas, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Fase y criterio de aceptación: LF-016 (basal) del inventario funcional
- Responsables de decisión: el propietario, la regla: «debería de indicarme la
  cantidad de insulina teniendo en cuenta del cambio de hora» y, a la propuesta
  «Next te dirá cuánta basal y a qué hora, sin anotar nada por ti», «Sí,
  añádelo». Claude, lo técnico y lo marcado como «lectura de Claude»
- Evidencia: [doi 10.1186/2251-6581-12-59](https://doi.org/10.1186/2251-6581-12-59)
  (PMC7962589, 2013). Es **opinión de expertos**, que el propio artículo declara
  no basada en evidencia; sus ejemplos son de glargina y **no dice nada de
  Toujeo**, la basal del propietario
- Fuente de Legacy: ninguna; `bolus_ai` no tiene esta función
- Usa: ADR 0034, 0046, 0051, 0070, 0120 y 0123. No los modifica

## Decisión

### 1. La regla

`BasalTripRules` (`shared/basal-log`), pura, `usableForTreatment = false`:

| Viaje | Basal |
|---|---|
| Menos de 5 horas de diferencia, o menos de 3 días | la de siempre a la hora de casa |
| Oeste, 5 horas o más | mitad a la hora de casa, mitad a esa misma hora en el destino, y desde el día siguiente la de siempre a esa hora |
| Este, 5 horas o más | una dosis = la de siempre × (0,9 − horas / 24) a la hora de casa, y luego la de siempre a esa misma hora en el destino |

- La primera dosis cambiada es la primera que toca a la hora de casa en la
  salida o después. La vuelta se calcula igual, con origen y destino cambiados.
- **Redondeo:** las dosis cambiadas bajan a unidades enteras, **cada mitad por
  separado**: 21 U son 10 + 10, una menos en total. La cuenta usa enteros, así que
  un resultado exacto (13,0) no baja a 12 por la coma flotante.
- El sentido es el camino más corto entre los dos relojes: Seúl → Los Ángeles
  es este. Con **12 horas justas** Next lo pregunta; nunca lo supone.
- Un cambio de hora de verano no es un viaje y no cambia nada.
- Una dosis que quedaría en 0 U no se enseña: se rechaza con su causa.

### 2. Lecturas de Claude donde el texto no basta

- **Horas de diferencia:** las de los dos relojes en el instante de la primera
  dosis cambiada, sin redondear (5 h 30 min son 5,5). Si un país cambia la hora
  entre esa dosis y la siguiente, la separación real varía una hora.
- **Duración:** de la salida a la salida de vuelta; 72 horas justas ya son 3
  días. Sin fecha de vuelta, el viaje es largo.
- **Ida sin cambios:** la basal sigue a la hora de casa, así que la vuelta
  tampoco cambia nada.
- **Ida con cambios y vuelta con menos de 5 horas** (Madrid – São Paulo: 5 en
  verano, 4 en invierno): la regla no dice cómo volver a la hora de casa. Next
  deja la dosis a la hora del destino, lo dice, y el viaje sigue a la vista hasta
  que se cancele.

### 3. Comprobación con los ejemplos publicados

| Viaje, 20 U | Publicado | Fórmula |
|---|---|---|
| Nueva York → Honolulu | 10 + 10 | igual |
| Honolulu → Nueva York | 13 | 13,83 → 13 (5 h) y 13,0 → 13 (6 h) |
| Seúl → Los Ángeles | 11, «8 zonas» | 11,33 → 11 con 8 h |
| Los Ángeles → Seúl | 10 + 10, separadas 8 h | igual con 8 h |

**Discrepancia:** los ejemplos de Seúl están fechados en febrero, cuando la
diferencia real es de 7 horas, no de 8: la fórmula da entonces 12,17 → 12 U, y las
mitades van separadas 7 horas. Next usa los relojes reales de la fecha: 12 U en
febrero y 11 U en verano. Madrid → Nueva York y vuelta: 10 + 10 y 13 U.

### 4. Pantalla

En Basal, «Voy a viajar» abre un formulario con un único «Guardar»: ciudad de
salida (la zona del móvil, editable), destino, salida, vuelta opcional, basal y
hora de siempre. Las ciudades salen de la base de datos del propio móvil y solo
vale una tocada en la lista.

- La dosis se propone de la última basal anotada que no sea una dosis cambiada
  de un viaje; la hora, del recordatorio de basal o de esa anotación. Se dice de
  dónde sale cada una. Sin ellas, los campos quedan vacíos y son obligatorios.
- La tarjeta enseña cada dosis con su día, su hora, de qué ciudad es esa hora y
  la equivalente en la otra: «Hoy 22:00, hora de Madrid: 10 U» · «16:00 en Nueva
  York». Dice que es un cálculo y que no se anota nada. La regla y sus límites van
  en «Cómo se calcula».
- Lo anotado se ve junto a la dosis del plan más próxima, hasta medio día. Si no
  coincide, se avisa de que el plan no lo descuenta ni se recalcula. Una basal que
  no cae junto a ninguna se ve aparte, con su fecha.
- No hay botón para anotar; «Anotar basal» no cambia. Su campo sigue proponiendo
  la última dosis anotada, que tras un viaje puede ser la reducida.

No guarda, y dice por qué: dos basales en uno de los tres últimos días con dosis,
registro ilegible, dosis u hora no válidas, vuelta anterior a la salida, zona
desconocida, viaje ya terminado, o dosis cambiadas que se juntan con las del viaje
anterior o de un vuelo ya empezado desde otra ciudad. Que haya dos basales al día solo se puede saber por el registro: los
ajustes no tienen ese dato.

### 5. Guardado

`basal-trip.db` v1: una fila con lo escrito, nunca las dosis, que se calculan cada
vez. Un solo viaje; cambiarlo lo sustituye y cancelarlo lo borra (ADR 0034). Entra
en la copia local. Uno terminado deja de verse; su fila queda hasta el siguiente
para comprobar que no se juntan. Un almacén ilegible nunca es «sin viaje».

### 6. Recordatorio de basal y aviso de zona

**Cuándo** suena el recordatorio no cambia; solo **lo que dice**. Desde la última
dosis normal antes del cambio, y mientras dure el viaje:

- nombra la dosis del plan con día, hora y ciudad, nunca «Última anotada: 20 U»
  cuando toca media;
- si lo anotado no coincide con el plan, si el registro no se puede leer, si el
  viaje no se puede calcular o si no se sabe si hay uno, no nombra ninguna
  cantidad y remite a Basal.

**Límite:** el recordatorio pregunta una vez al día y calla si ya hay una basal
ese día, así que puede no avisar de la segunda mitad. La tarjeta lo dice.

El aviso de otra zona horaria añade «Tienes un viaje guardado: la basal está en
Basal → Voy a viajar».

## Consecuencias

- El plan no entra en Bolo, IOB, Autosens, «Impacto cambios» ni «Sugerir ajuste
  de la basal»; `verify.ps1` lo comprueba. Las dosis reducidas **que se anoten**
  sí cuentan ahí, como cualquier otra.
- La calculadora de retraso no conoce el viaje.
- Nada sale del móvil ni se añaden permisos. No concede autoridad de tratamiento.

## Pruebas

`BasalTripTest`, `BasalTripAppTest`, `LocalBackupStoresTest`; en dispositivo,
`SqliteBasalTripStoreDeviceTest` y `BasalTripDeviceTest`.

## Reversión

Revertir el cambio quita la tarjeta y deja los textos de los avisos como estaban;
`basal-trip.db` queda sin uso. Una copia hecha con esta versión lleva ese almacén.
