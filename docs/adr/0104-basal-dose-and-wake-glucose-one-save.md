# ADR 0104: la basal y la glucosa al levantarme con un solo «Guardar», y la lectura de la hora indicada

- Estado: **aceptado e implementado el 2026-12-12** (pruebas JVM; la de dispositivo, véase «Pruebas»)
- Fecha: 2026-12-12
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («Cuando añado la basal tengo que hacer dos pasos, aceptar o cambiar la
  cantidad de insulina y luego aceptar "al despertar" la glucosa. En bolus_ai esto se hacía con una sola opción, él
  directamente al aceptar la insulina añadía la glucosa. Si quiero añadirla a posterior porque me he olvidado, ¿puedo
  indicarle la hora y ella añadirá el valor de mi glucosa de ese momento?»); Claude lo técnico
- Evidencia clínica requerida: ninguna. No hay cifras nuevas ni cambia la regla de «Impacto cambios», «Estado basal»
  ni el motor; la glucosa al levantarse sigue sin entrar en el IOB, la predicción ni el bolo
- Amplía: ADR 0049 (check-in local), ADR 0034 (un único «Guardar»), ADR 0077 (formulario de la basal)

## Contexto

El ADR 0049 dejó dos tarjetas en Basal, cada una con su «Guardar»: «Anotar basal» y «Glucosa al levantarme». En
`bolus_ai` (`main` `e48c4ab896751091f323379b17c6211aff793487`, `frontend/src/pages/BasalPage.jsx`,
`handleCheckinWake`) el botón «☀️ Al Levantarme» guarda la dosis y después el check-in con una sola pulsación;
«Solo Guardar» guarda solo la dosis.

Para la glucosa, `bolus_ai` (`backend/app/api/basal.py`, `create_checkin`) pide siempre la **última** lectura de
Nightscout (`get_latest_sgv`), aunque el formulario tenga otra fecha y hora: no busca la lectura de la hora
indicada. En Next, cambiar la hora de la tarjeta dejaba el valor de la última lectura y lo guardaba como manual.

## Decisión

1. **Casilla en «Anotar basal».** El formulario lleva la casilla «Anotar también la glucosa al levantarme». Marcada,
   el único «Guardar» anota la dosis y, a continuación, la glucosa al levantarse.
   - La casilla nace sin marcar y recuerda cómo se dejó (preferencia del móvil `basal-form`; ausente o ilegible es
     sin marcar). No entra en la copia local: es una preferencia del formulario, no historial.
   - La glucosa que se anota es la lectura Dexcom de la hora de la dosis (punto 3), guardada como `dexcom` con el
     instante de la lectura. Bajo la casilla se dice antes de guardar qué se va a anotar, con la hora y la
     antigüedad de la lectura.
   - Un día que ya tiene glucosa al levantarse no recibe otra desde la dosis: una segunda dosis o una dosis anotada
     por la tarde no sustituye el despertar. Se dice bajo la casilla.
   - Sin lectura, o sin poder leer Dexcom, se guarda solo la dosis y se dice la causa; nunca un valor supuesto.
   - La dosis se guarda primero. Un check-in rechazado no la deshace y se dice con su código.
2. **Tarjeta «Glucosa al levantarme».** Sigue para anotarla sin dosis, corregirla o escribirla a mano. Al cambiar su
   hora (escrita o con «Calendario»), el valor pasa a ser la lectura Dexcom de esa hora mientras siga en blanco o
   sea la lectura que puso el formulario; un valor escrito por la persona no se sustituye. Si esa hora no tiene
   lectura, el valor queda en blanco con su causa.
   La hora de la tarjeta empieza siendo la de ahora, no la de la lectura (propietario, 2026-12-12: «Por defecto
   que tenga la hora de ese momento»). El valor es la última lectura si es de hoy; al guardar conserva el instante
   de la lectura. Una última lectura de otro día no se propone.
3. **Qué es «la lectura de una hora».** La última lectura guardada en el registro Dexcom local hasta el final de
   ese minuto, dentro del mismo día local. Es lo que el formulario habría propuesto en ese momento.
   - No se exige cercanía: no hay cifra aprobada y no se inventa (el ADR 0049 ya guarda el check-in sin política de
     vigencia). La hora y la antigüedad de la lectura se muestran siempre.
   - Nunca se toma una lectura de otro día: el check-in se archiva en el día de su lectura y no puede caer en un
     día que no se pidió.
   - Un registro Dexcom ilegible es desconocido, no «sin lectura».
   - Mientras el formulario muestre la hora pedida, el check-in conserva el instante de la lectura y la fuente
     `dexcom`; si se cambia el valor, es `manual`.
4. **Divergencia declarada de `bolus_ai`**: allí el check-in toma la última lectura sea cual sea la hora del
   formulario; Next toma la de la hora indicada.

## Lo que no cambia

- El motor, el IOB, la predicción, el bolo y sus huellas.
- La regla de «Impacto cambios» y de «Estado basal», el esquema de `basal-doses.db` y el evento
  `BasalEvent.CheckIn`: cuenta el último de cada día.
- Los envíos a Dexcom y Nightscout (ADR 0092): la glucosa al levantarse no se envía.

## iOS

Regla pura en la capa de pantalla (`BasalCheckIns.readingAt`, `retimed`, `withDose`), sin API de Android. La
preferencia de la casilla tendrá su equivalente en `UserDefaults`.

## Pruebas

- **JVM** (`BasalScreenTest`): la lectura de una hora es la última de ese día hasta el final del minuto y nunca la
  de otro día; registro ilegible; el check-in con la hora cambiada toma esa lectura con su instante y fuente
  `dexcom`; una hora a medio escribir no cambia nada; sin lectura queda en blanco con su causa y no se guarda; un
  valor escrito no se sustituye; la casilla nace sin marcar; un día con glucosa anotada no recibe otra y no se
  consulta el registro; textos.
- **Dispositivo** (`BasalDeviceTest.oneSaveNotesTheDoseAndTheWakingGlucose`): la casilla nace sin marcar; marcada,
  un «Guardar» anota la dosis y la lectura, y la casilla sigue como se dejó.
