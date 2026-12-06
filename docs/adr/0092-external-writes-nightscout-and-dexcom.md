# ADR 0092: escritura externa en Nightscout y en Dexcom

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM y `verify.ps1`
  en verde; comprobación en el Pixel pendiente, ver «Comprobación en el móvil»)
- Fecha: 2026-12-06
- Fase: relevo de la escritura externa (AGENTS.md §7)
- Responsables de decisión: el propietario, que pide el relevo; Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Se envía lo que la persona anotó;
  el motor, sus reglas y `usableForTreatment = false` no cambian
- Fuente de Legacy: `DanielGTdiabetes/bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487` (rutas en «Contratos»)
- Inventario: LF-023 (Nightscout) y LF-031 (eventos en Dexcom)
- Relacionado: ADR 0028, 0037, 0045 y 0046 (registros de dosis, comidas y
  basal), ADR 0038 (bolo dual), ADR 0032 y 0062 (límite de red), ADR 0065
  (Estado), ADR 0070 (copia local), ADR 0078 (textos)

## Decisión del propietario

El 2026-12-06:

> «Voy a proceder a parar el contenedor del NAS de bolus_ai y parar el servicio
> de Render. Procede a hacer la conexión con Nightscout y la escritura en Dexcom
> para sustituir a bolus_ai.»

> «Recuerda que la basal también se escribe en Dexcom, puedes comprobar bolus_ai
> cómo lo hace, paro los contenedores cuando me avises.»

Y, para las anotaciones anteriores al encendido:

