# ADR 0127: Bolo no resta la fibra, porque los hidratos ya vienen sin ella

- Estado: **implementado el 2026-12-25; pendiente del visto bueno del propietario** para integrarlo e instalarlo
- Fecha: 2026-12-25
- Fase: 7. Uso en paralelo; LF-006 y LC-008
- Responsables de decisión: el propietario. A «¿Quieres que Bolo deje de restar la fibra cuando los hidratos ya vienen
  sin ella?»: «Sí, no la restes. Cambio aparte tras esta tanda; la dosis sube en comidas con mucha fibra». Sobre foto,
  código de barras, MyFitnessPal e hidratos escritos a mano: «Si, esta comprobado que vienne sin fibra». Claude, lo
  técnico
- Evidencia clínica requerida: pendiente. Regla candidata, `usableForTreatment = false`
- Modifica: ADR 0029 (descuento de fibra), ADR 0039 punto 1 (la fibra desconocida de una comida elegida ya no bloquea),
  ADR 0094 §5 y ADR 0117 punto 5. No cambia el ADR 0095
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con `git ls-remote` el 2026-12-25); la regla y sus
  vectores siguen fijados en `bcac891d85e6fb3e84398c118061e6aeae3f73f1`. Solo lectura

## Contexto

`bolus_ai` calcula los hidratos que dosifica así: si la fibra es menor que los hidratos y supera el umbral,
`hidratos − fibra × factor`. Next lo copió (ADR 0029). Esa resta solo tiene sentido si los hidratos incluyen la fibra,
como el «Total Carbohydrate» de EE. UU. Las etiquetas europeas (Reglamento UE 1169/2011), el prompt de la foto
(ADR 0094 §5), Open Food Facts, el MyFitnessPal del propietario y lo que escribe a mano ya la excluyen. La fibra se
quitaba dos veces y el bolo salía bajo.

## Decisión

1. **La fibra no cambia la dosis.** La comida se dosifica con sus hidratos tal cual, sea cual sea la fibra y venga de
   donde venga. Divergencia declarada de `bolus_ai`; el resultado lo dice en «reglas no aplicadas» con
   `fiber_deduction`.
2. **La fibra desconocida ya no bloquea**, porque ningún paso la necesita. Sigue siendo desconocida, nunca `0`: así se
   anota la comida y así la ve la curva de absorción. Una fibra escrita que no es un número sigue bloqueando con
   `meal.fiber.invalid` (ADR 0039), también si antes el factor era `0`.
3. **La fibra conserva su papel** en la curva de absorción (ADR 0095), en el registro de comidas, en lo ya cubierto de
   una comida importada (ADR 0064) y en los envíos. Sigue en la petición, la huella y la auditoría.
4. **Ajustes guardados.** «Factor de descuento» y «umbral» dejan de mostrarse y de leerse, pero no se borran:
   - siguen en los esquemas de contenido 4 a 13 (`ProfileLimit.inUse = false`), sin esquema nuevo ni migración. Un perfil
     o una copia de antes se lee igual, con la misma huella, y sigue en uso;
   - guardar otro ajuste conserva los dos valores como estaban;
   - volver a la versión anterior de la app recupera la regla con los valores de siempre.
5. **Identidad.** Motor `0.15.0-candidate`, reglas `legacy-backend-core-candidate-v8` y códec de la petición v9 (v10 con
   un modo temporal), que son v7 y v8 sin las dos líneas de ajustes de fibra. El paso de comida deja de llevar los
   hechos `fiber_g`, `effective_carbs_g`, `fiber_deduction_g` y `fiber_at_or_above_carbs`: siempre serían los hidratos.
6. **Lo ya calculado no se toca.** Cada cálculo registrado conserva su texto, su motor y su huella.

## Cuánto cambia

La dosis de comida sube `fibra × factor / ratio` unidades cuando la fibra superaba el umbral y era menor que los
hidratos; en cualquier otra comida es la misma. Ejemplo sintético con ratio 10 g/U, factor 0,5 y umbral 5 g:

| Comida | Antes | Ahora | Diferencia |
|---|---:|---:|---:|
| 60 g HC, 4 g de fibra | 6,0 U | 6,0 U | 0 |
| 60 g HC, 12 g de fibra | 5,4 U | 6,0 U | +0,6 U |
| 60 g HC, 20 g de fibra | 5,0 U | 6,0 U | +1,0 U |
| 20 g HC, 15 g de fibra (legumbre) | 1,25 U | 2,0 U | +0,75 U |

Antes del redondeo. Con otro ratio la diferencia cambia en proporción: a 5 g/U es el doble. El techo de IOB, el bolo
máximo y la parada por glucosa baja se aplican como siempre.

## Riesgos

- **Hidratos que sí incluyan la fibra** (una etiqueta de EE. UU.): la dosis saldría alta. La pantalla del código de
  barras ya lo advierte y el prompt de la foto le pide al modelo que la quite.
- **Un ratio ajustado con la resta puesta** puede quedarse corto de gramos por unidad en comidas con mucha fibra: si
  tras el cambio esas comidas acaban bajas, lo que hay que revisar es el ratio, no la fibra.
- **Uso en paralelo.** En comidas con fibra por encima del umbral, Next dará más que `bolus_ai`.

## Vectores de Legacy y sombra

- Los 23 vectores de nutrición no se han tocado. `CandidateNutritionTest` ejecuta la fórmula de fibra de Legacy en la
  prueba y exige, bit a bit, los números de Legacy con los hidratos que esa fórmula deja. Otra prueba exige que solo los
  cuatro vectores con descuento den más con los hidratos de la comida, y exactamente `fibra × factor / ratio`.
- La repetición en sombra (ADR 0030) clasifica estos casos como `DECLARED_DIVERGENCE` con
  `divergence.fiber_not_deducted`, solo si con los hidratos que dosificó Legacy salen todos sus números. Si no, sigue
  siendo `MISMATCH`; si esos hidratos no caben en tres decimales, `NOT_COMPARABLE`.

## Pruebas

- Regresión: `NutritionCalculationTest.fibreIsNeverDeductedWhateverTheProfileStillStores` fallaba con el motor
  `0.14.0-candidate` (7,4 U en lugar de 8,0 U).
- Lo demás no se mueve: con la fibra sin restar y la versión, el códec y los hechos aún como estaban, todas las huellas
  fijadas de modos, flecha, añadido a una comida y auditoría seguían coincidiendo. Se volvieron a capturar después, solo
  por la identidad del punto 5.
- `CandidateNutritionTest`: ninguna fibra, ni desconocida, cambia un paso, el total o el reparto; la que no es un número
  bloquea. `ProfileNutritionRulesTest`: los dos campos siguen en todos sus esquemas y sobreviven a otra edición.
- No probado en el Pixel: espera el visto bueno del propietario.

## Alternativas descartadas

- Poner el factor a `0` en el perfil: depende de un ajuste, y otra persona u otra copia volvería a restar.
- Preguntar en cada comida si los hidratos llevan fibra: todas las fuentes del propietario son netas.
- Borrar los dos campos con un esquema nuevo: obligaría a migrar perfiles y copias sin ganar nada.

## Reversión

Revertir el commit. Los ajustes de fibra guardados siguen en el perfil y vuelven a aplicarse.
