# ADR 0059: «Comprobar ISF» con los registros del teléfono

- Estado: **aceptado e implementado el 2026-12-05** (pruebas del motor, JVM y
  de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: la parte «Comprobar ISF» de LF-017, que el
  ADR 0058 dejó fuera de «Más» a la espera de esta decisión
- Responsables de decisión: el propietario, que el 2026-12-05 pidió revisar
  «Comprobar ISF» en `bolus_ai` y pasarlo a Next como siguiente capacidad.
  Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. La regla es la candidata
  observada en Legacy, con sus literales tal como están allí; validación
  pendiente y sin autoridad de tratamiento. El resultado es una comprobación
  que se lee: no cambia el perfil, ninguna dosis ni ningún otro cálculo
- Amplía: ADR 0058 (punto 2). Usa el registro de dosis (ADR 0028), el de
  comidas (ADR 0037), las lecturas de Dexcom (ADR 0023) y la acción de la
  insulina del perfil (ADR 0027)
- Numeración: el 0057 es de la banda del pronóstico, fusionada el mismo día

## Contexto

En `bolus_ai`, «Comprobar ISF» está en el menú y abre Ajustes → Análisis.
Busca las correcciones «limpias» de los últimos días, mide cuánto bajó la
glucosa por unidad en cada una y lo compara con el ISF configurado en cada
franja del día. Next ya tiene en el teléfono todo lo que la regla lee, así que
se puede portar sin servidor.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-05). Copia temporal con el push deshabilitado.

1. **Entrada.** `frontend/src/pages/MenuPage.jsx` → `#/settings`, pestaña
   Análisis → `components/settings/IsfAnalyzer.jsx` →
   `GET /api/isf/analysis?days=` (`backend/app/api/isf.py`: de 7 a 90, 14 por
   defecto; la pantalla ofrece 7, 14 y 30) →
   `services/isf_analysis_service.py::IsfAnalysisService.run_analysis`.
2. **Datos.** Tratamientos de Nightscout de los últimos `días × 24` horas y
   lecturas desde 4 horas antes. Perfil del usuario con valores de relleno:
   DIA 4 h, curva Walsh, pico 75 min, ISF 30 y zona `Europe/Madrid`.
3. **Descartes previos.** Tratamiento más reciente que hace 4 horas
   (`insulin_still_active`); sin insulina o con menos de 0,5 U
   (`dose_too_small`); con hidratos (`meal_bolus`); con una nota que contenga
   alcohol, sick, enfermedad, ejercicio, exercise, deporte, gimnasio, stress,
   estrés, hipo o rescate (`context_interference`).
4. **Por cada candidata.**
   - solape: otro tratamiento con hidratos o con más de 0,1 U dentro de la
     ventana de acción, o hidratos en las 3 horas anteriores
     (`overlap_meal_or_bolus`);
   - IOB al inicio por encima de 0,5 U con `compute_iob`
     (`high_iob_at_start`);
   - glucosa al inicio y al final de la ventana: la lectura más cercana a
     menos de 10 minutos; sin alguna, `missing_cgm_endpoints`;
   - inicio por debajo de 120 mg/dL: `start_bg_not_correction_range`;
   - calidad del sensor: hueco de más de 25 minutos, dos pasos seguidos de
     más de 5 mg/dL por minuto, alguna lectura por debajo de 70 y, si se
     activa, compresión. Con una marca, el evento se lista pero no cuenta;
   - ISF observado = bajada ÷ unidades; no positivo o por encima de 200,
     `implausible_response`.
5. **Franjas.** Por hora local: 00–06 madrugada (ISF de la cena), 06–12
   mañana (desayuno), 12–18 tarde (comida) y 18–24 noche (cena).
6. **Resultado por franja.** Con menos de 5 eventos limpios, «Faltan datos».
   Con 5 o más: mediana y cuartiles; si la mediana supera al ISF configurado
   en más de un 15 %, `strong_drop` y sugerencia ×1,05 (×1,10 por encima del
   30 %); si queda por debajo en más de un 15 %, `weak_drop` y ×0,95 (×0,90),
   salvo que haya una lectura por debajo de 70 en las últimas 12 horas, que
   lo deja en `blocked_recent_hypo`. Confianza alta desde 10 eventos.
