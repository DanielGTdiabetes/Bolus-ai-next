# ADR 0033: techo de IOB y aviso de apilamiento en el cálculo de prueba

- Estado: aceptado para desarrollo y pruebas, según la autorización del
  propietario de 2026-10-12 (AGENTS.md §3). No aprueba las reglas ni uso
  terapéutico
- Fecha: 2026-11-28
- Fase y criterio de aceptación: fase 3 (regla con paridad) y fase 7, en modo
  de prueba; fase 9 (los cálculos con techo pasan a ser comparables)
- Responsables de decisión: Claude para lo técnico; el propietario para la
  aprobación clínica. El propietario pidió seguir con estas reglas el
  2026-11-28
- Evidencia clínica requerida: pendiente. Reglas observadas en Legacy

## Contexto

Eran las dos reglas de `_calculate_core` que el conjunto candidato aún
declaraba como no aplicadas (`max_iob_ceiling`, `stacking_warning`).

Observado en Legacy `bcac891d85e6fb3e84398c118061e6aeae3f73f1`, solo lectura.
`main` estaba ese día en `e48c4ab896751091f323379b17c6211aff793487`;
`bolus_engine.py`, `math_models.py`, `bolus_v2.py` y `bolus_calc_service.py`
son idénticos en los dos SHA, y en `settings.py` los dos campos no cambian.

- `backend/app/models/settings.py::UserSettings`: `max_iob_u`
  (`Optional[float]`, por defecto `None`, «None = no limit») y
  `min_bolus_interval_min` (`int`, por defecto `0`, «0 = no stacking check»).
- `backend/app/services/bolus_engine.py::_calculate_core`, paso 4b, aviso de
  apilamiento: si `min_bolus_interval_min > 0`, `last_bolus_minutes` no es
  `None` y es menor que el intervalo, añade un aviso. **No cambia la dosis.**
  Sin `last_bolus_minutes` no dice nada.
- Paso 4c, techo de IOB: si `max_iob_u` no es `None` y es mayor que 0, calcula
  `iob_u + upfront_net + later_base`. Si supera el techo, lo permitido es
  `max(0, max_iob_u − iob_u)`: si la parte inmediata lo supera, se queda en lo
  permitido y la extendida en 0; si no, la extendida se queda con el resto.
  Va después del IOB y antes de la reducción por ejercicio.
- `backend/app/services/bolus_calc_service.py`: `last_bolus_minutes` es la
  parte entera de los minutos desde la dosis más reciente de los datos de IOB,
  solo si no es negativa.

Dos comportamientos de Legacy que se copian como observados, sin corregir:

- El redondeo va después del techo y puede dejar el total por encima de él
  (vector `ceiling_then_rounding_to_half_units`: techo 4,33 U, total 4,5 U).
- Con el IOB ya en el techo o por encima, el bolo queda en 0 aunque haya
  hidratos.

## Decisión

- `CandidateEngine` (conjunto `legacy-backend-core-candidate-v4`, motor
  `0.7.0-candidate`, códec de petición v5) añade el paso `iob_ceiling` entre el
  IOB y el ejercicio y el aviso de apilamiento. `NOT_APPLIED` deja de
  nombrarlos.
- Paridad exacta en 28 vectores nuevos
  (`scripts/legacy-vectors/capture_iob_ceiling_vectors.py`). Cada vector
  incluye el mismo caso sin techo y si Legacy avisó del techo y del
  apilamiento. El script comprueba además en Legacy que el aviso de
  apilamiento no cambia ninguna dosis.
- **Sin defaults.** Legacy trata un techo ausente como «sin límite» y el
  intervalo ausente como 0. Next no: los dos son campos del perfil (esquema de
  contenido 5) y `0` es una declaración que desactiva la regla, como el factor
  0 del ADR 0029.
  - Techo sin configurar o en una versión de esquema anterior: el paso
    `iob_ceiling` se bloquea con `profile.max_iob.not_configured` o
    `profile.max_iob.not_in_schema`, y con él el total. Nunca significa «sin
    límite».
  - Intervalo sin configurar: el aviso no se puede evaluar y el resultado lo
    dice con `stacking.min_interval_unknown`. No bloquea, porque la regla no
    cambia la dosis.