> «¿se puede hacer la prueba con la comida de hoy que no está guardada en Dexcom
> (ha sido bolo doble con pizza Domino's)?»

Autoriza el relevo de la escritura externa previsto en AGENTS.md §7 y en «Uso en
paralelo sin bloqueos de pantalla»: desde que el propietario enciende cada
interruptor, Next es quien escribe en Dexcom y en Nightscout; `bolus_ai` deja de
hacerlo al pararse. No aprueba reglas clínicas ni concede autoridad de
tratamiento: el motor no cambia y sus resultados siguen marcados como no
utilizables para tratamiento.

## Exclusión mutua

Nunca dos escritores a la vez (§7). La exclusión se hace por tiempo:

- todos los interruptores nacen **apagados** y lo siguen tras restaurar una copia
  (sus ajustes no entran en la copia, ver «Persistencia»);
- al encender un interruptor y pulsar «Guardar» se guarda ese instante; solo las
  anotaciones con hora igual o posterior se envían solas. Lo anterior lo escribió
  `bolus_ai` o se envía **a mano**, anotación por anotación;
- el propietario para `bolus_ai` antes de encender los interruptores. Next no
  puede comprobarlo: es parte del procedimiento («Comprobación en el móvil»).

## Arquitectura

- `shared/external-sync` (KMP, puro, sin plataforma ni red): planificador de la
  cola de envíos, contratos de Dexcom y Nightscout, JSON propio y subida de
  glucosa. Recibe los registros ya leídos y devuelve entregas; no envía nada.
- `android/app/.../externalsync`: un hilo propio (`ExternalSync`), la tienda de la
  cola (`external-sync.db` v1), los ajustes (`KeystoreExternalSettingsStore`), el
  emisor del broadcast (`DexcomEventEmitter.kt`, el único que se dirige a la app
  de Dexcom) y el transporte (`NightscoutTransport.kt`, la única clase nueva que
  abre conexiones). La lectura de registros y lecturas es de solo lectura
  (`ExternalSyncSources.kt`).
- Los registros de dosis, comidas, planes duales y basal no saben nada de esto:
  la cola se **deriva** de ellos en cada pasada. Ningún registro, motor ni camino
  local espera a un envío.

### Cola derivada e idempotencia

Cada entrega tiene clave estable `<destino>:<id de la anotación>:<tipo>`
(`dexcom:…:rapid|basal|carbs`, `nightscout:…:treatment`). Estados: pendiente, en
espera (con causa), enviando, enviada, reintento (con hora), atención, caducada,
cancelada, retirando (Nightscout) y retirada. Se guarda «enviando» antes de
enviar y el resultado después:

- Dexcom: un broadcast no tiene respuesta. Si el proceso muere entre medias, la
  entrega queda en **atención** («no se sabe si llegó; compruébalo en la app de
  Dexcom antes de reintentar») y nunca se reenvía sola.
- Nightscout: se reenvía el mismo cuerpo. Nightscout guarda los tratamientos por
  `created_at` y `eventType` (supuesto declarado, ver «Puntos abiertos»).
- Reintentos: de 1 min a 1 h; solo se reintenta lo reintentable (red, 5xx,
  tiempo agotado). Un 401/403 o un 4xx quedan en atención con su causa.

### Disparadores

Pasada con 2 s de espera tras cada lectura del registro de dosis o de comidas
(sigue a cada anotación), cada anotación de basal (`SchedulingBasalLog`), cada
lectura de Dexcom recibida y al abrir Next. No hay alarma propia: las lecturas
cada 5 min y la apertura traen los reintentos. Nada se ejecuta durante la
instrumentación (`ExternalSyncGuard`).

## Contratos

### Dexcom (LF-031)

`android-companion/src/main/java/org/bolusai/companion/dexcom/DexcomEventWriter.kt`:
intent explícito `setClassName("com.dexcom.g7", "com.bolusai.EventInjectorReceiver")`,
acciones `com.bolusai.ADD_INSULIN_EVENT` y `com.bolusai.ADD_MEAL_EVENT`, extras
`insulinType` (String, `FAST_ACTING` o `LONG_ACTING`), `insulinUnits` (Double),
`carbs` (Int), `timestamp` (Long, ms de la anotación) y `glucose` (Double,
1–400); disponibilidad con `queryBroadcastReceivers(…, MATCH_DEFAULT_ONLY)`
(Next ya declara `QUERY_ALL_PACKAGES`). Como Legacy: una lectura de glucosa a
15 minutos o menos de la anotación, nada de más de 48 h, hidratos redondeados a
gramos y solo desde 1 g.

- Insulina rápida: cada dosis en vigor del registro de dosis; las dos partes de
  un bolo dual son dos dosis y van como dos anotaciones.
- Insulina lenta: cada dosis de basal (`backend/app/api/integrations.py::_dexcom_event_from_basal`).
- Hidratos: cada comida anotada.
- Una anotación anulada o corregida antes de enviarse no se envía (o se envía la
  corregida); si ya se envió, Dexcom no permite cambiarla: queda dicho en su línea.

### Nightscout (LF-023)

`backend/app/services/nightscout_client.py` (`upload_treatments`,
`delete_treatment`, `upload_sgv`, `get_status`), `backend/app/services/treatment_logger.py::log_treatment`,
`backend/app/api/integrations.py` (subida de la glucosa del compañero):

- cabecera `API-SECRET` con el SHA-1 del secreto; `POST /api/v1/treatments` con
  una lista; el `_id` devuelto se guarda para poder borrar;
- una dosis con su comida es un `Meal Bolus` con insulina, hidratos, grasa,
  proteína y fibra; una dosis sola o la segunda parte de un dual es un
  `Correction Bolus` (la segunda con la nota `Bolo Dividido (Parte 2)`); una
  comida sin dosis en vigor es un `Meal Bolus` con 0 U;
- anular: `DELETE /api/v1/treatments/<_id>`; corregir: borrar y enviar el nuevo;
- la basal nunca va a Nightscout (como Legacy);
- glucosa: `POST /api/v1/entries` en lotes de hasta 288, la más antigua primero,
  solo lo aceptado con 2xx; antes, `GET /api/v1/entries/sgv.json` del intervalo
  para no duplicar (como Legacy); `device` = «Dexcom G7 via Bolus AI»; dirección
  solo cuando la lectura la trae. Se suben las lecturas desde el encendido de
  «Enviar glucosa», como mucho 48 h atrás, y se recuerdan las confirmadas. Diagnóstico
  y Estado dicen cuántas esperan y desde cuándo. Nunca bloquea nada.

### Red

La configuración de red de la app no confía en ninguna autoridad salvo para
MyFitnessPal (ADR 0032). Esta conexión, y solo ella, lleva su propia confianza:
las autoridades que trae el sistema (alias `system:` de `AndroidCAStore`), nunca
las añadidas por el usuario u otras apps. La verificación del nombre del
servidor es la de la plataforma; ningún error de certificado se pasa por alto;
sin redirecciones, sin caché, sin registro. HTTP sin cifrar solo a un servidor
comprobado de la red local (como el ADR 0062). `verify.ps1` comprueba la forma
exacta.

## Envío a mano

Petición del propietario: lo anotado antes del encendido se puede enviar desde
Historial o Basal con «Enviar a Dexcom» o «Enviar a Nightscout», con el
interruptor correspondiente encendido. Crea la misma clave que un envío
automático: un segundo toque encuentra la misma entrega y no crea nada. Las
reglas de Dexcom se aplican igual (lectura a 15 min, 1–400 mg/dL, 48 h); si no
se cumplen, se dice la causa y no se envía. Un bolo dual se envía como sus dos
partes, cada una desde su línea. Pruebas: `DexcomPlannerTest` y
`NightscoutPlannerTest` (envío a mano, segundo toque idempotente, rechazo con
causa).

## Pantallas

- Ajustes → Nightscout: dirección, API secret de solo escritura («Borrar el API
  secret»), «Enviar bolos y comidas», «Enviar glucosa», «Guardar» y «Probar
  conexión». Encender un interruptor exige dirección y secreto.
- Ajustes → Dexcom, bajo el estado de las lecturas: «Anotar en Dexcom» con
  «Insulina rápida», «Insulina lenta» e «Hidratos», si la app de Dexcom puede
  recibir anotaciones y «Guardar».
- Historial y Basal: bajo cada anotación, dónde fue y cuándo, la causa si espera
  y «Reintentar» o «Enviar a …» cuando hay algo que hacer.
- Estado: «Anotaciones en Dexcom», «Bolos y comidas en Nightscout» y «Glucosa en
  Nightscout». Diagnóstico: esas líneas y cada entrega no resuelta con su clave.

## Persistencia y copia

`external-sync.db` v1 (esquema congelado) entra en la copia local: un móvil
restaurado no vuelve a enviar lo enviado. Los ajustes (`external-sync`, con el
secreto cifrado por una clave del Keystore que no sale del móvil) quedan fuera:
tras restaurar, todo está apagado hasta que se encienda de nuevo.

## Divergencias declaradas de `bolus_ai`

1. Dexcom: los hidratos se deduplican por anotación, no por gramos en 45 min; la
   glucosa es la lectura más cercana a 15 min o menos, no la última anterior.
2. Dexcom, basal: la hora es la de la dosis puesta, no la de creación de la fila.
3. Nightscout: `enteredBy` = `BolusAI-Next`, no `BolusAI`, para distinguir lo
   escrito por Next.
4. Nightscout: el tratamiento no lleva la glucosa del cálculo.
5. Nightscout: corregir es borrar y enviar de nuevo, no `PUT`.
6. Nightscout, glucosa: sin dirección cuando la lectura no la trae (Legacy pone
   un valor por defecto).
7. Solo se envía desde el encendido; lo anterior, a mano.

## Puntos abiertos

- Respuesta perdida en Nightscout: se reenvía el mismo cuerpo confiando en que
  Nightscout no duplica por `created_at` y `eventType`; si una versión lo
  duplicara, quedaría un tratamiento repetido. Se comprueba en el Pixel.
- Solo API secret (sin tokens de acceso de Nightscout).
- Un tratamiento enviado sin `_id` en la respuesta no se puede borrar desde Next:
  su línea lo dice («Nightscout no devolvió su identificador…»).
- La segunda parte de un dual se reconoce cuando su plan se cierra; la espera de
  2 s suele bastar, y si no, la pasada siguiente la corrige.

## Alternativa iOS

El planificador es KMP y se reutiliza. iOS no permite el broadcast a la app de
Dexcom: la escritura en Dexcom queda como limitación conocida de iOS; Nightscout
usaría `URLSession` con la confianza del sistema.

## Comprobación en el móvil

1. Instalar; comprobar en Estado que los tres elementos dicen «Apagado.».
2. El propietario para el contenedor de `bolus_ai` en el NAS y el servicio de
   Render.
3. Ajustes → Nightscout: dirección y API secret, «Probar conexión» → «Nightscout
   responde…»; encender y «Guardar».
4. Ajustes → Dexcom: comprobar «La app de Dexcom de este móvil puede recibir
   anotaciones»; encender lo deseado y «Guardar».
5. Anotar una dosis pequeña de prueba con comida; en Historial ver «Dexcom:
   anotado a las …» y «Nightscout: enviado a las …»; comprobarlo en la app de
   Dexcom y en Nightscout. Anularla y ver que se borra de Nightscout.
6. Comida anterior al encendido (la pizza): «Enviar a Dexcom» en cada parte y en
   la comida; un segundo toque no crea nada.
7. Basal: anotar y ver «Dexcom: anotado…»; en Nightscout no aparece.
8. Estado → «Glucosa en Nightscout»: sin lecturas pendientes tras unos minutos.
