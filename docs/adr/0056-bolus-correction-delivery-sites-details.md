# ADR 0056: bolo de corrección, «Todo ahora», punto de inyección a la vista y sin detalles del bloqueo en Bolo

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario, tras usar Bolo en el Pixel
  («No hay una forma clara de hacer un bolo de corrección», «Por defecto siempre
  está en bolo dual y debería de ser siempre "todo ahora"», «no aparece el mapa
  corporal después del cálculo para indicar en qué punto debes inyectarte. Lo
  mismo en la basal», «el botón de detalles del bloqueo habría que hacerlo
  desaparecer […] tenemos ya un apartado con el log de la app»); Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. No cambia el motor, sus reglas ni
  lo que se persiste; solo la forma de elegir entradas ya existentes y la
  presentación
- Modifica: ADR 0038 (preselección del dual), ADR 0050 (fila del punto en los
  formularios de dosis) y ADR 0017 (dónde se muestran los códigos)

## Decisión

1. **Bolo de corrección.** «Hidratos» tiene una tercera opción, «Solo
   corrección», y bajo «Calcular bolo» hay un botón «Calcular solo corrección
   (sin hidratos)» que la elige y calcula. Es una declaración de la persona: no
   hay comida, así que hidratos, fibra, grasa y proteína son `0`, igual que el
   formulario manual en blanco de ADR 0039. Lo escrito a mano se conserva para
   volver a usarlo. Sin glucosa utilizable sigue sin calcularse corrección
   (ADR 0039); no se anota comida con la dosis.
2. **«Todo ahora» por defecto.** Bolo solo preselecciona el bolo dual si el
   ajuste «Bolo dual por defecto» del perfil vale 1. La grasa y la proteína
   (15 g / 20 g, `DualSplit.autoEnabled`, la regla de la web de Legacy) ya no lo
   encienden. El reparto y sus reglas no cambian; la persona sigue eligiendo
   «Bolo dual» cuando quiere.
   **Modificado por el [ADR 0089](0089-auto-dual-by-fat-and-protein-thresholds.md)
   (2026-12-06):** con la estrategia Warsaw «Automática», la grasa y la proteína
   vuelven a preseleccionar el dual con las cantidades que la persona guarde en
   Ajustes → Cálculo (sin valor en el código); con «Factor simple» o sin elegir
   sigue empezando en «Todo ahora».
3. **Punto de inyección a la vista.** La fila «Punto de inyección» de los
   formularios de dosis (Bolo tras el cálculo y Basal) empieza desplegada, con
   «Toca: …» (el siguiente de la rotación de `bolus_ai`) y el mapa corporal. Se
   puede plegar; se sigue anotando el sugerido salvo que se elija otro o ninguno.
4. **Sin «Detalles del bloqueo» en Bolo.** Los códigos técnicos se ven en
   Diagnóstico. Bolo sigue siendo un destino que inicia la lectura del perfil
   (ADR 0017 §14, B10: la lista que fija `verify.ps1` no cambia); solo deja de
   pintar el bloque. Las causas reales de un total bloqueado siguen bajo el
   total, en palabras.

## Consecuencias

- `usableForTreatment` sigue en `false`, los bloqueos fail-closed y los códigos
  no cambian; ningún valor ausente pasa a `0` salvo la declaración explícita de
  «Solo corrección».
- Pruebas: `TestCalculationTest` (corrección = solo corrección, sin glucosa
  ninguna), `DualDeliveryTest` (sin preselección por grasa/proteína),
  `BolusLayoutTest`, `RotationSuppliesReminderTest` («Toca: …»), y las pruebas
  de dispositivo de Bolo/Diagnóstico y de Basal.
