# ADR 0123: las noches de la basal tras un cambio de zona horaria

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde;
  pruebas de dispositivo escritas, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Fase y criterio de aceptación: LF-016 (basal) del inventario funcional
- Responsables de decisión: el propietario. Al hallazgo del ADR 0120 respondió
  «Sí, añádelo. Guardo los cambios de zona y esas noches dejan de contar para la
  basal». Claude, lo técnico
- Evidencia clínica requerida: ninguna. No añade cifras: decide qué noches se
  pueden leer; los umbrales y mínimos de cada función no cambian
- Fuente de Legacy: ninguna; `bolus_ai` no registra la zona del móvil
- Modifica: ADR 0096 (aviso y sugerencia) y, para las mismas noches, ADR 0049
  («Impacto cambios») y ADR 0054 («Estado basal»). Corrige el «Hallazgo sin
  corregir» del ADR 0120. Usa: ADR 0070 (copia local)

## Contexto

Una noche es de 00:00 a 06:00 en la zona del móvil **de ahora**, también para
los días pasados. Al aterrizar en Nueva York, una hipoglucemia de las 10:00 de
Madrid se leía como de las 04:00 y podía salir «bajar 2 U» sin que hubiera
habido hipoglucemia de noche.

## Decisión

### 1. Qué se guarda

`phone-zones.db` v1: una fila por cada zona en la que se ve el móvil, con el
instante de la **primera comprobación en ella** y el de la **última en la
anterior**. El cambio ocurrió entre las dos; no se supone cuándo. Las filas no se
modifican ni se borran (disparadores). El instante de la última comprobación va
en una tabla de una sola fila que solo avanza, para no escribir una fila cada
5 minutos; cada cambio lo copia. Solo hay nombres de zona e instantes.

### 2. Qué noches cuentan

`BasalNightZones` (`shared/basal-log`), pura: una noche cuenta si durante
**toda** ella el móvil estuvo en una zona con el mismo desfase que la de ahora.

- La noche que toca el intervalo entre las dos comprobaciones no cuenta.
- Madrid y París, o los dos cambios de hora del año, no son un cambio.
- De vuelta a casa cuentan otra vez las noches pasadas enteras allí, también las
  de antes del viaje.
- Una zona que la plataforma no conoce solo es igual a sí misma.
- Se compara siempre con la zona de ahora: si el cambio no se pudo anotar, las
  noches tampoco cuentan.

### 3. Qué hace cada función

Una noche sin lecturas sigue siendo una noche sin lecturas; lo que sigue vale
para las que las tienen y no cuentan.

| Función | Cuándo dice «Sin calcular por cambio de zona» |
|---|---|
| «Estado basal» | No queda ninguna noche que cuente en sus 3 días, aunque haya glucosas al levantarse: sin las noches, «Basal OK» callaría una hipoglucemia |
| Su aviso | Igual; no avisa, y no abre ni cierra ningún episodio |
| «Sugerir ajuste de la basal» | Falta la última noche, o una de las 3 que pide para subir. Una glucosa al levantarse por debajo de 70 mg/dL sigue sugiriendo bajar: no depende de la noche |
| «Impacto cambios» | Alguna de las noches que compara no cuenta: esa función toma una noche ausente por una noche sin hipoglucemia, así que no se puede quitar sin más |

Ningún mínimo ni margen es nuevo. «Impacto cambios» de un cambio de dosis
anterior al viaje queda sin calcular hasta volver a la zona de entonces o hasta
que un cambio de dosis posterior tenga su periodo entero en la zona nueva.

### 4. Orden

La zona se anota en la misma llamada que da las noches (`PhoneZones.observe`):
primero anota y después lee, así que ninguna evaluación se adelanta. Lo usan el
pase del aviso, que corre con cada lectura de Dexcom y al abrir Next, la pantalla
Basal y «Evaluar». `verify.ps1` comprueba que no haya otro camino.

### 5. Registro ausente o ilegible

Sin registro todavía (la primera vez) se empieza y todo se lee como hasta ahora.
Uno ilegible, incoherente o de otra versión, o que no se puede empezar, deja las
funciones sin calcular con su causa; nunca se supone que no hubo cambio.

### 6. Copia local

Va en la copia: las lecturas restauradas necesitan la zona en que se tomaron. El
móvil restaurado se compara con ella en la primera comprobación, y en otra zona
esas noches no cuentan. Como Next lo escribe solo con abrirse, sus filas no hacen
que un móvil nuevo «ya tenga datos» (`selfWritten` en `BackupRegistry`) y el de la
copia lo sustituye.

## Límites

- Los viajes anteriores a esta versión no se pueden detectar, ni la zona de las
  noches de una copia hecha antes de ella.
- Un viaje de ida y vuelta sin que Next se abra ni reciba lecturas no se ve.
- El móvil cambia de zona cuando el sistema lo hace, no al cruzar la frontera.
- Si el reloj del móvil se adelantó y se corrigió después, la última
  comprobación queda en el futuro: tras un cambio de zona pueden no contar noches
  de más hasta esa fecha.

## Quién más usa esas noches (no cambia)

- **Historial de 14 días** de Basal: relee las noches con la zona de ahora y
  puede escribir «noche con hipo» por una hipoglucemia de día.
- **Resumen de la noche:** solo la última noche terminada, en la zona de ahora;
  tras el viaje mezcla las dos.
- **Glucosa al levantarme:** es un valor anotado con la fecha local de entonces;
  no se relee. La siguen usando «Estado basal», su media y el aviso de tres
  mañanas altas, la sugerencia e «Impacto cambios».

Bolo, Autosens y el motor no leen este registro. No aprueba reglas clínicas ni
concede autoridad de tratamiento (`usableForTreatment` sigue en `false`).

iOS: la regla es del módulo compartido; el adaptador necesitará su registro y la
zona del sistema.

## Pruebas

- `BasalNightZonesTest` (compartida): sin cambio, antes, en y después del
  intervalo, ida y vuelta, mismo desfase, zona desconocida, cambio sin anotar,
  reloj atrasado, y las tres reglas con noches que no cuentan.
- `NightZonesAppTest`: la hipoglucemia de las 10:00 de Madrid leída en Nueva
  York, Madrid → Nueva York → Madrid, París y el cambio de hora, registro
  ilegible, primera vez, móvil restaurado y resultados iguales sin cambio.
- `LocalBackupStoresTest`: ida y vuelta del registro y su sustitución al restaurar.
- `SqlitePhoneZoneStoreDeviceTest` y `BasalStatusDeviceTest` (Pixel, sin ejecutar).
