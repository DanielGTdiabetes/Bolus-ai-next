# ADR 0037: registro local de comidas y COB candidato

- Estado: **aceptado e implementado el 2026-12-03** (pruebas JVM y de
  dispositivo; véase «Pruebas»)
- Fecha: 2026-12-03
- Ampliado por: ADR 0045 (corregir un registro con un evento enlazado, hora declarada, nota, periodo a medida; esquemas v2)
- Modificado por: ADR 0095 (`carbcurves` portado detrás de un interruptor apagado por defecto; punto 2)
- Fase y criterio de aceptación: fases 3 (regla trazada en el motor único), 4
  (persistencia local) y 7; cobertura funcional de LF-009, LF-010 y LF-029
- Responsables de decisión: el propietario decidió el 2026-12-03 que el COB
  es el de `bolus_ai` («debe de estar igual que en bolus_ai»); Claude para lo
  técnico (delegación de 2026-11-28)
- Evidencia clínica requerida: regla observada en Legacy, candidata, con
  validación pendiente (AGENTS.md §3, «Autorización de desarrollo y pruebas»).
  El COB es informativo: no entra en ninguna dosis, igual que en Legacy
- Amplía: ADR 0028 (registro local de dosis) y ADR 0036 (Inicio e Historial)

## Contexto

El ADR 0036 dejó el COB de Inicio sin dato y el Historial sin comidas porque
Next no guardaba lo que se come con su hora ni tenía regla de COB. El
propietario fijó el criterio: el COB de Next es el de `bolus_ai`.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`
(LEGACY_SOURCE_MAP §12).

- `backend/app/services/iob.py::compute_cob_from_sources` reúne hidratos de los
  eventos locales, de las entradas que le pasa quien llama y de la tabla
  `treatments` (últimas 6 h, `carbs > 0`), descarta las que no tienen hora
  legible, las ordena por hora y elimina duplicados entre fuentes con varias
  heurísticas (mismos hidratos a menos de 15 min, o a 1 h o 2 h ± 5 min; dos
  entradas sin insulina a menos de 5 min: se queda la mayor).
- El modelo sale de la variable `COB_MODEL`, por defecto `linear`. Ningún
  archivo de despliegue del SHA la define. Con `carbcurves` usaría
  `CarbCurves` (el mismo modelo biexponencial del pronóstico, LF-015) y vuelve
  a `linear` si alguna entrada no tiene macronutrientes.
- `compute_cob_linear` con `duration_hours=4.0`: cada entrada conserva
  `gramos × (1 − minutos/240)`, `0` desde los 240 min; una entrada con hora
  futura cuenta entera; el total nunca es negativo.
- `api/bolus.py::get_iob` devuelve `round(total_cob, 0)` y `HomePage.jsx` lo
  muestra en gramos enteros; sin entradas no hay total y la pantalla muestra 0.
- El COB no entra en el cálculo del bolo (los 325 cálculos reales coinciden sin
  él, ADR 0030); lo usan Inicio, el bot y el pronóstico.

## Decisión

1. **Regla.** `CandidateCob` (`shared/bolus-engine`, paquete `engine.cob`)
   reimplementa el modelo lineal de 4 h, con suma en orden de hora como Legacy.
   Conjunto `legacy-cob-linear-candidate-v1`, validación `pending`,
   `usableForTreatment = false`. Paridad bit a bit en 10 vectores capturados
   con `scripts/legacy-vectors/capture_cob_vectors.py`, que `verify.ps1`
   reproduce desde el SHA fijado.
2. **Diferencias deliberadas, todas fail-closed.**
   - El historial declara desde cuándo es completo; si no cubre las últimas
     4 h, el COB se bloquea (`cob.history.insufficient_window`). Legacy calcula
     con lo que haya. Retirada el 2026-12-04 por ADR 0055: Next también calcula
     con lo que haya y deja el código `cob.history.shorter_than_window`.
   - Una entrada con hora posterior al instante de cálculo bloquea
     (`cob.history.future_entry`); Legacy la cuenta entera.
   - Historial ilegible, sin leer o sin empezar: sin dato, nunca `0 g`.
   - No se porta la fusión de duplicados: en Next hay un solo registro con
     identidad por anotación, no varias fuentes que se pisan.
   - `carbcurves` no se porta: no es el modelo en uso. El propietario confirmó
     el 2026-12-03 que no definió `COB_MODEL` en producción («no toqué
     COB_MODEL, es el lineal por defecto»).
3. **Registro local de comidas.** Módulo común `shared/meal-log` sin
   dependencias, a imagen del registro de dosis: eventos append-only (inicio
   del registro, comida, anulación), clave de idempotencia, hora del reloj
   inyectado. Una comida guarda hidratos (obligatorios; `0` es un dato) y, si
   se declararon, fibra, grasa, proteína y nombre; lo no declarado queda
   desconocido, nunca `0`. Puede nombrar la dosis anotada en el mismo acto.
   Adaptador Android `meallog/SqliteMealLog`, `meal-log.db` v1, con triggers
   que impiden modificar o borrar y la misma barrera de instrumentación que
   los demás almacenes.
4. **Bolo.** Bajo el registro de dosis hay un «Registro de comidas (local)»:
   se empieza una vez, declarando que desde entonces se anota todo lo que se
   come con hidratos; permite anotar una comida sin bolo (por ejemplo, una
   corrección de hipoglucemia) y anular. Al registrar el total de un cálculo
   como bolo puesto, la comida de ese cálculo (hidratos y los nutrientes
   conocidos, y el nombre si venía de una comida elegida) se anota a
   continuación, enlazada a la dosis. Son dos anotaciones: si la segunda falla,
   la dosis queda guardada y se muestra el código del fallo.
5. **Inicio.** La celda COB muestra el resultado del motor en gramos enteros
   (mitad al par, como `round` de Legacy; solo presentación) o «Sin dato» con
   su causa. «Actividad reciente» mezcla dosis y comidas.
6. **Historial.** Dosis y comidas por días; el día suma los hidratos de sus
   comidas activas; una línea da hidratos, fibra, grasa y proteína del periodo.
   Un nutriente que alguna comida no declaró no tiene total: nunca se muestra
   una suma parcial como si fuera completa.

## Lo que no cubre

Edición de un registro (se anula y se anota otro), periodo a medida, «Guardar
como favorito», notas libres, hora distinta de «ahora», COB con `carbcurves`,
pronóstico (LF-015), sincronización con Nightscout o Dexcom. Anular una dosis
no anula su comida ni al revés.

## iOS

Regla y registro en módulos comunes sin API de plataforma; el almacén y las
vistas son de plataforma. Paridad de coma flotante en iOS sin comprobar.

## Pruebas

- Motor: `CandidateCobTest` (10 vectores de Legacy, bloqueos, huella).
- Módulo: `MealLogTest`.
- App, JVM: `ActivitySummaryTest` (COB en Inicio, comida de un cálculo,
  comidas en Historial, sumas parciales).
- Dispositivo: `SqliteMealLogDeviceTest`, `ActivityDeviceTest`.

## Reversión

Revertir el commit. `meal-log.db` es un archivo nuevo e independiente: queda
sin lector y puede borrarse; ningún otro almacén cambia de esquema.
