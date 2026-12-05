# ADR 0073: «Sugerencias de ISF» con «Aceptar» y «Descartar» en el teléfono

- Estado: **aceptado e implementado el 2026-12-05** (pruebas del motor y JVM;
  las de dispositivo compiladas y sin ejecutar todavía; véase «Pruebas»)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: la parte «Sugerencias de ISF» de LF-017, que
  el ADR 0059 dejó fuera de alcance
- Responsables de decisión: el propietario, que pidió conservar todas las
  capacidades de `bolus_ai` (AGENTS.md §1, cobertura de la sustitución).
  Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. La selección es la candidata
  observada en Legacy, con sus literales tal como están allí; validación
  pendiente y sin autoridad de tratamiento. Nada se aplica solo: el ISF cambia
  únicamente cuando el usuario pulsa «Aceptar», y solo en los ajustes locales
- Amplía: ADR 0059 («Comprobar ISF»). Escribe los ajustes por el guardado y la
  puesta en uso de Ajustes → Cálculo (ADR 0034). Misma entrega: las reglas de
  Autosens del motor (ADR 0071), los ajustes del perfil del esquema 8
  (ADR 0072) y la integración en la app, con el disparo del asesor de
  Autosens (ADR 0074)

## Contexto

En `bolus_ai`, un análisis de ISF con un cambio claro deja una sugerencia
pendiente que el usuario acepta o descarta; aceptarla escribe el ISF de esa
franja en el perfil. El ADR 0059 trajo la comprobación a Next sin botón de
aplicar. Esta decisión añade las sugerencias, su almacén y sus dos botones, en
el teléfono y sin servidor, y deja preparada la entrada que usará el asesor de
Autosens.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`. Copia
temporal con el push deshabilitado.

1. **Generación.** `backend/app/services/suggestion_engine.py::generate_isf_suggestions`,
   llamado por `generate_suggestions_service` (`api/suggestions.py`,
   `POST /suggestions/generate`; la misma API resuelve con `/{id}/accept` y
   `/{id}/reject`),
   herramienta del bot y `bot/proactive.py::check_isf_suggestions`). Ejecuta
   `IsfAnalysisService.run_analysis` y, por cada franja con estado
   `strong_drop` o `weak_drop`, confianza `high` y valor sugerido:
   - descarta el cambio trivial `abs(actual - sugerido) < 1.0` antes de mirar
     las pendientes;
   - descarta la franja con una sugerencia `isf` pendiente;
   - si no, crea `ParameterSuggestion(parameter="isf", direction,
     reason, evidence)` con dirección `decrease` si la sugerencia es
     `decrease` y si no `increase`; texto «Análisis ISF ({franja}): Detectado
     cambio significativo. » más «La insulina está cayendo MÁS de lo esperado
     (Sensible). Se sugiere subir factor.» o «…MENOS… (Resistente). Se sugiere
     bajar factor.»; evidencia `source: isf_analysis_service`, `change_ratio`,
     `confidence`, `old_isf`, `new_isf`, `median_observed`, `days_analyzed`.
2. **Fallo en este SHA.** El código lee `item.bucket_name`, pero
   `IsfBucketStat` (pydantic) tiene `bucket`, no `bucket_name`. La primera
   franja accionable lanza `AttributeError`, que la propia función captura y
   devuelve `{"error": …}`: **en este SHA no se guarda ninguna sugerencia de
   ISF desde el análisis.** Los vectores registran las dos ejecuciones: la
   real («tal cual», sin nada creado) y la prevista (con `bucket_name` como
   alias de `bucket`). Next implementa la prevista; la discrepancia queda
   registrada aquí y en los vectores, no se elige en silencio.
3. **Sin llamador.** `bot/proactive.py::check_isf_suggestions` (genera y
   envía las pendientes por Telegram con «Actual: X -> Sugerido: Y»,
   «Confianza» y un aviso) no lo llama ningún planificador ni otro módulo en
   este SHA: el envío proactivo no está en uso.
4. **Asesor de Autosens.** `api/bolus.py::check_autosens_advisor`, tarea en
   segundo plano tras un cálculo: si la diferencia es de 0,5 o más crea una
   sugerencia con evidencia `ratio`, `source: autosens_advisor`, `old_isf` y
   `new_isf`, sin mirar pendientes (lo impide el índice único parcial
   `uq_pending_suggestion` de `models/suggestion.py`: una pendiente por
   usuario, franja y parámetro), y la envía con
   `bot/service.py::send_autosens_alert`: «Autosens Detectado», «He detectado
   un cambio de Sensibilidad|Resistencia ({pct}%)», franja, ISF actual,
   sugerido y «¿Quieres actualizar tu perfil?», con «✅ Aceptar (valor)» y
   «❌ Descartar».
5. **Botones.** `bot/service.py`, `autosens_confirm|id|valor|franja`: escribe
   `cf[franja]` del perfil y responde «Perfil Actualizado…»;
   `autosens_cancel|id`: marca `rejected` **sin `resolved_at`** y responde
   «Sugerencia descartada».

## Decisión

### 1. La selección, en el motor único

`shared/bolus-engine`, `org.bolusai.engine.isfcheck.IsfSuggestions.propose`
con la regla `legacy-isf-suggestions-candidate-v1` (`IsfSuggestionRules`: SHA
fijado, `VALIDATION = "pending"`, estados accionables, confianza `high`,
cambio mínimo 1,0, etiquetas y textos de Legacy). Recibe el resultado de
`IsfCheck` (ADR 0059) y los tramos pendientes; devuelve las propuestas y
cuántas descarta. Pura y determinista.

### 2. Almacén propio

`isf-suggestions.db` v1 (`SqliteIsfSuggestionStore`), archivo propio,
`synchronous=FULL`, cada decisión en una transacción. Identificador estable;
como mucho una pendiente por tramo y parámetro (índice único parcial y regla
de solape); una fila pasa una sola vez de pendiente a aceptada o descartada
(trigger) y no se borra. Un esquema ajeno o posterior, o una fila que no se
decodifica, es una causa explícita (`isf_suggestions.*`), nunca una lista
vacía. Interfaz `IsfSuggestionStore` con un doble en memoria y la guarda de
instrumentación de los demás almacenes.

### 3. Generación

«Ejecutar análisis» guarda las sugerencias nuevas de su resultado y las
muestra en la misma pantalla, sin aviso. La entrada `IsfSuggestionActions.add`
(origen, minutos del tramo, ISF actual y nuevo, motivo, regla y ratio) la
usará el asesor de Autosens (ADR 0074); a una sugerencia creada fuera de la
pantalla le corresponde el aviso local `IsfSuggestionNotices.notifySuggestion`.

### 4. Aceptar y descartar

«Aceptar» vuelve a leer los ajustes. Solo si están en mg/dL y el ISF de todo
el tramo sigue siendo el «actual» de la sugerencia, guarda una versión nueva
por `ClinicalProfiles.save` y la deja en uso como «Guardar» (ADR 0034): corta
los tramos en los bordes, pone el valor y une los vecinos que quedan iguales
alrededor del tramo. Marca la sugerencia aceptada con la fecha, el valor y la
versión. Si no, no escribe nada, la deja pendiente y muestra la causa real
(otro valor, otra unidad, ajustes ilegibles o ausentes). «Descartar» la marca
descartada con su fecha. Los botones del aviso usan los mismos casos de uso
(`IsfSuggestionReceiver`, no exportado, sin filtro ni permiso). Nada se aplica
solo ni sale del teléfono.

### 5. Diferencias con Legacy

| Punto | Legacy | Next |
| --- | --- | --- |
| Generación desde el análisis | falla en `item.bucket_name`: no crea nada | la regla prevista, con los vectores de ambas ejecuciones |
| Unidad de la pendiente | franja de comida (`meal_slot`) | tramo de minutos; una pendiente bloquea cualquier tramo que se solape, de cualquier origen; uno que solo toca no |
| Franjas | cuatro fijas | las del ADR 0059, cortadas por los tramos del perfil |
| Aceptar | escribe `cf[franja]` sin comprobar el valor actual | solo si el valor y la unidad siguen iguales; versión nueva en uso |
| Descartar | `rejected` sin `resolved_at` | `rejected` con su fecha |
| Aviso | Telegram, con un aviso de validación | aviso local sin ese texto (AGENTS.md §3, «Avisos de política») |
| Envío proactivo | `check_isf_suggestions` sin llamador | solo las sugerencias creadas fuera de la pantalla |

### 6. Pantalla

Ajustes → Análisis, debajo de «Comprobar ISF»: «Sugerencias de ISF», una
tarjeta por pendiente (franja, motivo, «Actual: X → Sugerido: Y», evidencia,
fecha) con «Aceptar (valor)» y «Descartar», y las resueltas plegadas. Una
franja de «Comprobar ISF» con pendiente dice «Valor sugerido: X. Puedes
aceptarlo en «Sugerencias de ISF».»; las demás conservan «Solo cambia si lo
escribes en Ajustes → Cálculo».

## Fuera de alcance

- Las sugerencias por patrones de comidas (ICR y otras de
  `generate_suggestions_service`): LF-018.
- Las reglas de Autosens y su disparo: ADR 0071 y ADR 0074. Aquí solo la
  entrada y el aviso que usarán.
- Ajustes en mmol/L: la sugerencia está en mg/dL y no se convierte.

## Estrategia iOS

La selección está en el módulo multiplataforma, con sus vectores. El almacén,
el aviso y la pantalla son de plataforma; iOS reutilizará la interfaz, la
política de inserción y resolución y la edición de tramos con su propio
almacén y sus avisos locales.

## Pruebas

- **Vectores de Legacy.**
  `scripts/legacy-vectors/capture_isf_suggestion_vectors.py` ejecuta el
  `generate_isf_suggestions` real en el SHA fijado con dobles en memoria, dos
  veces por caso (tal cual y con el alias). Genera
  `IsfSuggestionLegacyVectors.kt` con 21 casos sintéticos.
  `verify_legacy_vectors.py` lo reproduce en `verify.ps1`.
- **Motor** (`IsfSuggestionsTest`, 3 pruebas): los 21 vectores; un análisis
  bloqueado no propone nada; etiquetas y solape de un tramo cortado.
- **JVM** (`org.bolusai.next.suggestions.IsfSuggestionsTest`, 12 pruebas):
  almacén (identificador, solape, decisión única, causa ilegible), generación
  y textos, entrada del asesor y su aviso, aceptar un tramo entero, cortar y
  unir, valor cambiado, mmol/L, ajustes ilegibles o ausentes, descartar,
  botones del aviso, edición de tramos. `IsfCheckScreenTest` sigue en verde.
- **Dispositivo**, compiladas y sin ejecutar:
  `SqliteIsfSuggestionStoreDeviceTest` (5 pruebas, añadida a `-e class` de
  `scripts/verify.ps1`): esquema, reapertura, restricciones y triggers,
  archivo ajeno, posterior o fila indecodificable, guarda de instrumentación.
  `IsfCheckDeviceTest` (2 pruebas nuevas): diez correcciones crean la
  tarjeta, aceptar escribe los ajustes y descartar no.

## Riesgos

- Aceptar cambia el ISF de los ajustes en uso. Mitigación: solo con el botón,
  solo si el valor sigue siendo el que la sugerencia vio, versión nueva y
  marca con la versión aplicada.
- Si el almacén falla después de guardar los ajustes, la sugerencia queda
  pendiente con los ajustes ya cambiados (`SavedButNotMarked`, con su causa);
  un nuevo «Aceptar» se rechaza porque el valor ya no es el actual, y se puede
  descartar.
- La regla prevista de Legacy no se ejecuta en producción por el fallo de
  `bucket_name`; en el uso en paralelo Next mostrará sugerencias que
  `bolus_ai` no crea. Es una discrepancia conocida, no una paridad.
- Los literales (confianza alta desde 10 eventos, cambio mínimo 1,0) son de
  Legacy sin procedencia clínica documentada: candidatos, validación
  pendiente.
