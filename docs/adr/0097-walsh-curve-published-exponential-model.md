# ADR 0097: la curva Walsh pasa al modelo exponencial publicado (oref0 y Loop)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase y criterio de aceptación: fase 7 (uso en paralelo); LF-005 (IOB) y
  LF-015 (gráfica «Lo que queda por actuar»)
- Responsables de decisión: el propietario, tras su informe con captura de
  Inicio («no cuadra la curva de la insulina, la hora que indica de
  finalización ni con la que queda»). A «¿Corrijo la curva Walsh con la
  fórmula publicada, o prefieres cambiar tú la curva en Ajustes?»: «Sí,
  corrígela». Claude, lo técnico (delegación de 2026-11-28)
- Evidencia clínica requerida: modelo publicado y usado por sistemas de asa
  cerrada de código abierto; sigue siendo regla candidata con validación
  pendiente (`usableForTreatment = false`)
- Modifica: ADR 0026 (curva `walsh` portada de Legacy) y ADR 0071 (actividad
  `walsh` de Autosens). No cambia ninguna otra curva
- Legacy: `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
  `git ls-remote` el 2026-12-07); `curves.py` es igual en `bcac891`. Solo
  lectura

## Contexto

El propietario tiene la curva `walsh`, DIA 5,5 h y pico 75 min. A las 14:56,
97 minutos después de 4 U, Inicio decía 0,984 U de insulina activa y la
gráfica llegaba casi a cero hacia las 17:00, aunque el texto decía que se
acababa a las 18:50. La cifra era exactamente la del motor, así que el fallo
no estaba en el dibujo.

`bolus_ai` (`backend/app/services/math/curves.py`, `exponential_iob` y
`exponential_activity`) usa como actividad `(1 − t/D)·e^(−t/τ)`, con
`τ = pico·(1 − pico/D)/(1 − 2·pico/D)`. El modelo exponencial publicado del que
sale esa `τ` (OpenAPS oref0, `lib/iob/calculate.js`; LoopKit,
`ExponentialInsulinModel`; también AndroidAPS y Trio) tiene actividad
`S/τ²·t·(1 − t/D)·e^(−t/τ)`. A Legacy le falta el factor `t`: su insulina
actúa al máximo en el momento de ponerla, decrece desde ahí y el pico no
existe. El pico solo cambia `τ`.

Con los ajustes del propietario, la insulina que queda de 4 U:

| Tiempo desde el bolo | 97 min | 160 min | 220 min | 280 min |
| --- | --- | --- | --- | --- |
| Legacy | 0,99 U | 0,33 U | 0,09 U | 0,01 U |
| Modelo publicado | 2,23 U | 1,02 U | 0,35 U | 0,06 U |

Consecuencia para la seguridad: el IOB sale por debajo del real en las
primeras horas. En Bolo el IOB se resta de la corrección, así que una
corrección poco después de un bolo salía más alta de la que corresponde.
`bolus_ai` tiene el mismo comportamiento.

## Decisión

1. `InsulinCurve.WALSH` es el modelo exponencial publicado, con la misma
   `τ`, `a = 2τ/D` y `S = 1/(1 − a + (1 + a)·e^(−D/τ))`:
   - insulina que queda: `1 − S·[(t²/(τ·D) − (1 − a)(t/τ + 1))·e^(−t/τ) + (1 − a)]`,
     que es la expresión de oref0 con `(1 − a)` multiplicado dentro, para que
     `a = 1` (pico cerca del 29 % de la DIA) no divida por cero. Vale 1 al
     ponerla y 0 desde la DIA, nunca es negativa;
   - actividad: `S/τ²·t·(1 − t/D)·e^(−t/τ)`, cero al ponerla, máxima en el
     pico y con área 1 en la DIA.
2. La validación de la acción sigue bloqueando con
   `iob.action.walsh_peak_incompatible` un pico en la mitad de la DIA o
   después (`τ ≤ 0`), y ahora también una escala `S` no finita o no positiva
   (`InsulinCurves.walshValid`). El IOB, Autosens y la comprobación de ISF usan
   la misma comprobación.
3. Se usa en todo lo que lee la curva: IOB de Inicio y de Bolo, la gráfica
   «Lo que queda por actuar» y «¿Y si…?», la actividad de Autosens y el IOB de
   la comprobación de ISF.
4. El código guardado sigue siendo `walsh` (ningún ajuste se migra). En
   Ajustes → Cálculo la curva se llama «Exponencial (Walsh)» y la ayuda del
   pico explica la forma.
5. Versión del motor `0.14.0-candidate`. El conjunto de reglas del IOB no
   cambia de nombre: la auditoría de cada cálculo guarda la versión del motor,
   la curva, la DIA y el pico.
6. Bilineal, lineal y las tablas Fiasp y NovoRapid no cambian.

## Divergencia declarada de Legacy y pruebas

- Los vectores capturados de Legacy no se tocan. `LegacyWalshReference`
  (solo en pruebas) es la fórmula de Legacy, operación a operación. Con ella,
  cada vector de Walsh sigue comprobando, bit a bit, lo que calcula Legacy, y
  la prueba exige que el motor dé el modelo publicado y otro total.
- Autosens y la comprobación de ISF listan los vectores que cambian con la
  curva (17 y 2). Esos vectores deben seguir siendo distintos de Legacy y el
  resto deben coincidir exactamente; un vector que vuelva a coincidir hace
  fallar la prueba hasta que se quite de la lista.
- `WalshPublishedModelTest` compara con la expresión original de oref0
  calculada aparte (cuatro puntos, `1e-12`) y comprueba que la insulina
  restante empieza en 1, acaba en 0 y solo baja; que la actividad vale cero al
  ponerla, tiene el máximo en el pico y suma 1; que restante y actividad
  describen la misma curva; que `a = 1` no rompe; y el caso del propietario
  (4 U, 97 min, DIA 5,5 h, pico 75: 2,23 U).
- Las huellas fijadas de las pruebas de modos y de redondeo según la flecha se
  vuelven a capturar solo por la versión: con `0.13.0-candidate` las anteriores
  seguían coincidiendo con el cambio hecho.
- La reproducción en sombra no cambia: usa el IOB que guardó la traza de
  Legacy, no la curva.

## Consecuencias

- Durante la comparación con `bolus_ai`, el IOB de Next será más alto que el
  suyo en las primeras horas después de un bolo y el bolo de corrección,
  más bajo. Es la divergencia buscada.
- La gráfica «Lo que queda por actuar» baja de forma suave, empieza a bajar
  despacio y se acaba a la DIA, como dice su texto.
- Además, en la gráfica, una etiqueta de hora que se montaría sobre la anterior
  («Ahora» y una hora en punto justo después) conserva su línea pero no su
  texto.
- No concede autoridad de tratamiento ni aprueba reglas clínicas.

## Alternativas descartadas

- Mantener la fórmula de Legacy por paridad: deja un IOB demasiado bajo.
- Que el propietario elija la tabla NovoRapid o Fiasp: arregla su caso pero
  deja mal la curva para quien siga con Walsh. Las tablas siguen disponibles.