7. **Historial.** Cada ejecución se guarda en `isf_runs` y la pantalla lista
   las 5 últimas («Últimos análisis»).
8. **Fuera de esta pantalla.** El bot ejecuta un `isf_check` diario y
   `suggestion_engine.generate_isf_suggestions` ofrece botones para aceptar un
   cambio: es la fila «Sugerencias de ISF (Autosens)» del inventario, otra
   capacidad.

## Decisión

### 1. La regla, en el motor único

`shared/bolus-engine`, paquete `org.bolusai.engine.isfcheck`: `IsfCheck.run`
con la regla `legacy-isf-check-candidate-v1`, sus literales en
`IsfCheckRules` con el SHA fijado y `VALIDATION = "pending"`. Es pura y
determinista: recibe el instante, los días, la acción de la insulina, los
tratamientos, las lecturas y las franjas. El IOB al inicio usa las curvas del
motor (`InsulinCurves`), las mismas del IOB de Bolo. El resultado lleva
`usableForTreatment = false`, la versión del motor, la regla y el SHA.

### 2. Sin valores de relleno

Legacy rellena lo que falta; Next no (AGENTS.md §3). Cada entrada es un
`Input`: con una ausente no hay resultado y se muestra su causa.

| Falta | Legacy | Next |
| --- | --- | --- |
| Duración, curva o pico de la insulina | 4 h, Walsh, 75 min | no se comprueba; causa `iob.action.*` |
| ISF de una franja | 30 | la franja queda en «ISF sin configurar», sin comparación |
| Zona horaria | `Europe/Madrid` | no se comprueba; causa `profile.time_zone.*` |
| Registro de dosis o de comidas sin leer, ilegible o sin empezar | — | no se comprueba; causa `isf_check.doses.*` o `isf_check.meals.*` |
| Registro de Dexcom cerrado o ilegible | lista vacía | no se comprueba; causa `glucose.*` |
| Perfil en mmol/L | — | no se comprueba (`isf_check.glucose_unit.not_mg_dl`): las lecturas están en mg/dL y la comprobación no convierte unidades |

Un registro que lleva abierto menos días que los analizados se comprueba con
lo que tiene, como en el ADR 0055.

### 3. De dónde salen los datos

Todo del teléfono (`IsfCheckInputs`):

- **Tratamientos.** Las dosis del registro de dosis; cada una lleva los
  hidratos de las comidas anotadas con ella (el «bolo de comida» de
  `bolus_ai`). Una comida anotada sola, o movida a otra hora que su dosis, es
  una anotación de hidratos propia. Lo anulado o sustituido no se lee. La
  basal vive en otro registro y no entra.
- **Lecturas.** Las que muestra la gráfica del registro de Dexcom, en los
  días analizados y 4 horas más.
- **Franjas.** Las cuatro de Legacy con el ISF que el perfil aplica en cada
  una. Next no tiene franjas de comida: donde el perfil cambia de ISF dentro
  de una franja, la franja se corta ahí para que cada trozo se compare con un
  solo valor; dos tramos vecinos con el mismo valor quedan juntos.
- **Zona.** La del perfil, en la que están escritos sus horarios.

### 4. Diferencias con Legacy

1. Sin valores de relleno (punto 2).
2. Franjas cortadas por los tramos del perfil (punto 3).
3. Legacy solo lee los tratamientos de los días analizados, así que no ve la
   comida ni la insulina justo anteriores a la primera corrección. Next sí
   las cuenta para el solape y el IOB al inicio; candidatas solo son las
   correcciones de los días analizados.
4. El filtro de compresión de Legacy es opcional y está apagado por defecto.
   Next no tiene detector de compresión: esa marca nunca aparece.
5. Las ejecuciones se guardan en preferencias privadas de la app (`isf-check`),
   las 5 últimas, con fecha, días, eventos limpios, recomendación y
   diferencia. No son historial clínico: cada resultado se vuelve a calcular
   de los registros.

