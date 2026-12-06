# ADR 0077: punto de inyección junto al total, basal rellenada con la última dosis, respuesta al tocar, estimación sin margen y «Más» sin atajos

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, tras usar Next en el Pixel («diría
  que no aparece el mapa corporal del abdomen cuando calcula el bolo», «el valor
  de la última basal debe de aparecer rellenado en el campo de la basal», «los
  botones de aceptar son completamente planos, no da la sensación o no se sabe
  que se han pulsado», «elimina la parte del texto debajo de la gráfica de la
  predicción, que dice 8 de cada 10 veces ha quedado entre… no aporta nada»,
  «es un poco confuso dentro del menú "más": centro móvil y ajustes del móvil
  parece que fueran lo mismo», «revisa el resto de menús que hay que son solo
  accesos directos, por ejemplo predicción»); Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. No cambia el motor, sus reglas,
  los bloqueos ni lo que se persiste
- Fuente de Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487`,
  `frontend/src/pages/BasalPage.jsx` (`const [dose, setDose] = useState('')` y
  `setDose('')` tras guardar): en `bolus_ai` la dosis empieza en blanco
- Modifica: ADR 0046 (formulario de Basal), ADR 0056 §3 (dónde va el punto de
  inyección en Bolo), ADR 0076 §5 (texto bajo la línea de tendencia), ADR 0058
  §1 (inventario de «Más»), ADR 0040 y ADR 0057 (la pantalla Predicción) y
  ADR 0017 B10 (la lista de destinos que fija `verify.ps1` pierde uno)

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

5. **«Más» sin atajos ni copias.** Una pantalla que solo enlaza otras o
   repite lo que otra ya enseña se quita; lo que aportaba algo propio se queda
   con su nombre real.

   | Antes | Qué era | Ahora |
   |---|---|---|
   | Centro móvil (`native/mobile`) | enlaces a Inicio, Comidas importadas, Sin conexión, diagnóstico y Ajustes del móvil, con un texto de integraciones «pendientes» ya falso | se quita |
   | Sin conexión (`native/bolus`) | la misma pantalla sin cálculo que «Calculadora de emergencia»; solo se llegaba por Centro móvil | se quita; Bolo ya calcula sin conexión y la calculadora de contingencia (LF-008) sigue pendiente en «Calculadora de emergencia» |
   | Ajustes del móvil (`native/settings`) | el enlace de MyFitnessPal, una tarjeta de Dexcom «pendiente» ya falsa y enlaces a diagnóstico y Ajustes | se llama **MyFitnessPal**: el enlace y el acceso a Comidas importadas, sin «Función local pendiente» |
   | Estado de sincronización (`native/diagnostics`) | Diagnóstico | se llama **Diagnóstico**, como en toda la documentación |
   | Predicción (`/forecast`) | la gráfica, «Glucosa futura» y el carril de Inicio, más «¿Y si…?» | se llama **¿Y si…?**: el carril de lo anotado y el formulario; la gráfica y «Glucosa futura» quedan solo en Inicio |
   | Nightscout (`/nightscout-settings`) | la misma tarjeta que Ajustes → Nightscout, que la enlazaba | se quita; queda la pestaña de Ajustes |
   | Ajustes → Logs | un enlace a Diagnóstico | se quita |

   Ninguna capacidad se pierde: lo quitado no hacía nada propio. Las pantallas
   que siguen vacías porque su función no existe aún (Aprendizaje, Sugerencias,
   Mi perfil, Calculadora de emergencia) no se tocan aquí.

   **Adenda 2026-12-06.** El propietario decidió no portar el aprendizaje de
   Legacy (LF-018: «Registrar no portado»; motivo y recuentos en el inventario
   funcional) y pidió quitar su entrada: «habria que elimnar la entrad de ese
   menu en la app si no se porta». Se quitan «Aprendizaje» (`/learning`),
   «Sugerencias» (`/suggestions`) y Ajustes → «Aprendizaje (ML)»: solo decían
   «no disponible». Las sugerencias de ISF siguen en Ajustes → Análisis
   (ADR 0073). El grupo de «Más» que las contenía pasa a llamarse «Registro y
   análisis». Una ruta guardada de una de ellas restaura Inicio
   (`AppNavigationTest`).

## Consecuencias

- `usableForTreatment` sigue en `false`; los bloqueos fail-closed y los códigos
  no cambian. La basal sigue siendo una nota local que no entra en el IOB ni
  en el bolo.
- Una dosis de basal rellenada se puede guardar sin tocarla: es la intención.
  Si no era la de hoy, se corrige o se anula desde el historial (ADR 0046).
- iOS: la vibración y el rebote son de plataforma y quedan tras la capa de
  vista; el resto es orden de pantalla y texto.
- `BlockingDetails.destinations` queda en Bolo, Calculadora de emergencia y
  Diagnóstico; `verify.ps1` fija la lista nueva, más corta (ADR 0017, B10).
  Una ruta guardada de una pantalla quitada restaura Inicio.
- «¿Y si…?» ya no lee las lecturas de Dexcom ni el historial de resultados.
- Pruebas: `PresentationTest`, `AppNavigationTest` y `BlockingDetailsTest`
  (menú y destinos); en el dispositivo, `NavigationDeviceTest`,
  `WhatIfDeviceTest` y `MfpLinkDeviceTest`.
- Pruebas: `BasalScreenTest` (formulario rellenado, unidades tal como se
  guardaron, en blanco sin dosis), `PressFeedbackTest`, `ForecastBandBlockTest`;
  en el dispositivo, `BasalDeviceTest` (relleno, en blanco tras guardar, mensaje
  junto al botón, pulsación en el botón reconstruido), `ActivityDeviceTest`
  (orden bajo el total y resultado a la vista) y `ForecastBandDeviceTest`.
