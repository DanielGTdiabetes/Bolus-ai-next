# ADR 0077: punto de inyección junto al total, basal rellenada con la última dosis, respuesta al tocar y estimación sin margen

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, tras usar Next en el Pixel («diría
  que no aparece el mapa corporal del abdomen cuando calcula el bolo», «el valor
  de la última basal debe de aparecer rellenado en el campo de la basal», «los
  botones de aceptar son completamente planos, no da la sensación o no se sabe
  que se han pulsado», «elimina la parte del texto debajo de la gráfica de la
  predicción, que dice 8 de cada 10 veces ha quedado entre… no aporta nada»);
  Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. No cambia el motor, sus reglas,
  los bloqueos ni lo que se persiste
- Fuente de Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`,
  `frontend/src/pages/BasalPage.jsx` (`const [dose, setDose] = useState('')` y
  `setDose('')` tras guardar): en `bolus_ai` la dosis empieza en blanco
- Modifica: ADR 0046 (formulario de Basal), ADR 0056 §3 (dónde va el punto de
  inyección en Bolo) y ADR 0076 §5 (texto bajo la línea de tendencia)

## Contexto

1. El mapa corporal de Bolo sí se dibujaba (ADR 0056), pero al final de la
   pantalla: tras «Calcular bolo» la pantalla no se movía y debajo del total
   iban «Ver desglose» y «Con este bolo» antes del punto de inyección. Es la
   segunda vez que el propietario no lo encuentra.
2. El formulario «Anotar basal» empezaba sin unidades, como el de `bolus_ai`.
3. Next reconstruye la pantalla casi en cada toque. El botón tocado se
   descarta antes de que se dibuje su onda, que además era del color del fondo,
   y el mensaje de «Guardar» en Basal quedaba arriba de la tarjeta, fuera de la
   vista bajo el mapa corporal. El toque parecía ignorado.

## Decisión

1. **Punto de inyección junto al total.** Lo que anota la dosis (fila «Punto
   de inyección» con «Toca: …» y el mapa, «Cantidad puesta» y el botón) va
   justo debajo de la tarjeta del total, antes de «Ver desglose» y de «Con este
   bolo». «Calcular bolo» lleva el resultado arriba de la pantalla. Al editar
   un campo, ese bloque desaparece con el resultado para el que se dibujó. La
   causa de una dosis que no se anota se dice junto al botón.
2. **Basal rellenada con la última dosis.** Al entrar en Basal, «Dosis (U)»
   empieza con las unidades de la última dosis en vigor del registro y una
   línea dice de cuándo es («Rellenada con la última basal, del …. Cámbiala si
   hoy es otra.»). Es un dato que la persona anotó, no un valor de la app: sin
   dosis en el registro, o con el registro ilegible, el campo queda en blanco y
   en blanco se rechaza, como antes. Nada se guarda sin «Guardar». Tras guardar,
   el formulario siguiente empieza en blanco hasta volver a entrar, para que un
   segundo toque no anote la dosis dos veces. Next se aparta aquí de
   `bolus_ai`, que empieza siempre en blanco. El mensaje de lo guardado o
   rechazado va junto al botón.
3. **Respuesta al tocar** (`PressFeedback`). Todo botón tocado con el dedo da
   la vibración corta del teléfono (la que el sistema tenga activada) y un
   pequeño rebote; si la pantalla se reconstruye, el botón con la misma
   etiqueta enseña la pulsación que el anterior no pudo. La onda es del color
   de acento (o de la tinta del botón relleno), visible en claro y oscuro. No
   retrasa, ejecuta ni bloquea ninguna acción, y un clic de accesibilidad o de
   una prueba no pasa por él.
4. **Estimación sin margen en texto.** Bajo la línea de tendencia la tarjeta
   dice solo «Hacia dónde va: a las 2 h, alrededor de N mg/dL.». El margen
   sigue dibujado en la gráfica y descrito en Diagnóstico. La banda sin línea
   (ADR 0057) no cambia.

## Consecuencias

- `usableForTreatment` sigue en `false`; los bloqueos fail-closed y los códigos
  no cambian. La basal sigue siendo una nota local que no entra en el IOB ni
  en el bolo.
- Una dosis de basal rellenada se puede guardar sin tocarla: es la intención.
  Si no era la de hoy, se corrige o se anula desde el historial (ADR 0046).
- iOS: la vibración y el rebote son de plataforma y quedan tras la capa de
  vista; el resto es orden de pantalla y texto.
- Pruebas: `BasalScreenTest` (formulario rellenado, unidades tal como se
  guardaron, en blanco sin dosis), `PressFeedbackTest`, `ForecastBandBlockTest`;
  en el dispositivo, `BasalDeviceTest` (relleno, en blanco tras guardar, mensaje
  junto al botón, pulsación en el botón reconstruido), `ActivityDeviceTest`
  (orden bajo el total y resultado a la vista) y `ForecastBandDeviceTest`.
