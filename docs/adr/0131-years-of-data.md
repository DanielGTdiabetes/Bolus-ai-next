# ADR 0131: años de datos en el móvil

- Estado: **aceptado e implementado el 2026-12-27**
- Fecha: 2026-12-27
- Responsables de decisión: el propietario (no borrar nada, medir con 5 años, mostrar el tamaño); Claude lo técnico
- Responde a: retención pendiente de los ADR 0020 (E4) y 0028

## Contexto

El propietario: «la cantidad de datos que vamos registrando y acumulando, como lo gestionamos para que no sean infinitos y
saturemos el móvil?». Y, a la propuesta: «Pruebo con 5 años inventados, optimizo lo lento y muestro el tamaño; no borro nada».

`FiveYearsDeviceTest` llena los tres registros grandes con cinco años inventados (525.600 lecturas, 9.125 dosis con su cálculo
y 9.125 comidas) y mide. En el emulador ocupan 345 MB, 75 MB y 1 MB: unos 85 MB al año, casi todo glucosa.

| Mediana o primera entrada | Antes | Después |
|---|---|---|
| Última glucosa | 49 ms | 2 ms |
| Lecturas de 24 h | 37 ms | 10 ms |
| Lecturas de 90 días | 736 ms | 295 ms |
| Leer las dosis | 580 ms | 115 ms |
| Anotar una dosis | 576 ms | 108 ms |
| Abrir Inicio | 780 ms | 152 ms |
| Abrir Bolo | 696 ms | 351 ms |
| Abrir Historial | 305 ms | 82 ms |

Las tres pantallas se midieron con la lectura de dosis ya aligerada; las demás filas, desde el código anterior completo.

## Decisión

1. **No se borra nada.** Los registros siguen siendo de solo añadir. Un borrado futuro necesita su propia decisión.
2. **Dosis.** `DoseLedger.read()` trae la huella de cada cálculo sin sus dos textos, que son casi todo el archivo;
   `calculation(id)` los lee al abrir «Cálculo» o «Cómo fue». Pedir un texto no leído es un error, nunca un texto vacío, y un
   registro sin textos no se puede guardar. Corregir una dosis conserva los suyos. La copia comprueba sus tamaños aparte.
3. **Registro sin cambios.** Dosis y comidas devuelven la última lectura si el último `seq` y el número de filas son los
   mismos: los disparadores del archivo impiden cambiar o borrar filas.
4. **Lecturas de Dexcom.** Se buscan por transmisor y hora con el índice que ya existe. El esquema no cambia: no hay
   migración y una versión anterior sigue abriendo el archivo.
5. **Cantidades.** La forma canónica se comprueba sin expresión regular; una prueba la compara con el patrón.
6. **Historial e Inicio** redactan solo las líneas que enseñan.
7. **«Espacio en el teléfono»**, en Ajustes → Datos: total, barra y cuatro cifras (glucosa, insulina, comidas y resto de la
   app), con lo que queda libre. Solo mide; si no puede, lo dice.

El motor, el bolo, su huella y su auditoría no cambian.

## Límites declarados

- Lo que queda en Bolo e Inicio es sobre todo la huella del IOB y del COB, que cubre el registro entero. Acortarla cambiaría la
  auditoría y no se hace aquí.
- Los tiempos son del emulador; el Pixel puede dar otros. La prueba informa de los tiempos y no falla por ellos.
- La copia de seguridad crece con los datos y no se ha medido con cinco años.

## Pendiente del propietario

El 2026-12-27 preguntó si a los dos años se podría ir borrando. No se implementa aquí: antes de programar un borrado se le
propondrá qué se borra y qué se conserva.

## Pruebas

`StorageUseTest`, `DoseLedgerTest`, `MealLogTest`, `CandidateEngineTest`, `SqliteDoseLedgerDeviceTest`, `FiveYearsDeviceTest` y
`ScreenTourDeviceTest`.

## Reversión

Revertir la integración. Ningún archivo guardado cambia de formato.
