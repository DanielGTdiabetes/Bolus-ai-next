# ADR 0089: bolo dual automático por grasa y proteína, con las cantidades en Ajustes

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario («he visto un error que pedí que por
  defecto siempre estuviera el bolo simple, porque estaba siempre el dual o doble
  y eso era correcto porque lo tenía en modo automático y no en simple»; a la
  pregunta «¿Vuelvo a preseleccionar el dual automáticamente con 15 g de grasa o
  20 g de proteína, salvo con la estrategia en simple?»: «Sí, pero voy a subir
  los valores para que se activen a valores más altos»); Claude lo técnico
- Modifica: **ADR 0056, punto 2** («Todo ahora» por defecto). La petición de
  entonces, «Por defecto siempre está en bolo dual y debería de ser siempre
  "todo ahora"», venía de una configuración en estrategia automática; el
  propietario la corrige
- Evidencia clínica requerida: ninguna nueva. Solo cambia qué casilla aparece
  marcada al abrir Bolo; el total, Warsaw, el reparto, el motor, la huella y la
  auditoría no cambian

## Contexto

Legacy (`bolus_ai` `main` `e48c4ab896751091f323379b17c6211aff793487`,
`frontend/src/pages/BolusPage.jsx:252-275`) marca el dual una sola vez al
preparar el bolo con comida cuando
`(macroHints.fat || 0) >= 15 || (macroHints.protein || 0) >= 20` (línea 261),
salvo en un bolo de solo corrección o sin hidratos, y respeta después que la
persona lo desmarque. También lo marcan la pista de aprendizaje y el escáner;
esas dos vías no se portan (LF-018 no portada; el escáner de Next solo rellena
un borrador). Next tuvo la misma regla (`DualSplit.autoEnabled`, ADR 0038) y el
ADR 0056 la quitó.

## Decisión

1. Las cantidades son dos ajustes del perfil, «Grasa a partir de» y «Proteína a
   partir de» (`dual_auto_fat`, `dual_auto_protein`, en g), en la tarjeta «Bolo
   dual» de Ajustes → Cálculo, bajo la casilla «Bolo dual automático por grasa y
   proteína». **No hay valor en el código**: sin cantidad, esa cantidad no
   activa nada.
2. Al marcar la casilla el formulario escribe 15 g y 20 g (los de Legacy, patrón
   del ADR 0072) solo en los campos vacíos; son texto de la sesión y solo se
   guardan con «Guardar». Se pueden subir. Al desmarcarla se vacían las dos.
3. Validación: solo «mayor que 0» (`profile.edit.dual_auto_not_positive`); no
   hay máximo ni rango inventado. Una sola cantidad es un estado válido.
4. La decisión es código puro (`DualDelivery.preselected` en la app y
   `DualSplit.autoEnabled` en el motor) y se evalúa en este orden:

| # | Situación | Bolo empieza con |
|---|---|---|
| 1 | La persona ya eligió «Todo ahora» o «Bolo dual» en este formulario | su elección; ningún repintado de 30 s (ADR 0084) la cambia; solo se olvida al anotar la dosis, cuando el formulario empieza de nuevo (ADR 0082) |
| 2 | Ajustes del bolo dual (por defecto, porcentaje, minutos) ausentes o inválidos | «Todo ahora» |
| 3 | «Bolo dual activado por defecto» = 1 | «Bolo dual», con cualquier estrategia y comida |
| 4 | Estrategia Warsaw «Factor simple» o sin elegir | «Todo ahora» |
| 5 | Estrategia «Automática» con hidratos desconocidos, `0` o «Solo corrección» | «Todo ahora» |
| 6 | Estrategia «Automática» con hidratos > 0 | «Bolo dual» si la grasa conocida llega a su cantidad **o** la proteína conocida llega a la suya; si no, «Todo ahora» |

   Una grasa o proteína desconocida nunca enciende el dual ni bloquea nada; la
   otra sigue contando. Una cantidad no configurada, o un perfil anterior al
   esquema 10, nunca lo enciende.
5. Es solo la preselección: el total, Warsaw, el reparto, el motor, la huella y
   la auditoría de un mismo formulario con la misma elección son idénticos.
   `usableForTreatment` sigue en `false`.

## Persistencia

- Esquema de contenido del perfil **10** = esquema 9 + `DUAL_AUTO_FAT` y
  `DUAL_AUTO_PROTEIN`. Como en el ADR 0072, son dos filas más de
  `profile_limits`: `clinical-profile.db` sigue en `user_version` 6 y **no hay
  migración SQLite**. Las versiones guardadas antes siguen en su esquema, sin
  esas filas, y se leen como «no configurado» (`profile.<código>.not_in_schema`);
  una fila de esos códigos en una versión de esquema ≤ 9 es corrupción y la
  lectura falla cerrada.
- El primer «Guardar» tras instalar escribe una versión de esquema 10, que una
  versión anterior de la app no sabe leer (esquema no soportado). Antes de
  instalar en el teléfono hay que copiar `clinical-profile.db` para poder volver
  atrás.
- Copia de seguridad y registro de esquemas: sin cambios de tablas.

## iOS

Todo está en `shared/clinical-profile` (`DualAutoSettings`, `DualAutoFormStart`,
`ProfileEditor.withDualAutoStartingValues`, la validación de
`ClinicalProfiles.save`) y en `shared/bolus-engine` (`DualSplit.autoEnabled`).
iOS solo dibuja la casilla y los dos campos y llama a esas funciones; la tabla
de decisión de `DualDelivery` es Kotlin común sin dependencias de Android y se
puede mover al módulo compartido cuando exista el cliente iOS.

## Pruebas

- `ProfileDualAutoTest` (esquema 10, esquema 9 intacto y completo, lectores,
  `0` rechazado sin rango superior, propuesta del formulario, texto canónico).
- `DualSplitTest` (debajo, justo en y encima de cada cantidad; desconocido, NaN,
  sin configurar).
- `DualDeliveryTest` (cada cantidad por separado, estrategia simple y sin
  elegir, por defecto = 1, sin hidratos, ajustes incompletos, nutrientes
  desconocidos con el total igual, la elección de la persona sobrevive a cada
  repintado).
- `DualAutoFormTest` (propone 15/20 solo en vacíos, no se guarda sin «Guardar»,
  se puede subir, desmarcar vuelve a lo guardado, `0` rechazado).
- Dispositivo: `ClinicalProfileDualAutoDeviceTest` (filas en SQLite, v6 intacta,
  fila falsificada en esquema 9 = corrupción) y
  `ClinicalProfileDeviceTest.dualAutoProposesItsAmountsOnlyAsTextAndStoresThemWithGuardar`.

## Riesgos y pendiente

- No se pinta en Bolo la línea de Legacy que explica que el dual se activó solo;
  la casilla marcada es la única señal. Se puede añadir sin tocar la regla.
- Las pruebas de dispositivo están escritas y compiladas, no ejecutadas en el
  Pixel.
