# ADR 0041: platos de bolus_ai y base de alimentos en Next

- Estado: **aceptado e implementado el 2026-12-04**
- Fecha: 2026-12-04
- Fase: 7. Cobertura de LF-014
- Responsables de decisión: el propietario («Trae los datos de platos guardados
  que tengo de bolus_ai y los datos de alimentos que tenga para integrarlos ya
  en Next», y «no debe de haber un menú de importación ya que en un futuro
  desaparece bolus_ai, solo para esta vez», 2026-12-04); Claude lo técnico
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

### 1. Platos: importación única, sin función en la app

Los platos se han traído **una sola vez** al Pixel del propietario. Next no
conserva ninguna función, menú ni código de importación, porque `bolus_ai`
dejará de existir.

Cómo se hizo, el 2026-12-04:

1. Consulta de solo lectura de `favorite_foods` del usuario de la app, ordenada
   por `created_at`.
2. Archivo de texto `bolus-ai-dishes/1` fuera del repositorio (un bloque
   `clave=valor` por plato). Se comprobó con un md5 canónico calculado a la vez
   en el PC y en SQL sobre `id|name|carbs|fat|protein|fiber|notes`: coincidió
   (23 platos).
3. Una compilación temporal de Next (commit `bcc75d5` de la rama de este
   cambio, con pruebas comunes y de dispositivo) leyó el archivo desde el
   selector del sistema y guardó cada plato como **plato nuevo** por el puerto
   normal de guardado, con id `bolus_ai:<uuid de Legacy>`. Resultado en
   pantalla: «Platos añadidos: 23. Ya estaban: 0.».
4. Se borraron el archivo del móvil y del PC. La versión final de Next, sin la
   importación, se instaló encima (`adb install -r`) y conserva los platos.

Reglas que aplicó la importación:

- Valores copiados en texto como los guardó `bolus_ai`: un número guardado,
  `0` incluido, se conserva; un `NULL` quedaría «Sin dato» (no había ninguno).
  Notas vacías, «Sin dato». Base: gramos totales del plato.
- Muchos platos antiguos tienen grasa, proteína y fibra a `0` en `bolus_ai`. Es
  lo que `bolus_ai` usa al calcular, así que se importó tal cual; el usuario
  puede corregirlo en el formulario. No se reinterpreta como ausente.
- Un archivo con cualquier línea o número no válido se habría rechazado entero.

Los platos importados son platos normales de Mis platos (ADR 0034): se editan,
se usan en Bolo y se guardan como cualquier otro.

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

- LF-014 queda cubierta: platos guardados traídos a Mis platos y catálogo con
  plato a Bolo.
- No se porta la estrella del catálogo que guardaba un alimento como plato con
  cantidades inventadas.
- Si hiciera falta repetir la importación, el código está en el commit
  `bcc75d5`; no se mantiene en `main`.
- El motor, los bloqueos fail-closed, `usableForTreatment` y la autoridad de
  `bolus_ai` no cambian. Nada se escribe en `bolus_ai`, Dexcom ni Nightscout.

## Pruebas

- `FoodCatalogTest` (común): SHA y tamaño del catálogo, categorías, búsqueda,
  gramos estrictos, redondeo como `Math.round`, raciones y total del plato.
- `FoodCatalogDeviceTest` (dispositivo): plato del catálogo a los hidratos de
  Bolo, con grasa, proteína y fibra en blanco.
- La importación única tuvo sus pruebas en `bcc75d5`
  (`LegacyDishImportTest`, importación y reimportación en el dispositivo).
