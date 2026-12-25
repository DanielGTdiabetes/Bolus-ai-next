# ADR 0122: el botón de un aviso vale para todo el episodio real, no para un aviso

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde; prueba de dispositivo del almacén escrita y
  compilada, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Responsables de decisión: el propietario, que aprobó las seis reglas («Sí, corrígelas»); Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Las cifras son las de las reglas aprobadas (30 y 15 minutos, 54, 70, 80 y
  180 mg/dL); 54, 70 y 15 minutos ya estaban en el ADR 0087. `VALIDATION` sigue «pending»
- Fuente de Legacy: ninguna. `bolus_ai` ata la respuesta a un aviso: diferencia deliberada
- Modifica: ADR 0053 (qué pasa tras un botón) y ADR 0115 (respuesta al aviso adelantado). Sustituye la decisión del
  ADR 0114, cuyo paso `HypoRealert` queda dentro de este

## Contexto

El propietario notó que, tras «30 min», otra alarma volvía antes. Las pruebas lo reprodujeron: una sola lectura fuera
del umbral, retrasada o fallida cerraba el episodio, y al reabrirse se perdía la respuesta; y la respuesta era de un
aviso («Riesgo de hipoglucemia»), no de lo que estaba pasando (la bajada rápida, la baja y su recuperación).

## Decisión

Los avisos se agrupan en dos: **baja** (bajada rápida, aviso adelantado con ejercicio, riesgo de hipoglucemia y
recuperación) y **alta** (subida rápida, glucosa alta mantenida y revisión después de comer).

1. **«30 min»** son 30 minutos de silencio para todos los avisos del grupo, aunque la glucosa oscile o una lectura falte,
   llegue tarde o falle. Solo los rompe una lectura por debajo de 54 mg/dL.
2. Una bajada rápida, una subida o un aviso adelantado con ejercicio pospuestos que pasan a **riesgo de hipoglucemia**
   suenan **una vez**.
3. La **recuperación** durante la pausa se enseña sin sonido.
4. **«Entendido» o «Descartar» en una baja** aguanta hasta 15 minutos a 80 mg/dL o más sin caer. Antes vuelve a sonar por
   debajo de 54; a los 15 minutos si sigue por debajo de 70 sin haber subido; o si había remontado y vuelve a bajar de 70.
5. **«Entendido» o «Descartar» en una alta** aguanta hasta 30 minutos seguidos por debajo de 180 mg/dL. Una subida tras
   una comida da una sola alarma.
6. Una lectura que falta o falla **nunca cierra una baja**.

Además: «Descartar» una recuperación vale solo para esa; una baja nueva retira la recuperación anterior; y una respuesta
en Compañero no puede cruzarse con una evaluación.

### Cómo

- `CandidateGlucoseAlerts` no cambia de reglas, umbrales ni vectores: se parte en observar y entregar. `AlertEvents`, puro
  y con el reloj inyectado, usa la primera mitad y decide qué suena.
- `glucose-alerts.db` v2 (sin publicar todavía) lleva dos tablas de una fila, baja y alta, en lugar de la del ADR 0114.
  De v1 a v2 solo se añaden vacías.
- Lo que no se puede saber acaba el silencio, nunca lo alarga: estado perdido o ilegible, reloj atrasado, o más de 30
  minutos sin lecturas tras «Entendido» o «Descartar».
- Evaluar y contestar comparten un cerrojo, y antes de sonar se mira si sigue pendiente. Una respuesta que el almacén no
  pudo guardar espera en memoria y se guarda con el siguiente cambio; si el proceso muere antes, vuelve a sonar.
- «Sin sonido» es la misma notificación silenciada; no hay canal nuevo.

No es una entrada de ninguna dosis (`usableForTreatment = false`) y no concede autoridad de tratamiento.

## Casos que las reglas no decían

Se eligió siempre lo que no calla una baja. Quedan a la vista del propietario:

- **Fin de «30 min» con la baja presente**: suena ya, sin esperar a «Repetir urgentes cada». También sin lecturas nuevas.
- **Por debajo de 54 más de una vez**: suena una vez por cada caída por debajo de 54 (con 54 o más vuelve a contar). Con
  «Entendido» o «Descartar», además, a los 15 minutos si sigue por debajo de 54, haya subido o no. Con un segundo
  «30 min» pulsado ya por debajo de 54 no vuelve a sonar hasta que acaban.
- **Sube un poco y se queda**: cada vez que a los 15 minutos ha subido, empiezan otros 15 desde ese valor.
- **Más de 30 minutos sin lecturas** tras «Entendido» o «Descartar»: no se sabe si la baja acabó; si al volver hay baja o
  alta, suena. Es la pausa más larga aprobada, no una cifra nueva.
- **«Suena una vez»** es por el cambio a riesgo. Si nadie contesta esa alarma, se repite según «Repetir urgentes cada».
- **Recuperación tras «Entendido» o «Descartar»**: también sin sonido, porque la regla 4 dice cuándo vuelve a sonar.
- **«Entendido» en una bajada rápida**: el mismo final que una baja; el riesgo de hipoglucemia siempre suena.
- **Con ejercicio**: el aviso adelantado contestado aguanta hasta su propia remontada (105 u 85 mg/dL, ADR 0115). Acabada
  una baja a 80, solo el adelantado sigue contestado.
- **«Sin caer»** es no perder 0,5 mg/dL por minuto o más de una lectura a la siguiente, el límite que ya usa el aviso de
  recuperación.
- **Alta sin contestar**: una alarma y sus repeticiones. Si su aviso se retira y vuelve dentro de la misma alta, se enseña
  sin sonido. Tras «30 min» se repite según «Repetir importantes cada», como antes.

## Límites

- Una baja sin contestar que sale y entra del umbral puede volver a sonar, como antes, salvo dentro de una pausa.
- Una baja contestada y un sensor que no vuelve a dar lecturas no suena: de la falta de datos avisa «Lectura de glucosa
  retrasada», solo en «Muy pendiente».
- Un aviso contestado antes de actualizar suena una vez más si sigue presente: v1 no guardaba lo necesario.
- Si no se puede leer el almacén entero no hay avisos, como antes; Estado lo dice.

## Pruebas

`AlertOverlapTest` y `AlertOverlapAppTest` (los defectos del diagnóstico, ahora con lo aprobado; oscilación, lecturas
perdidas, ejercicio, dos hilos, reinicio, fallo al guardar y 3000 recorridos sintéticos), `AlertEventsTest` (cada regla en
su borde, reloj atrasado, estado perdido), los vectores de Legacy sin tocar, `GlucoseAlertServiceTest` y
`LocalBackupStoresTest` (v1 → v2). De dispositivo, sin ejecutar: `SqliteGlucoseAlertStoreDeviceTest`.
