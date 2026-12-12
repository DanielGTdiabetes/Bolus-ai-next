# ADR 0107: añadido a una comida que ya tiene su dosis, sin corrección por glucosa alta

- Estado: **aceptado e implementado el 2026-12-12** (pruebas JVM; sin probar en el Pixel)
- Fecha: 2026-12-12
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («uso Fiasp, entonces un punto intermedio y creo que la mejor forma son
  los bolos duales, administrar una parte antes de comer y el resto según lo que hayas comido de más»; a «¿Quieres
  que añada a Next ese "añadir hidratos a la comida" que calcule solo el extra, sin corrección?», «Sí, añádelo»;
  «un recálculo, que pueda venir también del escáner o de myfitnesspal o manualmente como lo hace ahora el bolo»);
  Claude lo técnico
- Evidencia clínica requerida: validación final pendiente. La regla es candidata (`usableForTreatment = false`) y no
  añade ninguna cifra
- Amplía: ADR 0024 (motor único), ADR 0039 (cálculo sin glucosa), ADR 0079 (corrección retenida con alcohol),
  ADR 0090 (redondeo según la flecha), ADR 0091 (la segunda dosis no se recalcula)

## Contexto

El propietario usa insulina ultrarrápida con pluma y quiere ponerse antes de comer la dosis de lo que seguro va a
comer y, si come más, una segunda dosis solo por lo de más.

Lo publicado, leído el 2026-12-12:

- Ficha técnica de Fiasp (AEMPS/EMA): de 0 a 2 minutos antes de la comida, «con la posibilidad de administrarse
  hasta 20 minutos después del inicio de la comida».
- Ensayo onset 1 (26 semanas, DM1): la dosis 20 minutos después de empezar a comer fue no inferior a la insulina
  aspart antes de comer, con una HbA1c unas 0,10 décimas peor; la ventaja en la glucosa posprandial se vio con la
  dosis antes de comer.
- Ensayo PRONTO-T1D (lispro ultrarrápida): mismo patrón, HbA1c unas 0,13 décimas peor con la dosis después.

Qué hacía Next con un segundo cálculo solo con los gramos de más:

- La comida se dosifica entera: el IOB solo compensa una corrección positiva (paso `iob` del motor, como Legacy).
- La corrección se calcula de nuevo con la glucosa del momento, que está subiendo por la comida recién hecha. El IOB
  de la primera dosis la compensa solo hasta donde llega: con una primera dosis pequeña y una glucosa alta, el
  resultado suma corrección encima de una dosis que aún actúa y de unos hidratos que aún se absorben.
- El redondeo según la flecha (ADR 0090) redondea hacia arriba con la flecha subiendo, que es lo normal tras comer.

`bolus_ai` (`main` `e48c4ab896751091f323379b17c6211aff793487`) no tiene esta declaración: un segundo cálculo corrige
la glucosa otra vez. No hay regla de Legacy que portar.

## Decisión

1. **Declaración en Bolo.** La tarjeta de la comida lleva la elección «Comida completa» / «Añadido a una comida».
   Nace en «Comida completa», nunca se preselecciona y se vacía con el formulario al anotar la dosis (ADR 0082).
   Vale con cualquier origen de los hidratos: escritos a mano o de la comida elegida (Escanear, MyFitnessPal, Mis
   platos, Comidas). Un bolo de «Solo corrección» nunca es un añadido.
2. **Qué cambia en el cálculo** (`CandidateRequest.mealAddition`, reglas `meal-addition-candidate-v1`):
   - los hidratos, la fibra, la grasa y la proteína indicados se dosifican con los mismos pasos de siempre;
   - una corrección **positiva** no se suma: el paso `correction` vale 0 y deja el hecho
     `meal_addition_withheld_correction_u` con lo que no se sumó;
   - una corrección **negativa** sigue reduciendo la dosis y la parada por glucosa baja sigue parando: quitar la
     glucosa del cálculo habría quitado también esas dos protecciones;
   - el redondeo de la parte de ahora es siempre al paso más cercano (`trend_rounding.meal_addition`).
3. **Lo que no se toca.** Sin glucosa utilizable el resultado lleva el aviso del ADR 0039. Con modo alcohol es su
   regla la que retiene la corrección. Con modo enfermo, el suplemento sigue sus propias reglas, que ya esperan 2 h
   desde cualquier insulina rápida (ADR 0082). El techo de IOB, el bolo máximo, el ejercicio, Warsaw y el reparto del
   dual se aplican igual. El aviso de apilamiento sigue saliendo cuando corresponde: es cierto.
