# ADR 0117: código de barras con Open Food Facts

- Estado: **aceptado e implementado el 2026-12-25**
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («prepara para hacerlas todas»); Claude lo técnico
- Evidencia clínica requerida: ninguna; los hidratos los confirma la persona con la etiqueta
- Relacionados: ADR 0121 (Mi plato), ADR 0094 (cámara), ADR 0075 (báscula), ADR 0029 (fibra), ADR 0032 (límite de red)

## Decisión

Escanear lleva «Código de barras»: se lee con la cámara o se escribe el número, Next trae los valores por 100 g o
100 ml, la persona los compara con la etiqueta, los corrige y pone el peso. La porción va a «Mi plato», al bolo con todo
el plato, o a un borrador propio. Nada se calcula ni se anota solo.

1. **Fuente.** Open Food Facts, `GET /api/v3/product/<código>.json`, sin clave. Sale del móvil solo el código, y solo al
   leerlo o pulsar «Buscar». El agente es `BolusAINext/<versión>`, sin correo ni nombre aunque la web lo pida. Hay un
   único archivo de red y un único anfitrión en la configuración de seguridad: HTTPS, sin redirecciones, con límites
   de tamaño y tiempo, sin registro y cerrado en las pruebas. La pantalla cita la fuente y su licencia ODbL.
2. **Lectura.** ZXing core 3.6.0 (Apache-2.0, `docs/licenses`) en el móvil: EAN-13, EAN-8, UPC-A y UPC-E, con dos
   imágenes seguidas iguales y la cifra de control comprobada. ML Kit se descarta porque añade un proveedor de contenido
   (ADR 0017). Las imágenes se leen en memoria y se sueltan.
3. **Datos de voluntarios.** Lo que falta es «Sin dato», nunca 0. Lo imposible se rechaza con su causa y no se arregla:
   negativo, más de 100 g por 100, otra unidad, otro producto, o hidratos, grasa y proteína que suman más de 101,5 g
   (tres redondeos de 0,5 g de una etiqueta). La suma es un control de datos, no una regla clínica.
4. **Gramos y mililitros** no se convierten: falta la densidad. El peso de la báscula solo vale para valores por 100 g.
5. **Fibra.** Las etiquetas europeas dan los hidratos **sin** la fibra (Reglamento UE 1169/2011); las de EE. UU., con ella.
   La pantalla lo dice. La regla de fibra del ADR 0029 no cambia y se aplica a la comida como a cualquier otra; si debe
   restar fibra de unos hidratos que ya van sin ella es una pregunta para el propietario, anterior a este ADR.
   **Resuelta el 2026-12-25:** se sigue restando (ADR 0029, enmienda).
6. **Productos usados.** `saved-products.db` v1, solo de añadir, guarda los valores corregidos y la fecha. Un código
   conocido responde sin conexión y ofrece «Volver a buscar». La cantidad no se recuerda.
7. **Códigos de tienda** (EAN-13 que empieza por 02, 04 o 2): no se buscan ni se guardan, porque el mismo número es
   otro alimento en otra tienda. Se escriben los valores.

Sin conexión, producto desconocido, demasiadas búsquedas y fallo del servidor dicen cada uno su causa y dejan escribir
los valores de la etiqueta. El cálculo de porciones es el de `shared/plate`, a décimas; no hay otro.

## Límites

- El motor, la huella y la auditoría no cambian; no concede autoridad de tratamiento.
- Open Food Facts admite 15 lecturas por minuto y conexión; Next no reintenta solo.
- iOS: `shared/product-lookup` sirve igual; la lectura sería con AVFoundation o Vision.
- Lectura de envases reales con la cámara: pendiente de probar en el Pixel.

## Pruebas

`ProductLookupTest` (respuestas reales recortadas), `ProductTransportTest`, `ProductNetworkSecurityConfigTest`,
`BarcodeDecoderTest` (códigos dibujados por ZXing), `ProductScanModelTest`, `LocalBackupStoresTest` y
`ProductScanDeviceTest`.
