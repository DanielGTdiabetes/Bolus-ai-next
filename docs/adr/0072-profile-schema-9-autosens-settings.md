# ADR 0072: ajustes de Autosens en el perfil (esquema de contenido 9)

- Estado: **aceptado e implementado el 2026-12-05** (pruebas comunes y JVM; la
  prueba de dispositivo está escrita y **no ejecutada** en el Pixel)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: cobertura de LF-017 (Autosens), ajustes del
  usuario; parte de la misma entrega que el ADR 0071 (reglas de Autosens en el
  motor), el ADR 0073 (sugerencias de ISF) y el ADR 0074 (integración en la app)
- Responsables de decisión: el propietario, los valores de partida del
  formulario (2026-12-05); Claude lo técnico
- Evidencia clínica requerida: ninguna regla nueva aquí. Este ADR solo guarda
  declaraciones del usuario; la regla que las usa es la candidata del ADR 0071,
  con validación pendiente
- Amplía: ADR 0034 (ajustes como formulario), ADR 0038 (interruptor `0/1` como
  declaración) y ADR 0069 (último esquema de contenido, el 8)
- Legacy auditado: `DanielGTdiabetes/bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487`, solo lectura

## Contexto

Autosens de `bolus_ai` ajusta ratio e ISF según la sensibilidad o resistencia
reciente y nunca aplica un factor fuera de un rango configurado. Para portarlo,
Next necesita en Ajustes → Cálculo los datos que el usuario declara en bolus_ai.
El esquema de contenido 8 ya lo usa la espera previa (ADR 0069), así que estos
ajustes son el **esquema 9**.

### Auditoría de Legacy

- `backend/app/models/settings.py`, `AutosensConfig`: `enabled: bool = False`,
  `min_ratio: float = 0.7`, `max_ratio: float = 1.2` (y otros umbrales internos
  de la detección que no son ajustes de la pantalla).
- `backend/app/models/settings.py`, `UserSettings.tdd_u`:
  `Optional[float] = Field(default=None, ge=1.0)`, dosis diaria total típica.
- `backend/app/models/settings.py`, `MealDuration.lunch: int = 180`; lo lee
  `backend/app/services/autosens_service.py` como `settings.absorption.lunch`
  para modelar la absorción de las comidas.
- `backend/app/services/autosens_hybrid.py`: `min_ratio <= 0 or max_ratio <= 0
  or min_ratio > max_ratio` es una configuración inválida; el factor se acota con
  `max(min_ratio, min(max_ratio, raw_ratio))`.
- `backend/app/services/dynamic_isf_service.py`: sin `tdd_u` (o con `<= 0`) la
  referencia es la media de la semana (`baseline_tdd = week_tdd_avg`). Es una
  regla del motor (ADR 0071), no de este ADR.
- `frontend/src/pages/SettingsPage.jsx` (líneas ~680–735 y ~1125–1185): casilla
  «Autosens», «Ratio Mínimo (Sensibilidad)», «Ratio Máximo (Resistencia)» y el
  texto de límites: si detecta una desviación, nunca aplica un factor fuera del
  rango. Sus `defaults` locales llevan `autosens.enabled: true`, 0,7 y 1,2.

## Decisión

1. **Esquema de contenido 9.** Grupo `ProfileFieldGroup.AUTOSENS` con cinco
   campos de `ProfileLimit`, por perfil y sin tramos horarios:
   `autosens_enabled` (`0/1`, entero; `0` es desactivado, una declaración como
   `dual_default`), `autosens_min_ratio` y `autosens_max_ratio` (`×`, decimal),
   `tdd_typical` (`U`, decimal) y `carb_absorption` (`min`, entero, como el
   `int` de Legacy). Son filas de `profile_limits`, así que
   `clinical-profile.db` sigue en **v6** sin migración.
