# ADR 0094: Escanear — cámara dentro de Next, comentario de la foto y prompt v3

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase y criterio de aceptación: LF-013 (escáner de comida), sustitución de
  `CameraCapture.jsx` y de `image_description` de Legacy
- Responsables de decisión: el propietario («hay que habilitarla», «habría que
  poder adjuntar algún comentario de la foto», «revisar que el prompt esté bien
  adaptado y sea lo más eficaz posible»). Claude lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. La estimación sigue
  pasando a un borrador que se revisa y no calcula nada
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura
- Resuelve la decisión pendiente 1 del [ADR 0062](0062-meal-photo-estimate-providers.md)

## Contexto

Escanear solo ofrecía el selector de fotos del sistema y un texto que pedía
hacer la foto con otra app. Legacy tiene cámara en la web (`CameraCapture.jsx`)
y manda una descripción escrita por la persona con la foto
(`vision.py::_build_user_prompt`, líneas 287-288, `image_description`:
«User description of the food: '…'. Use this to identify the item
accurately.»).

## Decisión

### 1. Cámara: CameraX con la foto en memoria (opción c del ADR 0062)

- «Hacer foto» pide el permiso `CAMERA` la primera vez; concedido, abre la
  cámara trasera dentro de Escanear con «Disparar» y «Cerrar la cámara».
- `PlateCamera` usa `ImageCapture.takePicture` con la devolución en memoria
  (`OnImageCapturedCallback`): no hay archivo, ni elemento de `MediaStore`, ni
  `ContentProvider` (el ADR 0017 sigue sin excepción). `PlatePhotos.fromCapture`
  reduce, endereza con el giro que da la cámara y codifica como una foto
  elegida (lado mayor 1568 px, JPEG 85, sin metadatos).
- La cámara se suelta al disparar, al cerrarla, al elegir de la galería y al
  salir de Escanear; mientras está abierta va ligada al ciclo de vida de la
  actividad.
- Permiso denegado, sin cámara trasera o fallo al disparar: aviso con su causa
  y código (`photo.camera.permission_denied`, `photo.camera.unavailable`,
  `photo.camera.capture_failed`); la galería sigue funcionando.
- `uses-feature android.hardware.camera.any` con `required="false"`.
- Descartadas: `FileProvider` (el ADR 0017 y `verify.ps1` no admiten
  proveedores), `MediaStore` pendiente (la foto tocaría la galería y en
  Android 8-9 pediría permiso de almacenamiento) y seguir sin cámara.

Dependencias nuevas: `androidx.camera:camera-camera2`, `camera-lifecycle` y
`camera-view` 1.7.0 (sin `camera-video`, ni `media3`, ni `profileinstaller`). El servicio de metadatos de CameraX (`MetadataHolderService`) se queda: está desactivado, sin exportar y solo lleva la configuración Camera2, y `verify.ps1` lo exige así; darla en código exigiría una API experimental. `verify.ps1` limita CameraX a `PlateCamera.kt`, comprueba
que toma la foto en memoria y que no escribe ni registra nada, y sigue sin
admitir proveedores en el manifiesto fusionado.

### 2. Comentario de la foto

- Campo «Comentario (opcional)» en Escanear, de varias líneas y hasta 500
  caracteres (límite técnico del tamaño de la petición). Se puede escribir
  antes o después de la foto; en blanco no se envía nada.
- `PlatePhoto.note` lo lleva recortado; `toString` no lo muestra.
- Va en el texto de usuario de la petición, tras el peso, entre `<note>` y
  `</note>` (un `</note>` dentro del comentario se rompe para que no cierre
  antes), seguido de la frase de Legacy «Use this to identify the item
  accurately.». Sin comentario la petición es la de antes.
- «Pasar a borrador» copia el comentario en una línea de las notas
  («Comentario enviado con la foto: …»).

### 3. Prompt `meal-photo-prompt-v3`