### 5. Pantalla

Ajustes → Análisis: «Comprobar ISF», días (7, 14 o 30; 14 al abrir) y
«Ejecutar análisis». Nada se calcula hasta pulsarlo. El resultado muestra el
aviso de hipo reciente si lo hay, cuántas correcciones se han usado y
descartado, una tarjeta por franja (estado, eventos, ISF configurado y
observado, rango central, confianza y, si hay cambio, el valor orientativo con
«Solo cambia si lo escribes en Ajustes → Cálculo»), la lista plegada de
correcciones y los motivos de descarte, y «Últimos análisis».

No hay botón para aplicar un valor: la pantalla no escribe en el perfil. Sigue
fuera de «Más», como decidió el ADR 0058; se entra por Ajustes.

## Fuera de alcance

- El `isf_check` diario del bot y las sugerencias de ISF con botones de
  aceptar (Autosens), el ISF dinámico y `autosens_*`: LF-017 sigue parcial.
  *Actualización 2026-12-05:* el ISF dinámico, Autosens y las sugerencias con
  «Aceptar» los cubren los ADR 0071 a 0074; LF-017 queda cubierta. Esta
  comprobación sigue sin entrar en ningún cálculo.
- El filtro de compresión.
- Cualquier uso del ISF observado en el cálculo de Bolo, el IOB o el
  pronóstico.

## Estrategia iOS

La regla está en el módulo multiplataforma y no usa calendario ni reloj: el
llamador pasa el minuto local de cada tratamiento. iOS reutilizará
`IsfCheck`, los vectores y la lógica de `IsfCheckInputs` con sus propios
registros; la pantalla y el guardado de las últimas ejecuciones son de
plataforma.

## Pruebas

- **Vectores de Legacy.**
  `scripts/legacy-vectors/capture_isf_check_vectors.py` ejecuta el
  `run_analysis` real de Legacy en el SHA fijado, con el reloj fijo, zona UTC
  y dobles en memoria para Nightscout, ajustes y base de datos. Genera
  `IsfCheckLegacyVectors.kt` con 63 casos sintéticos (descartes, solapes,
  IOB al inicio, extremos sin lectura, marcas del sensor, franjas, umbrales
  del 15 % y del 30 %, hipo reciente, redondeos y 7, 14 y 30 días).
  `verify_legacy_vectors.py` lo reproduce en `verify.ps1`.
- **Motor** (`IsfCheckTest`, 7 pruebas): los 63 vectores iguales a Legacy; el
  redondeo de Python; entradas ausentes que bloquean; franja sin ISF;
  anotaciones anteriores a los días analizados como contexto; franjas
  cortadas por el perfil; identidad del resultado.
- **JVM** (`IsfCheckScreenTest`, 10 pruebas): lectura de dosis y comidas como
  tratamientos, comidas enlazadas y movidas, franjas con el ISF del perfil,
  causas de perfil, registros y Dexcom, textos del resultado y de cada evento,
  guardado de las 5 últimas ejecuciones.
- **Dispositivo** (`IsfCheckDeviceTest`, añadida a `-e class` de
  `scripts/verify.ps1`; ejecutada una vez en el Pixel el 2026-12-05 junto con
  `NavigationDeviceTest`): cinco correcciones limpias muestran la franja, el
  resumen y la ejecución guardada; otra ventana relee con su propio intervalo;
  un registro sin empezar es una causa y no guarda ejecución. Perfil,
  registros y lecturas sintéticos; no se abren los archivos de la app.

## Riesgos

- El resultado puede leerse como una orden de cambiar el ISF. Mitigación: no
  hay botón de aplicar, el texto dice que es orientativo y el dato va marcado
  `usableForTreatment = false`.
- Con pocas correcciones «limpias» casi todas las franjas quedan en «Faltan
  datos»: es el comportamiento de Legacy (mínimo de 5 por franja).
- La regla y sus literales (120, 70, 15 %, 30 %, pasos del 5 % y 10 %) son de
  Legacy sin procedencia clínica documentada: candidatas, validación
  pendiente.
