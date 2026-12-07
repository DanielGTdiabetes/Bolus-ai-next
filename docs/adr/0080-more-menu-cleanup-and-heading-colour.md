# ADR 0080: «Más» sin «¿Y si…?», «Mi perfil» con los modos, Ajustes sin «Bot» y la glucosa en rojo o naranja

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, tras usar la app; Claude lo técnico
- Evidencia clínica requerida: ninguna. No cambia el motor, sus reglas, los
  bloqueos ni lo que se persiste
- Fuente de Legacy: ninguna nueva. Los límites del color son reglas ya trazadas
  de `CandidateGlucoseAlertRules` (ADR 0053, Legacy `e48c4ab`)
- Modifica: ADR 0068 («¿Y si…?» en Predicción), ADR 0079 (dónde se cambian los
  modos), ADR 0057 y 0076 (presentación de «Glucosa futura»)

## Contexto

El propietario, el 2026-12-06:

- «¿Y si…?» «no creo que realmente aporte nada, ya que no da un resultado,
  realmente parece que no sirve para nada». Solo decía la insulina y los hidratos
  que quedarían por actuar, no una glucosa; Bolo ya lo enseña con la dosis
  calculada («Con este bolo») e Inicio, con lo anotado.
- «El menú "Mi perfil" no está conectado a los perfiles modo enfermedad o modo
  alcohol». La pantalla decía «Modo enfermedad: estado no disponible», ya falso
  desde el ADR 0079, y una «Información de cuenta» sin cuenta: «no sé a qué se
  refiere y si realmente sirve para algo».
- «En Ajustes aparece el menú Bot, que creo que queda descartado». Solo decía
  «sin conectar»; los avisos ya son notificaciones del móvil (LF-026, decisión
  del 2026-12-04).
- «Cuando la gráfica de Glucosa futura vaya hacia hipoglucemia o hiperglucemia,
  estaría bien que el color del dato apareciera en rojo». Después, para la
  glucosa actual de Inicio: «Sí, ponla en rojo», y para las dos: «utiliza rojo
  y naranja, naranja cuando se acerque a los valores de límites».

## Decisión

1. Desaparecen la entrada «¿Y si…?» de «Más» y su destino. Una ruta guardada
   suya restaura Inicio. Los avisos de glucosa que llevaban allí («Ver
   tendencia», «Revisar») llevan a Inicio, donde están la tendencia, «Glucosa
   futura» y lo que queda por actuar. «Con este bolo» de Bolo no cambia.
2. «Mi perfil» enseña los interruptores de modo enfermo y modo alcohol: el
   mismo estado guardado que usa Bolo para calcular y que enseña Inicio. Se
   guarda al tocar, con su hora de inicio o de fin y sus consejos. Las cetonas
   se siguen anotando en Bolo, junto al cálculo que las usa. Se quitan
   «Información de cuenta» (Next no tiene cuenta) y el enlace repetido a Ajustes.
3. Ajustes pierde la pestaña «Bot».
4. La glucosa actual (Inicio y Bolo) y la cifra de «Glucosa futura» cambian de
   color con los límites que ya usan los avisos de glucosa
   (`CandidateGlucoseAlertRules`, trazados de Legacy `e48c4ab`); no se crea
   ninguno nuevo:
   - rojo por debajo de 70 mg/dL (`PREDICTED_LOW_BELOW_MGDL`) o desde 180
     (`HIGH_AT_OR_ABOVE_MGDL`);
   - naranja de 70 a 90 (`DROP_PREDICTED_AT_OR_BELOW_MGDL`) o de 160 a 179
     (`RISE_PREDICTED_AT_OR_ABOVE_MGDL`);
   - el color de siempre entre medias.
   En «Glucosa futura» cuenta el punto más alejado de la estimación central (la
   línea de tendencia o la mediana de la banda) en sus 2 h. Una lectura caducada
   no enseña cifra y no cambia de color. Es solo color: no entra en ninguna
   dosis ni genera avisos.
5. Ampliación del 2026-12-06 (informe del propietario: «la gráfica de la
   glucosa también [debería cambiar] de color cuando pasara los límites igual
   que la que muestra la glucosa futura»): en la gráfica de glucosa de Inicio
   cada lectura se pinta con esos mismos límites, rojo o naranja, y el color de
   siempre entre medias. No se dibuja ningún rango objetivo ni se une nada; las
   marcas de dosis y comidas no cambian. Ajustes pierde además «Fuentes
   glucosa», que enseñaba la misma pantalla que «Dexcom», la única fuente.

## Consecuencias

- La simulación `/whatif` queda cubierta por «Con este bolo» y la tarjeta de
  Inicio; el inventario lo anota como decisión del propietario.
- Pruebas: `WhatIfBlockTest` (solo «Con este bolo»), `GlucoseChartBlockTest`
  (color de cada lectura, punto 5), `ForecastBandBlockTest` y
  `DexcomReadingBlockTest` (rojo y naranja por límites), `PresentationTest`, `AppNavigationTest`,
  `TestCalculationDeviceTest` («Mi perfil» cambia el modo que usa Bolo),
  `ForecastBandDeviceTest` y `NavigationDeviceTest`.