2. **Sin valores por defecto guardados.** Ni el almacenamiento, ni el códec, ni
   la huella, ni los lectores rellenan nada. Las versiones de esquemas 1 a 8 los
   conservan desconocidos para siempre (`profile.<código>.not_in_schema`); una
   fila de estas en una versión anterior al esquema 9 es corrupción y la lectura
   falla cerrada. Los textos canónicos y las huellas de los esquemas 1 a 8 no
   cambian.
3. **Coherencia, no rangos.** Con `autosens_enabled = 1` son obligatorios ambos
   ratios y la absorción; todo valor introducido del grupo debe ser mayor que 0
   (también la dosis diaria si se escribe: Legacy trata `<= 0` como ausente) y el
   mínimo no puede superar al máximo (la condición de validez de Legacy). El
   interruptor solo admite `0` o `1`. Con `0` o sin elegir no se comprueba nada
   más. No se añade ningún rango clínico (tampoco el `ge=1.0` de `tdd_u`).
   `AutosensSettings.problems` da la causa por campo; `ClinicalProfiles.save`
   rechaza el guardado con ella y el formulario la muestra en cada campo.
4. **Dosis diaria vacía.** Es el único campo que puede quedar vacío con Autosens
   activado: entonces se usa la media de los últimos 7 días (regla de Legacy
   portada en el motor, ADR 0071). El formulario lo dice.
5. **Completitud.** Estos campos no entran en `ProfileCompleteness`: un perfil
   completo de esquema 8 sigue completo y calculando tras actualizar la app sin
   tocar nada. Al guardar, el editor sigue el patrón de siempre: pasa al
   esquema 9 solo si queda algún valor del grupo; si todo queda vacío conserva el
   esquema de partida.
6. **Lectores para consumidores** (módulo `shared/clinical-profile`,
   `AutosensSettings.kt`): `enabled`, `minRatio`, `maxRatio`,
   `typicalDailyDose`, `carbAbsorptionMinutes` devuelven
   `SettingRead.Provided(valor)` o `SettingRead.Unavailable(causa)` con causas
   `profile.<código>.not_in_schema | .not_configured | .invalid`, como el `Input`
   del motor. `AutosensSettings.read(content)` da `Off`, `On(minRatio, maxRatio,
   typicalDailyDose, carbAbsorptionMinutes)` o `Unavailable(causa)`.
7. **Ajustes → Cálculo**: tarjeta «Autosens» en el formulario simple (ADR 0034):
   una casilla «Autosens activado», «Ratio mínimo (sensibilidad)», «Ratio máximo
   (resistencia)», «Dosis diaria total habitual» y «Absorción de hidratos». La
   ayuda explica los límites como Legacy: nunca se aplica un factor fuera del
   rango entre mínimo y máximo.

## Decisión del propietario — 2026-12-05: valores de partida del formulario

El propietario cambió la regla «sin valores por defecto» para estos campos del
formulario: «utiliza como punto de partida los que ya tiene bolus_ai que son los
ya probados». Después confirmó desde el móvil que 0,7 y 1,2 son los límites de
Autosens que **usa en bolus_ai** y que 180 min es la absorción que **usa** en
bolus_ai: los tres son valores en uso, confirmados por él el 2026-12-05.

Es una **excepción explícita a AGENTS.md §3, limitada a tres valores de partida
del formulario**:

| Campo | Valor | Origen en Legacy (`e48c4ab`) |
|---|---|---|
| `autosens_min_ratio` | 0,7 | `models/settings.py` `AutosensConfig.min_ratio`; `SettingsPage.jsx` `defaults.autosens` |
| `autosens_max_ratio` | 1,2 | `models/settings.py` `AutosensConfig.max_ratio`; `SettingsPage.jsx` `defaults.autosens` |
| `carb_absorption` | 180 min | `models/settings.py` `MealDuration.lunch` (`autosens_service.py`, `absorption.lunch`) |