4. **Sin cifras en el cálculo.** No hay límite de minutos desde la comida ni desde la primera dosis: el cálculo no
   lee ninguno. Tampoco se detecta solo que un cálculo es un añadido: es una declaración.
5. **Trazabilidad.** La declaración entra en la huella (`meal_addition=declared:rule_set=…`, solo cuando está) y el
   resultado lleva `meal_addition.declared` y, si retuvo algo, `meal_addition.correction_withheld`. El registro de
   auditoría de una dosis anotada así es v8 y termina con el bloque `meal_addition.*`.
6. **En pantalla.** La cabecera de la tarjeta dice «· añadido»; bajo la elección, una ayuda de dos frases. El
   resultado dice «Añadido a una comida que ya tiene su dosis» y, si retuvo corrección, la cifra no sumada.
7. **Sugerencia** (propietario, 2026-12-12: a «¿Qué es lo más recomendable?», la recomendación fue mantener la
   declaración manual y sugerirla; «Añade la sugerencia»). Con una dosis anotada en los últimos 90 minutos, Bolo
   muestra sobre «Calcular» «Hay una dosis anotada a las hh:mm. Si esto es lo que comes de más en esa comida, toca
   aquí para marcarlo como añadido». Un toque marca «Añadido a una comida»; nada más.
   - Los 90 minutos no son una regla publicada: los eligió el propietario («90 minutos», entre 60, 90 y 120) para
     que la sugerencia cubra una comida entera, postre incluido. Los 20 minutos aceptados primero (el margen de la
     ficha técnica de Fiasp para la dosis tras empezar a comer) dejaban fuera el postre, que era su caso. Solo
     decide cuándo se ve la línea (`MealAdditionHint.WINDOW_MS`); ninguna dosis, límite ni bloqueo lo lee.
   - Nunca marca la declaración por sí sola: ignorarla deja la petición y la huella como estaban.
   - No se sugiere con el registro de dosis sin leer o ilegible, con una dosis de hora posterior a ahora, con el
     añadido ya marcado ni en «Solo corrección». El registro no distingue una dosis de comida de una de
     corrección: se sugiere con cualquiera, y por eso solo pregunta.

## Lo que no cambia

- Sin la declaración, la petición, la huella, el resultado y el registro de auditoría son los de antes, byte a byte
  (`CandidateMealAdditionTest`, con los hashes de referencia de `CandidateTemporaryModesTest`). La versión del motor
  sigue en `0.14.0-candidate`.
- La cobertura de una comida importada (ADR 0064) sigue dosificando solo los gramos nuevos; el añadido es
  independiente y se puede declarar también ahí.
- La tarjeta de la segunda dosis de un dual (ADR 0091) sigue sin recalcular.
- No se emite ni sincroniza nada distinto: la dosis anotada sigue el camino de siempre (ADR 0092).
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

## Límites declarados

- El cálculo no comprueba cuánto hace de la comida ni de su dosis. La ficha técnica de Fiasp cubre hasta 20 minutos
  desde el inicio de la comida; más tarde, la insulina llega después que los hidratos.
- Declarar un añadido sin que lo sea deja una glucosa alta sin corregir. El resultado lo dice con la cifra.

## iOS

La regla está en el motor compartido y la declaración es un campo del formulario: el cliente iOS la reutiliza sin
código de plataforma.

## Pruebas

- `CandidateMealAdditionTest` (motor, 11): sin declarar es idéntico; glucosa alta sin corrección y con la cifra
  retenida; el IOB no reduce los hidratos; glucosa bajo el objetivo reduce; parada por glucosa baja; sin glucosa;
  glucosa ilegible e hidratos desconocidos bloquean; modo alcohol; la flecha no mueve el redondeo; la huella.
- `MealAdditionAppTest` (app, 9): el formulario no nace como añadido; la declaración llega al motor desde cada
  origen; «Solo corrección» nunca es añadido; cabecera y pliegue; registro de auditoría v8; textos del resultado;
  la sugerencia en sus bordes (90 min justos, un milisegundo más, hora futura, registro ilegible) y que no declara.
- Sin prueba en el Pixel.
