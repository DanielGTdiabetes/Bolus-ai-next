# ADR 0041: platos de bolus_ai y base de alimentos en Next

- Estado: **aceptado e implementado el 2026-12-04**
- Fecha: 2026-12-04
- Fase: 7. Cobertura de LF-014
- Responsables de decisión: el propietario («Trae los datos de platos guardados
  que tengo de bolus_ai y los datos de alimentos que tenga para integrarlos ya
  en Next», 2026-12-04); Claude lo técnico
- Evidencia clínica requerida: datos y comportamiento observados en Legacy,
  candidatos, validación pendiente
- Modifica: el lote 2026-09-13 de `docs/audit/legacy-meal-entry-2026-09-13.md`
  («no copiar catálogo ni reglas de porción»), por petición expresa del
  propietario

## Contexto

`bolus_ai` tiene dos fuentes de comida que Next no tenía:

1. **Mis platos** (`favorite_foods` de su base de datos): platos guardados por
   el usuario con nombre, hidratos, grasa, proteína, fibra y notas.
2. **Base de alimentos** (`frontend/src/lib/foodData.json`, página
   `FoodDatabasePage`): catálogo embebido con hidratos por 100 g, índice
   glucémico y medida habitual; se escriben gramos, se suman en un plato y el
   total pasa a Bolo.

Next ya tenía Mis platos (ADR 0008, 0034) y una pantalla «Base de alimentos»
vacía. El propietario pide traer sus datos y tenerlos ya en Next.

## Legacy

`main` `e48c4ab896751091f323379b17c6211aff793487`.

- `backend/app/models/user_data.py::FavoriteFood`: `id` uuid, `user_id`,
  `name`, `carbs`, `fat`, `protein`, `fiber`, `notes`, `created_at`. Las
  cantidades son las del plato entero: `FavoritesPage` las edita así y Bolo las
  usa como las de la comida.
- `frontend/src/lib/foodData.json`: versión «1.3 (Sincronizado)», fuente
  «Fundación para la Diabetes (Automated Extraction)», 335 alimentos (la
  cabecera dice 326), sin nombres repetidos; 108 sin índice glucémico y 101 sin
  medida habitual.
- `frontend/src/pages/FoodDatabasePage.jsx`:
  - búsqueda: el nombre en minúsculas contiene el texto en minúsculas, dentro de
    la categoría elegida;
  - `handleAddToCart`: gramos `> 0`; HC del alimento
    `Math.round(((ch_per_100g * g) / 100) * 10) / 10`;
  - `handleCheckout`: total `Math.round(suma * 10) / 10` a `state.tempCarbs` y
    navega a Bolo; no pasa grasa, proteína ni fibra;
  - `raciones_calculadas`: `(ch_per_100g * g) / 1000`, entero o un decimal;
  - `getGIRating`: etiqueta de color del índice (bajo `< 55`, medio `55–69`,
    alto `≥ 70`), solo presentación;
  - la estrella guarda el alimento como plato con los HC de 100 g y grasa y
    proteína `0`: **no se porta** (inventaría cantidades).

Datos del propietario leídos el 2026-12-04 en solo lectura
(`default_transaction_read_only=on`) de la base de `bolus_ai` del NAS: 23
platos del usuario de la app y 1 de un usuario de pruebas, que no se importa.

## Decisión

### 1. Importar los platos de bolus_ai a Mis platos

- Formato de archivo de texto `bolus-ai-dishes/1` (`LegacyDishFile`, módulo
  compartido `meal-drafts`): cabecera con `format`, `legacy_sha` y
  `exported_at`, y un bloque `clave=valor` por plato. Sin dependencias de JSON,
  igual en Android e iOS.
- Cada plato se guarda como **plato nuevo** con el id `bolus_ai:<uuid de
  Legacy>` por el puerto normal de guardado. Importar otra vez no añade nada y
  un plato que ya existe (editado en Next o no) **nunca se sobrescribe**.
- Los valores se copian como los guardó `bolus_ai`, en texto: un número
  guardado (también `0`) se conserva; un `NULL` queda «Sin dato», nunca `0`.
  Las notas vacías quedan «Sin dato». Base: gramos totales del plato.
- Muchos platos antiguos tienen grasa, proteína y fibra a `0` en `bolus_ai`. Es
  lo que `bolus_ai` usa al calcular, así que se importa tal cual; el usuario
  puede corregirlo en el formulario. No se reinterpreta como ausente.
- Un archivo con una línea mal formada, una clave desconocida, un plato repetido
  o un número no válido se rechaza entero: no se importa a medias.
- En Mis platos, «Importar platos de bolus_ai» abre el selector de archivos del
  sistema; solo se lee el archivo elegido, una vez, hasta 1 MiB (límite técnico).
- El archivo lleva datos personales: se genera fuera del repositorio con
  `tools/legacy-export/ConvertTo-DishImport.ps1` a partir de la consulta de solo
  lectura que documenta, y se borra tras importarlo. El script imprime un md5
  canónico que la misma consulta reproduce en SQL; el 2026-12-04 coincidieron
  (23 platos).

### 2. Base de alimentos

- El catálogo se copia **sin cambios** al módulo compartido `food-catalog`
  (`FoodCatalogData.kt`, generado por `tools/food-catalog/Generate-FoodCatalog.ps1`
  desde el SHA auditado). Es un dato de referencia público del repositorio de
  `bolus_ai`, no un dato personal.
- La aritmética de porciones de `FoodDatabasePage` se implementa como regla
  candidata trazada (`FoodPortions`), en décimas de gramo para que el total sea
  la suma exacta de lo mostrado. Los gramos se aceptan solo como decimal
  positivo con un separador `.` o `,` (más estricto que `parseFloat`).
- «Calcular bolo» deja el total como **hidratos del formulario manual de Bolo**
  y vacía grasa, proteína y fibra, como `bolus_ai`, que solo pasa los hidratos.
  En blanco cuentan `0` por ADR 0039. El plato del catálogo es efímero: no se
  guarda, registra ni envía.
- El índice glucémico se muestra con la etiqueta de `bolus_ai`; ningún cálculo
  lo usa.

## Consecuencias

- LF-014 queda cubierta: platos guardados y catálogo con plato a Bolo.
- No se porta la estrella del catálogo que guardaba un alimento como plato con
  cantidades inventadas.
- El motor, los bloqueos fail-closed, `usableForTreatment` y la autoridad de
  `bolus_ai` no cambian. Nada se escribe en `bolus_ai`, Dexcom ni Nightscout.

## Pruebas

- `LegacyDishImportTest` (común): conservación de texto y ceros, ausente como
  «Sin dato», escapes, BOM/CRLF, rechazos del archivo completo, idempotencia y
  no sobrescritura.
- `FoodCatalogTest` (común): SHA y tamaño del catálogo, categorías, búsqueda,
  gramos estrictos, redondeo como `Math.round`, raciones y total del plato.
- `FoodCatalogDeviceTest` (dispositivo): plato del catálogo a los hidratos de
  Bolo, e importación, reimportación y rechazo en Mis platos, con bases en
  memoria y datos sintéticos.
