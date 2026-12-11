# ADR 0062: Estimar hidratos desde una foto del plato — puerto común y tres proveedores

- Estado: **aceptado e implementado el 2026-12-05; probado solo con respuestas sintéticas**
- Fecha: 2026-12-05
- Fase y criterio de aceptación: cobertura de LF-013 y de la fila «Estimar
  hidratos desde una foto del plato» del
  [inventario funcional](../audit/legacy-functional-inventory.md)
- Responsables de decisión: el propietario (proveedor por defecto, modelo
  preseleccionado, claves por proveedor, pluma como referencia; 2026-12-05);
  Claude lo técnico (delegación de 2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. La estimación es un dato
  de un tercero que rellena un borrador revisable; `usableForTreatment = false`
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura
  ([fuentes](../LEGACY_SOURCE_MAP.md), §26)

## Contexto

`bolus_ai` estima los hidratos de una foto en dos sitios: la web (`ScanPage`,
`POST /api/vision/estimate`) y el bot de Telegram (`handle_photo`). Next debe
conservar la capacidad (AGENTS.md, «Cobertura funcional de la sustitución»)
sin servidor propio: el móvil habla directamente con el proveedor que el
usuario elige y escribe la clave en Ajustes.

## Qué hace Legacy (SHA `e48c4ab8`)

- `backend/app/services/vision.py::PROMPT_SYSTEM` (líneas 16-54): papel de
  nutricionista, foco Warsaw en grasa y proteína, **bloque del marcador
  fiducial** (líneas 27-33: pluma de insulina roja estilo NovoPen Echo Plus,
  «exactly 16.5 cm (165 mm)», solo si se ve entera y en el mismo plano, baja
  confianza si la perspectiva es dudosa, no suponer nunca un peso), densidad de
  dulces navideños (líneas 35-36), esquema JSON con `items`, `carbs_range_g`,
  `fat_score`, `slow_absorption_score`, `reference{used,type,confidence,
  pen_fully_visible,same_plane_confidence}` y `needs_user_input`; «Be
  conservative» (línea 53).
- `_build_user_prompt` (líneas 256-290): pide un intervalo honesto y buscar
  primero un peso explícito, «a fully visible 16.5 cm red insulin pen» o un
  plato conocido.
- `_safe_json_load` y `_parse_estimation_data`: lectura tolerante (quita
  vallas de Markdown, busca llaves), suma de hidratos, márgenes, referencia
  inválida → `none`/`low`.
- `app/models/vision.py`: `FoodItemEstimate.fat_g/protein_g/fiber_g` valen
  `0.0` por defecto; `reference_type` admite `scale|insulin_pen|plate|none`.
- `_estimate_with_openai`: `chat.completions`, `response_format
  json_object`, `temperature 0`, `gpt-4o` por defecto; desde `7c11f29`
  (2026-11-03) el camino normal es Gemini.
- `app/api/vision.py::estimate_from_image`: tras estimar **calcula el bolo**
  (`calculate_bolus_v2`, `calculate_extended_split`).
- `app/bot/ai.py::analyze_image` + `app/bot/service.py::handle_photo` (línea
  1785): envía `FOOD_VISION_PROMPT` (= `PROMPT_SYSTEM`) **y** un segundo texto
  en español con otro esquema (`alimentos[{nombre,g_carbo,confianza}]`,
  `total_carbs`, `consejo`); solo lee ese segundo esquema, ignora la
  referencia y la pluma, `total_carbs` ausente vale 0 y, si no entiende la
  respuesta, enseña el texto crudo; el botón «Calcular para Xg» lleva al bolo.
- `frontend/src/pages/ScanPage.jsx` (líneas 100-118): añade el resultado al
  plato con `visionReference = reference_type`.
- Historia: `aa506a7` (2026-08-07) introdujo las condiciones de la pluma y el
  objeto `reference` (y quitó «mention in assumptions that you used the pen»);
  `e8da41a` añadió la densidad de dulces.

### Divergencias registradas

1. **Bot y web piden dos esquemas distintos en la misma petición**; la web lee
   el inglés con referencia, el bot el español sin ella. Next usa un único
   esquema estricto con referencia para los tres adaptadores.
2. **El bot ignora la pluma**: la web la muestra como `visionReference`. Next
   la muestra junto a la estimación y la anota en el borrador.
3. **Ausente es cero en Legacy** (`fat_g`, `protein_g`, `fiber_g` = `0.0`,
   `total_carbs` por defecto 0). En Next un nutriente no dado es
   **desconocido** y el borrador lo deja sin dato (AGENTS.md §3).
4. **Legacy calcula el bolo con la estimación** (web) o lo ofrece en un botón
   (bot). Next no calcula: rellena un borrador que el usuario revisa en
   Comidas y solo después puede elegir para Bolo.
5. **Lectura tolerante en Legacy** (vallas Markdown, texto alrededor). Next
   rechaza cualquier cosa que no sea exactamente el JSON pedido
   (`photo.response.not_json`, `photo.response.schema`).

## Decisión

### 1. Puerto común y contrato estricto (`shared/meal-photo-estimate`)

Módulo KMP autocontenido, sin dependencias nuevas ni de plataforma:

- `MealPhotoEstimator.estimate(PlatePhoto): EstimateResult` (aceptado o
  rechazado con `EstimateFailure`, código estable, estado HTTP y un detalle
  que es siempre un código, nunca texto del proveedor).
- `MealPhotoEstimate`: lista no vacía de `EstimatedFood` (nombre, cantidad en
  texto libre, hidratos obligatorios, fibra/grasa/proteína `Grams.Known` o
  `Grams.Unknown`), `SizeReference` (pluma, plato, báscula, ninguna o
  **desconocida** si la respuesta no lo dice; confianza y «pluma entera» solo
  si se dan) y `EstimateProvenance` (proveedor, modelo pedido, modelo que
  responde, versión del prompt). `usableForTreatment` es siempre `false`.
- `EstimateResponse.read`: JSON RFC 8259 propio y estricto (sin claves
  duplicadas, sin texto alrededor); claves extra, tipos erróneos, negativos,
  más de tres decimales, más de 40 alimentos o textos vacíos/largos se
  rechazan; nada llega al borrador.

### 2. Prompt común con la pluma de Legacy

`EstimatePrompt` (`meal-photo-prompt-v1`; `v2` desde el ADR 0075, que añade el peso de la báscula a la petición; `v3` desde el ADR 0094, que añade el comentario de la foto; `v4`, hidratos sin fibra) es el mismo para los tres
adaptadores. Conserva **literalmente** el bloque de la pluma de
`PROMPT_SYSTEM` (líneas 28-33, «16.5 cm (165 mm)» es un literal de Legacy, no
una medida nueva) y la frase de `_build_user_prompt` (línea 259). No incluye
Warsaw, `fat_score`, la densidad de dulces, intervalos ni `needs_user_input`;
pide nombres en español y `null` en lugar de `0`. `EstimatePromptTest`
preserva la instrucción de la pluma y comprueba que no aparece ningún otro
número.

### 3. Tres adaptadores sobre HTTP propio

Sin SDK (el núcleo es código común KMP y los SDK oficiales son de JVM o de
servidor): el adaptador construye la petición y lee la respuesta; un
`PhotoTransport` de plataforma la envía.

- **Anthropic** (`AnthropicEstimator`, Messages API, `anthropic-version
  2026-10-21`): imagen en base64, salida estructurada
  `output_config.format = json_schema`; `stop_reason` `refusal` → `REFUSED`,
  `max_tokens` → `TRUNCATED`; 401/403/404/413/429/500/504/529 con su causa.
- **OpenAI** (`ChatCompletionsEstimator`, Chat Completions): `image_url` con
  URL de datos, `response_format json_schema` estricto,
  `max_completion_tokens`; `refusal`/`content_filter` → `REFUSED`, `length` →
  `TRUNCATED`; 429 de cuota (`insufficient_quota` y similares) distinto de 429
  de ritmo.
- **Compatible con OpenAI**: mismo formato contra la dirección base que
  escribe el usuario; clave opcional.

### 4. Red

- HTTPS solo a `api.anthropic.com` y `api.openai.com`
  (`ProviderEndpoints.httpsHosts`), puerto 443, sin redirecciones, con el
  cliente de la plataforma. `network_security_config.xml` añade un segundo
  `domain-config` con esos dos nombres exactos (sin subdominios, sin texto
  claro, autoridades del sistema). `MealPhotoNetworkSecurityConfigTest` y
  `verify.ps1` los mantienen iguales a `ProviderEndpoints`.
- HTTP en claro solo para el adaptador compatible y solo a la dirección que
  declara el usuario: el nombre se resuelve y **todas** sus direcciones deben
  ser locales (`LocalNetwork`: loopback, RFC 1918, enlace local, ULA IPv6);
  el socket se conecta a una dirección comprobada; códec HTTP/1.1 común
  (`Http11`). HTTPS para el compatible no se admite (la configuración base no
  confía en nadie) y se dice como causa.
- `AndroidPhotoTransport` es, con la sesión de MyFitnessPal, la única clase
  que abre conexiones (`verify.ps1`); no reintenta ni registra nada.
- El permiso `INTERNET` ya existía (ADR 0032); no se añade ningún permiso.

### 5. Ajustes como formulario (ADR 0034) y claves por proveedor

Decisiones del propietario del **2026-12-05**:

- **Anthropic** es el proveedor preseleccionado, con el modelo
  **`claude-opus-5-5`** escrito y editable. OpenAI y compatible empiezan con
  el modelo en blanco.
- Ningún proveedor funciona hasta que el usuario escribe su clave; la pantalla
  dice «falta la clave de API de este proveedor» (`photo.config.no_key`). No
  hay clave por defecto, de prueba, de archivo, de compilación ni OAuth: solo
  el formulario.
- Cada proveedor guarda su clave y su modelo (y el compatible su dirección);
  cambiar de proveedor no borra ni mezcla nada. Campo de contraseña que admite
  pegar, excluido del autorrelleno; una clave guardada no se vuelve a mostrar:
  solo «Clave guardada (…XXXX)», con opción de sustituirla o borrarla. Un
  único «Guardar».

`KeystorePhotoSettingsStore` cifra cada clave con AES-GCM bajo una clave del
Android Keystore que no sale del dispositivo; las preferencias están fuera de
copias y transferencias (`allowBackup=false`, reglas de extracción ya
existentes). `ApiKey`, `KeyChange`, `KeyRead` y los campos del formulario
ocultan la clave en `toString`; ningún código de error lleva texto del
proveedor (que puede repetir parte de la clave).

### 6. Pantalla Escanear

- Selector de fotos del sistema (`PickVisualMedia`): sin permiso y sin
  `ContentProvider` propio (ADR 0017).
- La foto se reduce en memoria (lado mayor 1568 px, JPEG 85, sin metadatos
  originales; Android 9+ aplica la orientación). Sale del móvil solo al pulsar
  «Enviar», una vez, al proveedor de Ajustes, y se borra al llegar la
  respuesta o al salir de la pantalla.
- Se muestran total, referencia de tamaño (pluma, plato, báscula, ninguna o
  «el modelo no lo indica»), alimentos con «sin dato» y procedencia.
- «Pasar a borrador» crea `photo:<id>` en Comidas (idempotente por respuesta)
  con nombre «Foto · proveedor · fecha», alimentos y notas con origen,
  proveedor, modelo, versión del prompt, referencia e instante. No calcula ni
  elige para Bolo.
- **Modificado el 2026-12-11** (informe del propietario tras probar foto y
  báscula en el Pixel: «no he podido enviar la comida a la calculadora del
  bolo, solo me indicaba guardar en borrador»; Bolo seguía con el desayuno
  elegido antes): «Usar en el bolo» guarda el mismo borrador `photo:<id>`, lo
  elige para Bolo y abre Bolo, como «Usar en el bolo» de Comidas. La comida
  elegida se ve en Bolo con sus valores y «Editar» antes de calcular. No cambia
  nada más: un nutriente sin dato sigue desconocido, un fallo al guardar no
  elige nada (Bolo conserva la comida que tenía) y dice su código, la misma
  respuesta no crea un segundo borrador y el motor no cambia. «Pasar a
  borrador» sigue igual.

### 7. iOS

Comunes y reutilizables: contrato, prompt, esquema, adaptadores, códec,
política de red local, formulario y casos de uso. Específico de Android, con
su alternativa:

| Android | iOS |
| --- | --- |
| Android Keystore + preferencias | Keychain (`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`) |
| `PickVisualMedia` | `PHPickerViewController` |
| `HttpsURLConnection` + configuración de seguridad de red | `URLSession` + ATS con `NSExceptionDomains` limitado |
| socket a dirección local | `NWConnection`; permiso de red local (`NSLocalNetworkUsageDescription`) |
| `ImageDecoder`/`BitmapFactory` | `UIImage`/`ImageIO` |

### Dependencias

Ninguna nueva: `androidx.activity` (selector) y `androidx.core` ya estaban; la
lectura de la orientación EXIF en Android 8 no justifica
`androidx.exifinterface`, y la de la plataforma tiene fallos de seguridad
conocidos (lint), así que en Android 8 la foto se envía como está guardada.

## Pruebas

- `shared/meal-photo-estimate` (JVM): contrato, códec, prompt y esquema,
  Anthropic (imagen, salida estructurada, 401, 429, 529, tiempo agotado,
  rechazo, truncado, fuera de esquema, texto fuera del JSON, pluma y sin
  referencia), Chat Completions (cuota frente a ritmo, rechazo, compatible sin
  clave y con dirección local), HTTP/1.1, ajustes y formulario (clave por
  proveedor, cambiar y volver conservando ambas, borrar una, ninguna en
  textos). Todas con transporte falso y respuestas sintéticas.
- App (JVM): borrador desde una estimación, textos de cada causa, clave nunca
  visible, configuración de seguridad de red, tamaño de la foto.
- Dispositivo (escrita, **no ejecutada**): `MealPhotoDeviceTest`.

**No se ha probado con ningún proveedor real** ni en el Pixel: ni una clave
real, ni una foto real, ni la latencia, ni el Keystore del teléfono.

## Decisiones pendientes del propietario

1. **Cámara dentro de Next**: a) excepción al ADR 0017 para un
   `FileProvider`; b) `MediaStore` con elemento pendiente; c) CameraX con
   permiso `CAMERA`; d) seguir solo con el selector. **Resuelta** el
   2026-12-07 con c) y la foto en memoria ([ADR 0094](0094-scan-camera-and-meal-note.md)).
2. **Fibra**: ¿los hidratos que devuelve el modelo incluyen la fibra (como en
   EE. UU.) o no (como en la UE)? El prompt no lo fija; hoy se piden por
   separado. **Resuelta** el 2026-12-07: sin fibra, como en la UE
   (`meal-photo-prompt-v4`, [ADR 0094](0094-scan-camera-and-meal-note.md) §5).
3. **Dulces navideños**: ¿conservar la densidad de Legacy (50-60 g/100 g) en el
   prompt? Hoy no está.
4. **Intervalo por alimento** (`carbs_range_g` de Legacy): ¿mostrarlo?
5. **Tailscale** (100.64.0.0/10) como red local del compatible: hoy no.
6. **HTTPS para el compatible** (certificado propio): hoy no.
7. **Rechazo del modelo**: ¿reintentar con otro modelo (`fallbacks`) o solo
   informar? Hoy solo informa.
