# ADR 0038: bolo dual y plan de la segunda dosis

- Estado: **aceptado e implementado el 2026-12-03** (pruebas JVM y de
  dispositivo; véase «Pruebas»)
- Fecha: 2026-12-03
- Fase y criterio de aceptación: fases 3 y 7; cobertura de LF-006 («entrega
  dual»), LF-002 (ajustes de bolo dual) y de los casos de uso del bot sobre la
  segunda dosis (LF-026, parcial)
- Responsables de decisión: el propietario decidió el 2026-12-03 las cuatro
  cuestiones de «Decisiones del propietario»; Claude lo técnico
- Evidencia clínica requerida: reglas observadas en Legacy, candidatas, con
  validación pendiente. El reparto nunca cambia el total calculado
- Amplía: ADR 0024, 0028, 0029, 0033 y 0036
- Modificado por: [ADR 0091](0091-second-dose-reminder-and-notice-buttons.md)
  (2026-12-06): se quita «Recalcular en Bolo» (puntos 6 y «Diferencias») y el
  aviso se comprueba también con cada lectura y al abrir Next, una vez por plan
  (punto 7)

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`
(LEGACY_SOURCE_MAP §13). `bolus_engine.py` y `bolus_split.py` son idénticos en
`bcac891`, el SHA del conjunto candidato.

- **Motor** (`_calculate_core`): devuelve `upfront_u`, `later_u` y
  `duration_min`. La parte de Warsaw con factor dual se mantiene aparte hasta el
  final; con `dual_bolus_enabled` queda como `later_u` a 240 min y sin él se
  suma a la inmediata. El total no cambia. La extensión por fibra (120 min) no
  ocurre nunca: `is_high_fiber` es siempre falso. Al recortar por bolo máximo,
  si la parte inmediata es menor que el exceso, la pone a cero y resta todo el
  exceso a la extendida: las partes suman menos que el total. Next ya no lo
  copia (ADR 0082, decisión del propietario del 2026-12-06): quita de la
  extendida solo lo que la inmediata no cubre, y las partes suman el total.
- **Web** (`lib/api.ts`, `useBolusCalculator.js`): con el interruptor «bolo
  dual», hidratos y total mayores que cero, no usa el reparto del motor sino
  `POST /plan` (`create_plan`, modo `dual`): `ahora = redondeo(total × %/100)`,
  `después = redondeo(max(0, total − ahora))`, cada uno al paso. Sin hidratos
  conserva el reparto del motor.
- **Ajustes** (`DualBolusConfig`): activado por defecto (no), % ahora (70,
  10–90), duración (120) y recordatorio (120). Los valores de respaldo no
  coinciden entre superficies (150, 120, 60) ni sus límites.
- **Plan**: la web guarda un único plan en el navegador (caduca a las 6 h) y
  otro en el servidor; registra como tratamiento solo la dosis inmediata
  (`duration = 0`), de modo que la parte pendiente no cuenta en el IOB hasta
  que se registra la segunda dosis. Inicio muestra la cuenta atrás, permite
  poner la segunda dosis, cancelar y «recalcular» (un cálculo nuevo con
  hidratos adicionales, separado de lo planificado).
- **Bot**: a la hora prevista envía «Es hora de la segunda dosis» con botones
  para ponerla o cancelar. Poner o cancelar en la web no toca el plan del
  servidor, así que el bot puede avisar de un plan ya resuelto.
- La web enciende sola el interruptor con grasa ≥ 15 g o proteína ≥ 20 g.

## Decisiones del propietario (2026-12-03)

| Cuestión | Decisión |
|---|---|
| Reparto | por porcentaje del total, como la web |
| Tiempos | uno solo: «minutos hasta la segunda dosis» mueve la cuenta atrás y el aviso |
| Caducidad del plan | 6 horas, como la web |
| Auto-activación | sí: grasa ≥ 15 g o proteína ≥ 20 g |

## Decisión

1. **Motor.** `CandidateEngine` devuelve `delivery` (ahora, después, minutos)
   tras todas las reglas y límites, como Legacy, incluida la suma menor que el
   total tras el bolo máximo, copiada tal cual y cubierta por un vector. La
   preferencia `dualDelivery` entra en la huella y nunca cambia el total ni
   ningún paso. Motor `0.8.0-candidate`, conjunto v5, códec v6; 16 vectores
   (`capture_dual_delivery_vectors.py`, `bcac891`).
2. **Reparto por porcentaje.** `DualSplit` reproduce `create_plan` bit a bit en
   14 vectores (`capture_dual_plan_vectors.py`, `e48c4ab`). Bloquea, sin
   sustituir valores, con porcentaje fuera de 10–90, minutos fuera de 15–360
   (los límites con los que Legacy rechaza el plan), total no positivo o paso
   no positivo.
3. **Ajustes.** Esquema de contenido 6 del perfil, grupo «Bolo dual»:
   activado por defecto (`0`/`1`), porcentaje ahora y minutos hasta la segunda
   dosis; enteros, sin valores por defecto. Unos ajustes guardados antes no los
   tienen: el cálculo sigue funcionando y solo el bolo dual queda no disponible
   hasta declararlos.
4. **Bolo.** Elección «Todo ahora» / «Bolo dual», preseleccionada por el ajuste
   o por grasa y proteína, y siempre modificable. Con dual, hidratos y total
   mayores que cero: reparto por porcentaje. Sin hidratos: el del motor. Si no
   se puede planificar (ajustes ausentes o fuera de rango), todo ahora y la
   causa a la vista; nunca un reparto supuesto.
5. **Registro.** Al registrar un bolo dual se anota la dosis de «ahora» en el
   registro de dosis y, a continuación, un plan en `dual-plans.db` v1
   (append-only, módulo `shared/insulin-history`): dosis inmediata, dosis
   prevista, minutos y total. La dosis prevista no es insulina puesta y no
   entra en el IOB.
6. **Inicio.** Mientras haya un plan pendiente (el más reciente, sin cerrar y
   con menos de 6 h) se muestra «Segunda dosis del bolo dual»: tiempo restante
   o transcurrido, dosis prevista, «Poner X U ahora» (anota la dosis y cierra el
   plan; si la dosis no se guarda, el plan sigue pendiente y se dice por qué),
   «Cancelar» y «Recalcular en Bolo». Todo con confirmación. *Modificado por el
   ADR 0091: «Recalcular en Bolo» ya no existe.*
7. **Aviso.** A la hora prevista, una notificación local (`DualReminder`,
   alarma inexacta del sistema, sin permisos nuevos) que solo abre Inicio. Al
   dispararse vuelve a leer el plan y calla si ya no está pendiente. Un solo
   almacén para plan, cuenta atrás y aviso, de modo que no puede avisar de un
   plan ya resuelto. El receptor del aviso no está exportado ni tiene filtros;
   `verify.ps1` admite ese único receptor además del de Dexcom. *Modificado por
   el ADR 0091: además de la alarma, se comprueba con cada lectura de Dexcom y
   al abrir Next, y el aviso se muestra una sola vez por plan.*

## Diferencias con Legacy

- «Ahora» no se edita en el resultado: se anota la dosis repartida; otra
  cantidad se anota a mano en el registro de dosis.
- ~~«Recalcular» abre Bolo para un cálculo normal en lugar de un panel propio; el
  plan sigue visible y aparte, como en Legacy.~~ Sin «Recalcular» desde el ADR
  0091: la cantidad de la segunda dosis se edita en la tarjeta.
- Un solo tiempo en lugar de «duración» y «recordatorio».
- Sin modo alcohol (no existe en Next) ni activación por visión o aprendizaje.
- Anular la primera dosis no cancela el plan; se cancela en Inicio.
- La alarma se pierde si el teléfono se reinicia; la siguiente lectura de Dexcom
  o abrir Next la reponen (ADR 0091). Sin
  permiso de notificaciones no hay aviso y el panel de Inicio sigue funcionando.

## iOS

Reglas y registro en módulos comunes; almacén, alarma y vistas, de plataforma.

## Pruebas

- Motor: `CandidateDualDeliveryTest` (16 vectores), `DualSplitTest` (14).
- Módulo: `DualPlanTest`.
- App, JVM: `DualDeliveryTest`.
- Dispositivo: `SqliteDualPlansDeviceTest`, `ActivityDeviceTest`.

## Reversión

Revertir el commit. `dual-plans.db` es un archivo nuevo e independiente. Unos
ajustes guardados con esquema 6 seguirían siendo legibles solo por una versión
que conozca ese esquema: antes de revertir, guardar de nuevo los ajustes sin los
tres campos de bolo dual.
