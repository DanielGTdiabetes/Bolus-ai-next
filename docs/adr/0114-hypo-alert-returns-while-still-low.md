# ADR 0114: el aviso de hipoglucemia vuelve si no remontas

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde; prueba de dispositivo del almacén escrita y
  compilada, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Responsables de decisión: el propietario, que eligió «Bajo 54 y a los 15 min» el 2026-12-25 y ese mismo día se quejó
  de que un aviso pospuesto vuelva antes de sus 30 minutos; Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. 54 y 70 mg/dL son los niveles 2 y 1 de hipoglucemia y 15 minutos la regla
  del 15, ya aprobados en el ADR 0087 (ADA 2026 §6, SEEN 2020). `VALIDATION` sigue «pending»
- Fuente de Legacy: ninguna. `bolus_ai` no vuelve a avisar tras un botón: diferencia deliberada
- Modifica: ADR 0053 (qué pasa tras pulsar un botón)
- **Sustituido el 2026-12-25 por el [ADR 0122](0122-an-answer-silences-the-whole-event.md)**, antes de publicarse: las
  dos reglas siguen, ahora para toda la baja y no para una apertura del episodio. `HypoRealert`, su prueba y su tabla ya
  no existen con ese nombre; lo que sigue es la decisión original

## Contexto

Tras «Entendido» o «Descartar», el riesgo de hipoglucemia no volvía a avisar mientras el episodio siguiera abierto,
aunque la glucosa siguiera bajando. Con «30 min» pasaba lo mismo mientras duraba la pausa.

## Decisión

- **a) Por debajo de 54 mg/dL**: una lectura nueva por debajo de 54 vuelve a avisar, una vez por episodio, con cualquier
  botón pulsado y también dentro de «30 min».
- **b) A los 15 minutos** de «Entendido» o «Descartar»: si la lectura actual sigue por debajo de 70 y no es más alta que
  la del momento del botón, vuelve a avisar. Pulsar otra vez empieza otros 15 minutos.
- **«30 min» son 30 minutos de silencio** para ese episodio: solo a) los rompe. Después sigue lo de antes.
- Solo cuentan lecturas medidas después de la conocida al pulsar y que los propios avisos no consideren retrasadas (hasta
  15 minutos). Sin dato o con dato viejo no vuelve: de eso ya avisa «Lectura de glucosa retrasada».
- El aviso que vuelve dice primero por qué. Vale igual para el normal, la pantalla completa y la alarma insistente, de
  día y en el descanso.

Va en un paso puro alrededor del motor (`HypoRealert`): solo devuelve el episodio a «pendiente» antes de la evaluación
de siempre. `CandidateGlucoseAlerts`, sus umbrales y sus vectores de Legacy no cambian. `glucose-alerts.db` pasa a v2
con una tabla de una fila: la última lectura, la del botón y si ya se usó el aviso por debajo de 54.

No es una entrada de ninguna dosis (`usableForTreatment = false`) y no concede autoridad de tratamiento.

## Límites

- a) es literal: si ya estabas por debajo de 54 al pulsar, la siguiente lectura por debajo de 54 vuelve a avisar, una vez.
- Lo recordado pertenece a una apertura del episodio. Si el episodio se resuelve y se reabre (una lectura que roza el
  umbral), se empieza de cero: la reapertura avisa como antes de este ADR y a) vuelve a estar disponible. Esa reapertura
  ya anulaba la pausa de «30 min» antes de este cambio; se estudia aparte y aquí ni se corrige ni se empeora.
- Un episodio contestado antes de actualizar no tiene lectura del botón: solo se le aplica a).

## Pruebas

`HypoRealertTest` (cada botón, una vez por episodio, silencio en «30 min», dato viejo o ausente, resuelto y reabierto,
mismo resultado que sin la regla), los vectores de Legacy sin tocar, `GlucoseAlertServiceTest` y `LocalBackupStoresTest`
(migración v1 → v2). De dispositivo, sin ejecutar: `SqliteGlucoseAlertStoreDeviceTest`.