- **Último bolo explícito** (`LastBolus`). Donde Legacy calla, Next dice que no
  pudo comprobar:
  - `MinutesAgo(n)`: la dosis más reciente conocida. Avisa con
    `stacking.last_bolus_below_min_interval` si `n` es menor que el intervalo.
  - `NoneInLast(n)`: el registro garantiza que no hubo dosis en los últimos `n`
    minutos. Si `n` es menor que el intervalo no demuestra nada y avisa con
    `stacking.last_bolus_unknown`.
  - No disponible: `stacking.last_bolus_unknown`.
- El techo usa el mismo IOB que el paso anterior. Sin IOB conocido el paso
  queda bloqueado por dependencia; no se salta.
- Avisos nuevos, sin valores: `max_iob.limited` y los tres de apilamiento.

## Perfil

Esquema de contenido 5, grupo `STACKING_SAFETY`, en `profile_limits` como los
límites anteriores; sin migración de base.

| Campo | Unidad | Legacy | Regla de representación |
|---|---|---|---|
| `max_iob` | U | `max_iob_u` | decimal |
| `min_bolus_interval` | min | `min_bolus_interval_min` | entero, como el `int` de Legacy |

Sin rangos y sin valores por defecto. Las versiones de esquemas 1 a 4 no los
tienen y los dejan desconocidos para siempre. Ajustes → Cálculo los muestra en
un bloque propio, «Techo de IOB e intervalo entre bolos».

## Bolo

- El desglose añade el paso «C1) Techo de IOB» con el IOB, la proyección, lo
  permitido y lo recortado.
- Los límites mostrados incluyen el techo («0 U (sin límite)») y el intervalo
  («0 min (sin comprobación)»), o «desconocido» con su causa.
- El último bolo sale del registro local de dosis (ADR 0028), sea cual sea la
  elección de IOB: la dosis activa más reciente, en minutos enteros hacia
  abajo. Un registro sin leer, ilegible o sin empezar no dice nada; uno vacío
  solo responde del tiempo desde que se empezó; una dosis anulada no cuenta;
  una dosis con hora futura no es «hace n minutos».
- El registro pasa a ser siempre una dependencia del resultado guardado: una
  dosis nueva lo descarta también con IOB a mano.

## Sombra

El techo que usó Legacy ya se repite en lugar de excluir el cálculo
(`legacy.max_iob_ceiling_applies` desaparece; el resultado anota
`max_iob.ceiling_replayed`). Un rastro sin techo se repite con `0`, que es la
propia regla de Legacy para `None`. El aviso de apilamiento no está en el
rastro y no cambia la dosis: se repite desactivado.

## Consecuencia para un perfil ya guardado

Una versión del perfil guardada antes de esta entrega no declara el techo, así
que el cálculo de prueba queda bloqueado en «C1) Techo de IOB» hasta guardar
una versión nueva que lo declare, aunque sea `0`, y confirmarla. Es deliberado:
es la misma regla de «no inventar» que ya bloquea los límites y las reglas de
fibra y Warsaw.

## Alternativas descartadas

- Tratar el techo ausente como «sin límite», como Legacy: es un default
  clínico.
- Bloquear el cálculo cuando no se conoce el último bolo: Legacy solo avisa y
  la regla no cambia la dosis; bloquear cambiaría el comportamiento observado.
- Corregir que el redondeo pueda superar el techo: sería una regla nueva, no
  observada. Queda anotado para la revisión clínica.

## Pruebas

- Motor: `CandidateIobCeilingTest` (paridad con los 28 vectores, orden del
  paso, `0` declarado frente a ausente, IOB desconocido, los casos del aviso y
  la huella) y los vectores anteriores sin cambios.
- Perfil: `ProfileStackingSafetyTest`.
- App (JVM): techo sin declarar y declarado, textos de los límites, último
  bolo desde el registro (sin empezar, vacío, redondeo hacia abajo, anulada,
  futura) y techo con el IOB calculado.
- Sombra: `ShadowReplayTest` repite el techo, solo y con ejercicio.
- `scripts/legacy-vectors/verify_legacy_vectors.py` reproduce el fichero nuevo
  desde el SHA fijado.

## iOS

Mismo motor y mismo perfil; nada específico de plataforma. Sin verificar
(ADR 0004).
