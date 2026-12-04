# ADR 0043: corregir los alimentos de una comida de MyFitnessPal

- Estado: **aceptado, implementado y probado en el Pixel el 2026-12-04**:
  `verify.ps1 -DeviceTests`, 230 pruebas; las de este ADR en verde. El único
  fallo, `MealDraftDeviceTest.resumingMealAndDishEditorsPreservesUnsavedTextFocusAndScroll`,
  es inestable y anterior (1 px de desplazamiento; pasó en otra ejecución con
  el mismo código)
- Fecha: 2026-12-04
- Fase: 8. Cobertura de LF-011 (caso de uso «corregir la comida importada»)
- Responsables de decisión: el propietario pidió la función («me gustaría poder
  hacer algo similar en next», 2026-12-04); Claude lo técnico (delegación del
  2026-11-28)
- Evidencia clínica requerida: ninguna. No cambia el motor ni ninguna regla:
  solo qué alimentos forman la comida y la suma exacta de sus gramos
- Amplía: ADR 0032, 0034 y 0035

## Contexto

Al salir de MyFitnessPal, `bolus_ai` envía la comida por Telegram y deja
corregir sus alimentos antes de usarla (si un alimento está mal, se cambia, se
quita o se añade otro). Next importaba la misma comida (ADR 0035) como
totales editables y la lista de alimentos solo como texto en las notas, así que
corregir un alimento obligaba a rehacer los totales a mano.

## Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`.

- `backend/app/bot/service.py`: botón «✏️ Editar» (`im_edit`) de la tarjeta de
  la comida importada; lista de alimentos «nombre · HC g» (`im_food`); por
  alimento «✏️ Cantidad» (`im_qty`), «✏️ HC» (`im_carbs`) y «🗑 Eliminar»
  (`im_del`, con confirmación `im_del_yes`); «➕ Añadir» (`im_add`: nombre y
  luego HC). Los HC escritos se aceptan entre 0 y 500 g.
- `backend/app/services/imported_meal_service.py`: `edit_food`, `add_food`,
  `delete_food` y `_apply_manual_foods`. El total de HC se recalcula como suma
  de los alimentos; un alimento añadido lleva grasa, proteína y fibra `0`; la
  grasa, la proteína y la fibra de la comida **no** se recalculan; la cantidad
  es texto y no cambia los HC; sin alimentos la comida queda inválida
  (`missing_food_items`). La comida pasa a `manual_override`: una lectura
  posterior distinta de MyFitnessPal queda pendiente en vez de sustituirla.

## Decisión

1. **Los alimentos son parte de la comida.** `MealContent.foods` (común,
   `shared/meal-drafts`) es la lista de alimentos de una comida hecha de ellos,
   o `null` en una comida escrita como totales (todas las anteriores). Cada
   alimento tiene nombre, cantidad (texto que no se interpreta) y gramos de
   hidratos, grasa, proteína y fibra. La importación de MyFitnessPal los
   rellena y las notas dejan de repetirlos.
2. **Los totales son la suma exacta de los alimentos** (`MealFoods.withFoods`),
   también grasa, proteína y fibra. Un alimento sin un dato deja ese total «Sin
   dato», nunca una suma parcial; sin alimentos no hay totales. En una comida
   con alimentos los cuatro totales se muestran y no se escriben.
3. **Formulario como el resto (ADR 0034).** En Comida, la sección «Alimentos»
   lista cada uno; al tocarlo se corrige (nombre, cantidad y gramos) o se quita
   con confirmación; «Añadir alimento» abre el mismo formulario vacío. Cada
   cambio solo modifica el formulario: «Guardar» lo guarda y «Descartar
   cambios» lo deshace. Bolo muestra los alimentos de la comida elegida.
4. **Lectura de cada cifra** con el mismo lector decimal que el resto de la app
   (`DecimalInputs`); vacío es «Sin dato» y una cifra no válida se señala en el
   campo. Ningún límite de valor.
5. **Almacenamiento.** `meal-drafts.db` v5 añade la columna `foods`
   (`MealFoods.encode`, formato `meal-foods-v1`); la migración desde v1–v4 la
   deja `NULL`, que es exacto. Nada se reescribe.

### Diferencias con Legacy

- Grasa, proteína y fibra se recalculan con los alimentos; en Legacy solo los
  HC, de modo que quitar un alimento graso no cambiaba la grasa de la comida.
- Un alimento añadido sin grasa, proteína o fibra deja ese total sin dato; en
  Legacy valen `0`. Escribir `0` da el mismo resultado. Es la regla de §3 de
  AGENTS.md: ADR 0039 solo la exceptúa en el formulario manual de Bolo.
- No se adopta el intervalo 0–500 g de los HC escritos: sería un límite
  clínico sin aprobar.
- Una nueva lectura de MyFitnessPal con contenido distinto sustituye la
  comida, como ya ocurría (ADR 0035), y el aviso pide revisarla; Legacy la
  deja pendiente si se había corregido a mano. La misma lectura no deshace la
  corrección, porque la revisión importada se conserva en las notas.

## Consecuencias

- Coste: una columna y un formato de texto propios, con su migración y pruebas.
- iOS usa el mismo modelo, suma, lector y formato desde `shared/meal-drafts`.
- No cambia el motor, los bloqueos ni lo que Next envía (nada).

## Pruebas

- `MealFoodsTest` (común): suma exacta, desconocido sin suma parcial, sin
  alimentos sin totales, cero real, formulario y formato de almacenamiento.
- `ImportMfpMealTest`: alimentos estructurados, totales iguales a su suma y
  una corrección que la misma lectura no deshace.
- `SqliteMealRepositoryDeviceTest.migrationFromV4KeepsEveryMealAsTotalsAndFoodsSurviveARestart`
  y `MealFormDeviceTest.foodsOfAMealAreCorrectedRemovedAndAddedAndTheTotalsFollow`
  (dispositivo).
