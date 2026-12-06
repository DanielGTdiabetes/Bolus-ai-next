# ADR 0036: IOB y último bolo en Inicio, y pantalla Historial

- Estado: **aceptado e implementado el 2026-12-03** (pruebas JVM y de
  dispositivo; véase «Pruebas»)
- Fecha: 2026-12-03
- Ampliado por: ADR 0045 (corregir un registro con un evento enlazado, hora declarada, nota, periodo a medida; esquemas v2)
- Fase y criterio de aceptación: fase 7 («revisión humana» con IOB, último
  bolo e historial a la vista) y cobertura funcional de LF-009, LF-010 y LF-029
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28)
- Evidencia clínica requerida: ninguna. No hay regla, límite, vigencia ni
  valor por defecto nuevos: se muestra lo que ya calcula el motor único y lo
  que ya guarda el registro local de dosis
- Amplía: ADR 0028 (registro local de dosis) y ADR 0033 (último bolo). Precisa
  el ADR 0017 §14: Inicio también inicia la lectura del perfil

## Contexto

Inicio mostraba «IOB», «COB» y «Último bolo» con textos fijos («Desconocido»,
«No disponible») y «Actividad reciente» e Historial decían que no había nada
guardado. Desde el ADR 0028 sí lo hay: el registro local de dosis, con el IOB
candidato del motor único (ADR 0026) y el último bolo que lee el aviso de
apilamiento (ADR 0033). Solo se veían dentro de Bolo.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`,
`frontend/src/pages/HistoryPage.jsx` (LEGACY_SOURCE_MAP §11). El Historial de
Legacy lee los tratamientos del backend y ofrece: totales del periodo
(insulina, hidratos, proteína, grasa y fibra), periodo de 7 días o a medida,
lista de transacciones con sus macronutrientes y notas, edición y borrado de un
registro y «Guardar como favorito».

## Decisión

1. **Inicio.** `HomeSummaryText.compose` (puro) compone tres celdas:
   - **IOB**: el resultado de `TestCalculation.iob` en el instante de pintar,
     es decir, el IOB candidato del motor único con la acción de la insulina
     de los ajustes y el registro local. Mismo camino que el cálculo de prueba;
     ninguna fórmula fuera del motor.
   - **Último bolo**: `TestCalculation.lastBolus` (ADR 0033) y las unidades de
     la dosis activa más reciente. Hasta 24 h se muestra «hace N min»; después,
     su fecha y hora. Un registro empezado y sin dosis dice «Ninguno» y desde
     cuándo responde.
   - **COB**: sin dato. Next no tiene regla de COB ni registro de comidas con
     hora (LF-015); la celda lo dice como causa real, no como aviso de política.
   Un valor ausente es «Sin dato» con su causa en una línea bajo las celdas
   (registro sin empezar, registro que aún no cubre la acción de la insulina,
   ajustes sin acción de la insulina, lectura pendiente, hora del móvil
   anterior a una dosis). Nunca `0`: `0 U` solo aparece cuando el motor lo
   calcula con cobertura completa.
2. **Actividad reciente** lista las tres dosis activas más recientes. Con el
   registro ilegible o sin empezar muestra esa causa, no «sin dosis».
3. **Historial** (`HistoryText.view`, puro; `HistoryScreen`) lista el registro
   por días, de la más reciente a la más antigua, en solo lectura:
   - cada dosis con hora, unidades y origen; las anuladas siguen en la lista,
     marcadas, y no cuentan en ningún total;
   - por día, número de dosis y suma exacta (decimal) de unidades;
   - total de los últimos 7 días, o «desde el inicio del registro» si el
     registro es más joven: nunca afirma un periodo que no cubre;
   - las dosis que salieron de un cálculo permiten desplegar el registro de
     auditoría guardado, tal cual se escribió (detalle técnico plegado);
   - páginas de 50 anotaciones (tamaño de presentación; los totales de un día
     cuentan también lo que queda fuera de la página); desde el
     [ADR 0081](0081-bounded-lists.md), «Últimos 7 días» lista solo las 10 más
     recientes y el resto se busca eligiendo fechas.
   Anotar y anular siguen solo en Bolo.
4. **Lecturas.** Inicio e Historial leen el registro al entrar y al volver a
   primer plano. Inicio llama a `ensureLoaded` del perfil, la misma lectura de
   solo lectura que ya inicia Bolo (ADR 0017): nunca reintenta, guarda,
   confirma ni revoca. El refresco de 30 s de Inicio recalcula el IOB con el
   reloj inyectado.
5. **Datos y autoridad.** Nada se guarda, sincroniza ni envía. El IOB sigue
   siendo candidato (`usableForTreatment = false`, validación pendiente en el
   resultado); la pantalla no repite ese aviso (AGENTS.md §3, «Avisos de
   política en la interfaz») y no ofrece ninguna acción de tratamiento.

## Lo que no cubre

Respecto al Historial de Legacy quedan sin equivalente, y así constan en el
inventario: hidratos, proteína, grasa, fibra y notas por registro y sus totales
(Next no guarda todavía la comida con su hora junto a la dosis), periodo a
medida, edición de un registro (en Next una dosis se anula y se anota otra;
no se edita) y «Guardar como favorito». Tampoco hay COB, tratamientos en la
gráfica ni gráfica basal.

## iOS

Composición de texto pura sobre el motor y el registro compartidos; la vista es
de plataforma. Sin API exclusiva de Android.

## Pruebas

- JVM: `ActivitySummaryTest` (registro desconocido nunca es cero ni «sin
  dosis», IOB del motor, último bolo, anuladas, causas, días, totales, página).
- Dispositivo: `ActivityDeviceTest` (Inicio e Historial con perfil y registro
  sintéticos en memoria), `NavigationDeviceTest` (entrada en frío sin valores)
  y `BolusProfileDetailsDeviceTest` (Inicio inicia la única lectura del perfil).

## Reversión

Revertir el commit: no hay cambio de esquema ni de datos guardados.