- Las constantes viven en un único sitio: `AutosensFormStart`
  (`shared/clinical-profile/.../AutosensSettings.kt`), con archivo, símbolo y SHA.
- Al activar la casilla, el formulario escribe esos valores en los campos que
  están vacíos (`ProfileEditor.withAutosensStartingValues`,
  `AutosensForm.startingTexts`). Un valor guardado o escrito siempre gana. El
  usuario puede cambiarlos y solo pasan a ser datos del perfil al pulsar
  «Guardar». Se proponen al activar, no al abrir Ajustes, para que unos ajustes
  guardados sin Autosens no aparezcan como «cambios sin guardar» cada vez que se
  abren y no cambie el estado de las pantallas existentes.
- **Sigue sin valor por defecto**: el interruptor (se muestra desactivado y es
  desconocido hasta que el usuario lo activa o lo desactiva; Legacy usa `False`
  en el modelo y `true` en la web) y la dosis diaria total habitual (`tdd_u` no
  tiene valor en bolus_ai; vacía significa la media de 7 días). Tampoco hay
  valores por defecto en almacenamiento, códec, huella, lectores ni motor: unos
  ajustes que nunca guardaron la sección se leen «sin configurar».
- No concede autoridad de tratamiento ni aprueba la regla de Autosens.

## Estrategia iOS

Todo lo que no es pantalla está en `shared/clinical-profile` (Kotlin
Multiplatform, ya compilado para iOS): catálogo, códec, huella, coherencia,
lectores y valores de partida. Un cliente iOS solo dibuja la tarjeta y llama a
`withAutosensStartingValues` y `ClinicalProfiles.save`.

## Pruebas

- `ProfileAutosensTest` (común, 11): campos y unidades, esquema 9 y ausencia en
  1–8, perfil de esquema 8 completo e intacto, paso al esquema 9 y vuelta al
  limpiar, lectores y causas, dosis diaria vacía con Autosens activado,
  obligatorios / mayor que 0 / mínimo ≤ máximo, sin comprobaciones con Autosens
  desactivado, rechazo en `ClinicalProfiles.save`, valores de partida solo donde
  no hay nada y nunca en los lectores, texto canónico y huella; el texto de
  esquema 8 no cambia.
- `ProfileDualDeliveryTest`, `ProfileWarsawStrategyTest`,
  `ProfilePreBolusWaitTest`: pasan a esperar el esquema actual 9.
- `AutosensFormTest` (JVM de la app, 6): casilla desactivada y perfil sin cambios
  al abrir, propuesta solo en campos vacíos (lo escrito gana), guardar persiste
  exactamente lo mostrado, vacío/no válido/entero como el resto de campos,
  rechazo con la causa en cada campo y texto de cada causa.
- `ClinicalProfileAutosensDeviceTest` (dispositivo, escrita, **no ejecutada**):
  esquema 8 sin filas y leído «no en el esquema», esquema 9 guardado y leído
  exactamente, SQLite v6 sin cambios, fila falsa en esquema 8 = corrupción.
  Añadida a la lista de clases de `scripts/verify.ps1 -DeviceTests`.
- Ejecutado: `:shared:clinical-profile:androidJvmTest` (165, 0 fallos),
  `androidJvmTest` de todos los módulos compartidos y `:tools:shadow-replay:test`
  (correctos), `:android:app:testDebugUnitTest` (429, 0 fallos),
  `:android:app:lintDebug` (0 errores, 0 avisos) y
  `:android:app:assembleDebugAndroidTest` (compila).

## Riesgos y pendientes

- La regla de Autosens y su uso de estos ajustes son del ADR 0071; mientras el
  motor no la integre (ADR 0074), estos ajustes no cambian ningún cálculo.
- Un interruptor «sin elegir» se ve desactivado: para declararlo desactivado hay
  que activarlo y desactivarlo. La línea «Sin elegir todavía» lo indica.
- La prueba de dispositivo queda por ejecutar en el Pixel.
