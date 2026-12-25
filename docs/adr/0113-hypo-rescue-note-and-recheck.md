# ADR 0113: anotar un rescate de hipoglucemia y volver a mirar a los 15 minutos

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM en verde; pruebas de dispositivo escritas y
  compiladas, sin ejecutar en el Pixel)
- Fecha: 2026-12-25
- Responsables de decisión: el propietario, que pidió la mejora; Claude lo técnico
- Evidencia clínica requerida: ninguna nueva. Las dos cifras son la regla del 15 que ya aprobó el propietario en el
  ADR 0087 (15 g y volver a mirar a los 15 minutos; ADA 2026 §6, SEEN 2020)
- Fuente de Legacy: ninguna. Es una capacidad nueva de Next
- Relacionado: ADR 0037 y 0045 (registro de comidas), ADR 0053, 0091 y 0098 (avisos de glucosa), ADR 0086 (comida sin
  dosis), ADR 0092 (envíos), ADR 0114 (el aviso que vuelve)

## Contexto

El aviso de hipoglucemia no daba ninguna forma de anotar los hidratos tomados. Anotados como una comida de 15 g o más,
30 minutos después salía «Comida sin dosis anotada» (ADR 0086), que pide comprobar la insulina justo tras una bajada, y
más tarde podía salir «Revisión después de comer».

## Decisión

1. **El rescate es un campo del registro de comidas**, no un nombre ni una cantidad: `rescue` en `MealEvent.Meal` y en
   `meal-log.db` v4. Las filas anteriores quedan como no rescate. Un rescate nunca lleva dosis; una corrección conserva
   la marca y no puede ponerla ni quitarla. La identidad y la idempotencia son las de cualquier comida.
2. **«He tomado hidratos»** abre un formulario: hidratos (propone 15 g, se cambian), fecha y hora (la de abrirlo) y un
   «Guardar». Se llega desde la notificación del riesgo de hipoglucemia, su pantalla completa, su episodio en Compañero y
   la guía de glucosa baja de Bolo. Como la pantalla completa, se ve sobre el bloqueo. Nada se guarda sin «Guardar».
3. **Al guardar** se anota la comida con su marca; la confirmación sustituye al formulario (ADR 0110). El aviso de
   hipoglucemia que siga pendiente queda como «Entendido»; uno ya contestado o pospuesto se queda como estaba.
4. **«Vuelve a mirar la glucosa»**: una notificación local 15 minutos después de la hora del rescate, con la glucosa
   actual, su antigüedad y su flecha, o la causa si no hay. Solo texto; abre Inicio. Se comprueba con su alarma, con cada
   lectura de Dexcom, al cambiar el registro de comidas y al abrir Next, y sale una sola vez por rescate
   (`hypo-rescue.db`, en la copia local y en Estado).
5. Un rescate **no da** el aviso de comida sin dosis ni la revisión después de comer. Bolo no lo ofrece como comida en
   espera ni como añadido: esas dos ayudas no leen el registro de comidas, y `verify.ps1` lo comprueba.
6. Cuenta en los hidratos activos (COB) y se envía a Dexcom y Nightscout como cualquier comida sin dosis, sin campos
   nuevos. En Historial e Inicio se ve como «Rescate».

No cambian el motor, el cálculo del bolo, su huella ni su auditoría, y no concede autoridad de tratamiento.

## Límites

- Android enseña tres botones por notificación. La del riesgo de hipoglucemia lleva «He tomado hidratos», «Entendido» y
  «30 min»; «Descartar» sigue en la pantalla completa y en Compañero.
- Abrir el formulario quita la notificación y su sonido, pero no contesta el episodio: sin «Guardar» sigue pendiente y
  se repite como cualquiera.
- Con el registro de comidas sin empezar no se guarda y se dice dónde empezarlo.
- La alarma es inexacta y se pierde al reiniciar; la siguiente lectura o abrir Next la reponen. No hay caducidad: un
  aviso perdido sale tarde, con la hora del rescate a la vista.
- Un rescate anotado cuando sus 15 minutos ya han pasado no da notificación; la confirmación lo dice.
- Autosens, la comprobación de ISF y las gráficas lo tratan como cualquier comida anotada.

## Pruebas

`MealLogTest`, `HypoRescueTest`, `MissedBolusTest`, `DexcomPlannerTest` (mismo envío que sin la marca),
`GlucoseAlertInputsTest`, `GlucoseAlertServiceTest`, `RescueFormTest` y `LocalBackupStoresTest` (migración v3 → v4). De
dispositivo, sin ejecutar: `SqliteMealLogDeviceTest`, `SqliteHypoRescueStoreDeviceTest`, `RescueDeviceTest`,
`HypoFullScreenDeviceTest`, `GlucoseAlertDeviceTest` y `TestCalculationDeviceTest`.