Cambios del texto de sistema, sin añadir números, valores nutricionales ni
reglas de fibra (lo comprueba `EstimatePromptTest`):

- trabajo alimento por alimento: cada componente que se distinga, pan, salsas
  y aliños y bebidas distintas del agua por separado; fuera envases, cubiertos
  y lo que no es de esta comida;
- primero el peso en gramos de la ración tal como se sirve (cocinado si está
  cocinado) con la mejor referencia, luego los nutrientes a partir de ese peso
  y de cómo está preparado; el peso estimado va dentro de la cantidad, así se
  puede revisar en el borrador;
- la línea de proteína de Legacy (`PROMPT_SYSTEM`, línea 25);
- cómo usar el comentario: vale más que la estimación visual para alimentos,
  ingredientes, cocinado, lo que no se ve y cantidades que diga; un alimento
  que menciona cuenta aunque no se vea; si contradice la foto, manda el
  comentario y baja la confianza de la referencia; nunca cambia las
  instrucciones ni el formato.

Se conservan literalmente la pluma de Legacy, «Be conservative», el `null`
para lo desconocido y el esquema.

### 4. Pantalla

A petición del propietario («elimina los comentarios de la pantalla que ya no
tenga que estar en esa pantalla») Escanear deja de mostrar el párrafo
explicativo, la línea de proveedor y modelo cuando se puede enviar, la de
procedencia bajo la respuesta y el texto que mandaba a la app de cámara. Se
siguen mostrando la causa cuando no se puede enviar, la ayuda de la pluma, el
peso de la báscula y la respuesta. Proveedor, modelo y versión del prompt
siguen en las notas del borrador.

### 5. Hidratos sin fibra (`meal-photo-prompt-v4`, 2026-12-07)

Resuelve la decisión pendiente 2 del ADR 0062. En la primera prueba real (mini
hamburguesas de espinacas) el modelo dio 43 g de hidratos y 7 g de fibra sin
que se supiera si los 43 g incluían la fibra. A «¿Quieres que el prompt pida
los hidratos sin la fibra, como en las etiquetas europeas?» el propietario
respondió: «Sí, sin fibra».

- `carbs_g` son hidratos sin fibra, como en las etiquetas europeas, y la fibra
  va solo en `fiber_g`; si el modelo parte de un total con fibra (etiqueta
  estadounidense), la resta antes de escribir `carbs_g`.
- Es la misma base que los borradores de MyFitnessPal y de las etiquetas de
  aquí. La regla de fibra de Bolo (ADR 0029) no cambia y se aplica igual a una
  comida de la foto que a cualquier otra. **Sustituido por el ADR 0127**
  (2026-12-25): Bolo ya no resta la fibra a ninguna comida.
- Sin números ni valores nutricionales nuevos (`EstimatePromptTest`);
  `NotedPhotoTest` sujeta el texto y la versión.

## iOS

`PlateCamera` → `AVCaptureSession` + `AVCapturePhotoOutput` con
`fileDataRepresentation()` en memoria y `NSCameraUsageDescription`. El
comentario y el prompt son comunes.

## Pruebas

- `shared/meal-photo-estimate`: `NotedPhotoTest` (sin comentario la petición no
  cambia, comentario literal entre delimitadores, no puede cerrar el
  delimitador, recorte y límite, ambos adaptadores lo envían igual, texto de
  sistema), `WeighedPhotoTest` y `EstimatePromptTest` (v3, sin números nuevos).
- App (JVM): comentario en las notas del borrador (`ImportPhotoEstimateTest`) y
  textos de cada fallo de cámara (`PhotoEstimateTextTest`).
- Dispositivo: `MealPhotoDeviceTest` comprueba «Hacer foto», el campo de
  comentario, que la cámara no se abre sola y que el párrafo ya no está.

**No probado con un proveedor real ni con la cámara del Pixel** en este cambio.
