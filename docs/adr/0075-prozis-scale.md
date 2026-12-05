# ADR 0075: Báscula Bluetooth Prozis

- Estado: aceptado (2026-12-05)
- Cubre: LF-022 (`docs/audit/legacy-functional-inventory.md`)
- Legacy auditado: `bolus_ai` `e48c4ab896751091f323379b17c6211aff793487`

## Contexto

En Next la báscula era una pantalla con dos botones «pendiente». En bolus_ai existe en dos sitios con el mismo
protocolo: la app Android (`android-companion/.../scale/ProzisScaleManager.kt`, `ScalePayloadParser.kt`) y la web
(`frontend/src/lib/bleScale.js`, `ScaleSection.jsx`, `ScalePage.jsx`, y dentro de `ScanPage.jsx`). El propietario
pidió el 2026-12-05 que Next tenga las mismas funciones: tara, solo pesar y el resto.

## Lo que hace Legacy (observado)

| Función | Fuente | Regla |
|---|---|---|
| Buscar y conectar | `ProzisScaleManager.connect`, `bleScale.connectScale` | dispositivo cuyo nombre empieza por `PROZIS`; sin emparejar; la búsqueda se abandona a los 15 s |
| Canal | ambos | servicio Nordic UART `6e400001-…`, escritura `6e400002-…`, notificaciones `6e400003-…` |
| Tara | `tare`, `markReady` | orden `st`; también sola al conectar («aunque marque cero no es real») |
| Flujo de peso | `startStream` | orden `gwc` tras la tara |
| Peso | `ScalePayloadParser.parse`, `handleNotifications` | dos últimos bytes, entero con signo big-endian, gramos enteros; válido de 0 a 2000 g; menos de 4 bytes no es peso |
| Peso estable | ambos | más de 5 pesos en el último segundo con diferencia de 3 g o menos |
| Usar peso | `ScaleSection.handleUseWeight` | los gramos pasan a Bolo como hidratos; apagado si no hay conexión o el peso es 0 |
| Báscula en Escanear | `ScanPage.jsx` | el peso que marca acompaña a la foto (`plate_weight_grams`) |
| Peso en la estimación | `vision.py::_build_user_prompt` (269-285), `estimate_meal_from_image` (146-147) | frases fijas con el peso; la referencia de tamaño pasa a «báscula», confianza alta |

Son contratos del aparato y constantes técnicas, no parámetros clínicos: un peso es una medida de comida.

## Decisión

1. **Módulo `shared/scale`** (sin dependencias, Android e iOS): el protocolo, la lectura del peso, la regla de peso
   estable y el estado de una sesión (`ScaleSession`). Vectores: los tres de `ScalePayloadParserTest` de Legacy,
   uno de ellos capturado de la báscula real.
2. **Adaptador Android** (`AndroidProzisRadio`) tras el puerto `ScaleRadio`, con la secuencia de Legacy. Solo
   Android 12 o posterior, con `BLUETOOTH_SCAN` (`neverForLocation`) y `BLUETOOTH_CONNECT`: sin permiso de
   ubicación. En un Android anterior se dice la causa (`scale.android.unsupported`). No se empareja nada en los
   ajustes del teléfono.
3. **Pantalla «Báscula»** y la misma tarjeta **dentro de Escanear**: estado, peso, «Conectar/Desconectar», «Tarar»,
   y dos usos del peso:
   - «Usar peso en Alimentos»: el peso es los gramos del alimento que se elija en la base de alimentos, que da sus
     hidratos (regla del ADR 0044). Con la báscula conectada, cada alimento abierto ofrece además «Usar el peso de
     la báscula», para pesar un ingrediente tras otro. Es un añadido de Next.
   - «Usar peso como hidratos en Bolo»: el botón de Legacy tal cual. Solo tiene sentido para algo que sea todo
     hidratos; el campo queda a la vista en Bolo y se puede corregir.
4. **Peso con la foto del plato**: con la báscula conectada, el peso que marque al pulsar «Enviar» va en la petición
   con las frases de Legacy, y la estimación queda con referencia «báscula», confianza alta. El prompt pasa a
   `meal-photo-prompt-v2` (ADR 0062).
5. **Nada se guarda ni se envía**: el peso vive en memoria; el adaptador no usa red, almacenamiento ni registro
   (`verify.ps1`). La conexión existe solo con Next en primer plano y termina al salir de la app.

## Diferencias con Legacy, a propósito

- **Peso fuera de rango o báscula callada**: Legacy sigue mostrando el último peso válido. Next no muestra ninguno
  (`scale.reading.out_of_range`) y, si pasan 3 s sin pesos, lo dice con los segundos (`scale.reading.stale`) y no
  deja usarlo. Los 3 s son un límite técnico de Next: la báscula da varios pesos por segundo.
- **Batería**: la web de Legacy lee el segundo byte como porcentaje; la app Android no lo lee, y en la trama
  capturada de la báscula real ese byte es `0x00`. Sin evidencia de que sea la batería, Next no la muestra.
- **Trama corta**: la web la ignora y la app Android la trata como fuera de rango. Next la ignora y no renueva el
  peso con ella.
- **Canal de escritura ausente**: Legacy sigue sin poder tarar; Next no conecta (`scale.channel.missing`).
- **Mi plato de Escanear** (`PlateBuilder`): Legacy resta del peso lo ya añadido al plato y lo nombra al modelo
  (`existing_items`). Next no tiene ese plato en Escanear (cada foto es un borrador, ADR 0062), así que el peso
  enviado es el que marca la báscula.

## iOS

Core Bluetooth cubre el mismo canal; el módulo compartido no cambia. iOS no pide permiso de ubicación para esto.

## Pruebas

- `ProzisScaleTest` (módulo): tramas de Legacy, rango, estabilidad, sesión, peso caducado.
- `ScaleScreenTest`: modelo y textos con una radio simulada. `WeighedPhotoTest`: el peso en la petición de los
  adaptadores y la referencia resultante.
- `ScaleDeviceTest` (Pixel, radio simulada): conectar, tarar, peso a Alimentos, peso a Bolo, causas y Escanear.
- La radio real solo se comprueba a mano con la báscula: `docs/validation/prozis-scale-2026-12-05.md`.

## Consecuencias

- La app pide dos permisos más (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`); `verify.ps1` y las pruebas de permisos los
  admiten y exigen `neverForLocation`.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.
