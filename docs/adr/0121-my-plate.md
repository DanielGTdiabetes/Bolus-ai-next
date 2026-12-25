# ADR 0121: «Mi plato» acumula alimentos hasta el bolo

- Estado: **aceptado e implementado el 2026-12-25**
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («en el tema de la báscula, el acumular alimentos, si peso un plato y luego
  quiero pesar los postres y quiero el cálculo total»; «puedo ir acumulando o crear mi plato, por ejemplo, una ensalada,
  peso tomate, luego la lechuga, luego el pepino, etc.»); Claude lo técnico
- Evidencia clínica requerida: ninguna; no hay cifras clínicas nuevas
- Modifica: ADR 0044 (el plato del catálogo deja de vivir en memoria), ADR 0062 (la foto puede ir al plato) y
  ADR 0075 (tara tras cada alimento)

## Decisión

Hay **un plato en curso**, el mismo en Escanear y en Alimentos. Recibe alimentos de una foto, del catálogo, de un código
de barras (ADR 0117) y a mano. Sin límite de alimentos y con repetidos.

1. **Totales.** Un nutriente que falta en un alimento deja su total desconocido y dice en cuál falta; la suma de lo
   conocido va aparte como «al menos». Nunca cuenta como 0.
2. **Bucle de ingredientes.** En Alimentos, con la báscula conectada, los gramos siguen al peso hasta que se escriben.
   «Añadir al plato» toma el peso de ese momento, tara la báscula y deja la búsqueda vacía. El plato, con su total y
   «Usar en el bolo», queda encima de la búsqueda; a partir de cuatro alimentos la lista se pliega y deja a la vista el
   último. Los gramos de un alimento se corrigen tocándolo.
3. **Peso solo del alimento nuevo.** Tras añadir un alimento pesado, el peso no se puede usar hasta que la báscula
   acepta la tara. Si después marca claramente negativo (recipiente levantado), vuelve a valer con «Tarar» o cuando
   reposa en 0 g con 3 g de margen. Un peso estable distinto de cero al que se llega desde negativo no vale: podría ser
   otro plato. La causa se ve siempre. Legacy resta los pesos anteriores; Next tara en cada alimento.
4. **Usar en el bolo.** El plato entero es una comida con sus alimentos (ADR 0043), en un borrador propio
   (`plate:<id>`), y Bolo se abre con ella elegida. Un plato solo del catálogo sigue llenando los hidratos a mano, como
   antes. Si esa comida se corrigió en Comidas y el plato también ha cambiado, se pregunta antes de sustituirla.
5. **Bolo sigue al plato.** Cualquier cambio del plato descarta el resultado y saca de Bolo la comida o los hidratos
   anteriores. Bolo ofrece el plato en curso; nunca lo elige solo.
6. **Lo que ya tiene su dosis no se cuenta otra vez.** Al anotar la dosis, sus alimentos salen del plato para siempre,
   también si la dosis se anula o se corrige. Un postre añadido después empieza un plato solo con el postre; Bolo lo
   trata con «Añadido a una comida» (ADR 0107), que sigue sin preseleccionarse. Si la dosis lleva hidratos que no
   vienen del plato abierto, Next pregunta si es de ese plato.
7. **Foto con un plato en curso.** La petición nombra lo que ya hay en él, para que el modelo no lo repita, y la
   pantalla lo dice. Prompt v5; sin plato, el texto de la petición es el de antes, byte a byte.

## Almacén propio

`plate.db` v1, solo de añadir, y no los borradores: el plato necesita la hora, el origen y la cantidad de cada alimento
y saber qué dosis lo cerró, y un borrador es un solo contenido que se sustituye. El cierre se escribe **antes** que la
dosis y solo cuenta si el registro de dosis la tiene: una dosis rechazada no cierra nada y una anotada no puede dejar
su comida abierta. Con el registro de dosis ilegible, lo que puede tener dosis no se ofrece y se dice por qué. Si el
cierre no se puede escribir, la dosis se anota igual y Bolo lo dice. Va en la copia local y en Estado.

## Límites

- No caduca: enseña cuándo se empezó y ofrece «Vaciar el plato». No se inventa un plazo.
- Una dosis anotada desde Historial no cierra el plato; el plato avisa de que hay una dosis posterior a su inicio.
- La comida de un plato ya cerrado se puede volver a elegir en Comidas; Bolo dice cuándo tuvo su dosis.
- El motor, la huella y la auditoría no cambian; no concede autoridad de tratamiento.
- iOS: `shared/plate` no depende de la plataforma; falta su almacén.

## Pruebas

`PlateTest`, `PlateWeighingTest`, `PlateInProgressTest`, `PlateMealTest` (ensalada pesada de principio a fin y postre
tras la dosis), `ScaleScreenTest`, `LocalBackupStoresTest`; en dispositivo, `PlateDeviceTest` y
`SqlitePlateStoreDeviceTest`.
