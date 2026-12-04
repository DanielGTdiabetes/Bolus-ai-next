# ADR 0052: suministros y aviso de stock bajo

- Estado: **aceptado e implementado el 2026-12-04** (pruebas de módulo, JVM y
  de dispositivo)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: cobertura de LF-021 (suministros) y del aviso
  de suministros del bot (LF-026)
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28). Umbrales: los declara el usuario; no hay valor por defecto
- Evidencia clínica requerida: ninguna. Es inventario; no entra en ningún cálculo

## Auditoría de Legacy

`main` `e48c4ab896751091f323379b17c6211aff793487`, solo lectura.

- `models/user_data.py` `SupplyItem` (`supply_items`, cantidad entera, por
  defecto 0) y `api/user_data.py` GET/POST `/user/supplies`.
- `SuppliesPage.jsx`: agujas (caja 100, aviso 50, peligro 20) y sensores (caja
  1, aviso 4, peligro 2), ±1 y «Corregir».
- `useBolusCalculator.js` y `BasalPage.jsx`: restan una aguja por dosis
  guardada si la cantidad es mayor que cero.
- Bot: `proactive.check_supplies_status` a las 09:00 con silencio de 0,9 días
  (agujas < 10, sensores < 3, reservorios < 3), «⚠️ Quedan pocas agujas: N».
  La resta de agujas de la basal del bot importa un módulo inexistente
  (`app.services.supplies_service`) y falla en silencio.

Legacy tiene tres juegos de umbrales distintos (página, notificaciones, bot);
ninguno se porta.

## Decisión

1. Módulo `shared/supplies`: agujas y sensores; eventos de solo anexado
   (recuento, umbral, uso por dosis, aviso por día). Un uso resta uno solo de
   una cantidad conocida mayor que cero; una dosis usa una aguja una vez.
2. «Suministros» es un formulario: «Quedan» y «Avisar cuando queden menos de»
   por artículo, un «Guardar». En blanco: sin contar / sin aviso. Sin cajas ni
   umbrales por defecto.
3. Cada dosis guardada desde Bolo o Basal resta una aguja, como Legacy; si
   quedan menos que el umbral, aviso local «Quedan pocas agujas: N», como
   mucho uno por artículo y día; abre Suministros. Sin notificaciones permitidas
   la pantalla muestra «Stock bajo».
4. `supplies.db` v1 con disparadores de solo anexado y barrera de
   instrumentación; las pruebas no publican avisos.

## No portado

- Reservorios (solo bomba; el propietario usa plumas) y los umbrales y cajas
  literales de Legacy.
- La comprobación diaria a las 09:00: el aviso sale cuando una dosis deja el
  stock bajo, que es cuando cambia.

## Pruebas

`SuppliesTest`; `RotationSuppliesReminderTest`; `SqliteSupplyStoreDeviceTest`;
`RotationSuppliesDeviceTest`.
