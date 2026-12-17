# ADR 0108: la comida de MyFitnessPal espera en Bolo y el resultado es su propia pantalla

- Estado: **aceptado e implementado el 2026-12-17**
- Fecha: 2026-12-17
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («no debería pasar que se perdiera»; «es muy poco intuitivo porque tengo que
  darle a calcular y luego desplazar la pantalla hacia abajo para ver la información del cálculo y aceptarlo»); Claude
  lo técnico
- Evidencia clínica requerida: ninguna. No cambia ningún cálculo, umbral ni dosis
- Amplía: ADR 0035 (aviso de la comida), ADR 0064 (cobertura)
- Modifica: ADR 0077 §1 (orden bajo el total)

## Contexto

Registro del Pixel del 2026-12-16, leído en solo lectura (códigos y horas): la lectura al salir de MyFitnessPal
terminó bien y avisó a las 19:36:38; a las 19:36:45 se abrió un episodio de riesgo de hipoglucemia y su aviso salió
encima; a las 19:36:48 hubo un toque y se abrió Next. La comida estaba guardada en su borrador, pero Bolo no la
mostraba: solo el aviso llevaba a ella. Next no retira el aviso de la comida al mostrar el de glucosa (`keepOnly` solo
mira sus canales); cómo desapareció no se puede saber, porque Android ya no conservaba esos eventos.

«Calcular bolo» ya subía el resultado (ADR 0077), pero durante los 2 s siguientes a «Usar en el bolo» ganaba la
posición de la comida recién elegida: calcular en ese momento dejaba el resultado debajo, fuera de la vista. Con una
glucosa escrita que hay que confirmar (ADR 0088) tampoco subía nada. Y aunque subiera, el botón de anotar nunca cabía:
medido en el Pixel 10 Pro Fold cerrado, de 1.748 px útiles la tarjeta del total ocupa 814 y el mapa corporal, que iba
entre ella y el botón, 1.296.

## Decisión

1. **Bolo ofrece las comidas que esperan.** Sobre la comida elegida, «MyFitnessPal: sin bolo todavía» con un botón por
   comida: «Usar Cena · 60 g de hidratos». Son los borradores importados del diario de hoy con algo que dosificar según
   la cobertura del ADR 0064; si una dosis ya cubre parte, dice los gramos nuevos. Se deriva cada vez de los borradores
   y del registro de dosis: no se guarda ningún estado.
2. Una cobertura o unos hidratos desconocidos no esconden la comida: el botón lo dice.
3. El toque elige la comida, como «Usar en el bolo» de Comidas. Nada se elige ni se calcula solo.
4. Si la lectura termina con Bolo abierto, la comida aparece en ese momento; con un campo en edición, al siguiente
   repintado.
5. **El resultado es una pantalla propia** (propietario, 2026-12-17: «quedaría mejor que fuera un cambio de pantalla, al
   calcular que pasara a la pantalla de aceptar con los resultados y el mapa corporal», «siempre que pueda volver atrás
   para modificar algo del cálculo»). Con un resultado, o la pregunta de una glucosa poco plausible, Bolo enseña solo
   eso, desde arriba: de qué sale (hidratos y glucosa con su antigüedad), el total con sus avisos, «Cantidad puesta» y
   el botón de anotar, el punto de inyección con el mapa abierto y el desglose.
   - «Atrás», «Cambiar datos» y la pestaña Bolo vuelven al formulario, en el sitio donde estaba y con todo lo escrito.
     El resultado se descarta: hay que calcular otra vez para anotar.
   - Un enlace a Bolo («Usar en el bolo», el aviso de cetonas) lleva al formulario, nunca a un resultado anterior.
   - Un resultado que deja de estar al día se recalcula en su pantalla y lo dice, como antes (ADR 0084).
   - Sustituye el desplazamiento del ADR 0077 §1 y su orden: el botón va justo bajo el total y el mapa, después.
6. Las líneas de Autosens, la de la flecha y la hora del cálculo van tras el mapa. Los avisos, el reparto, el prebolo,
   los modos y lo declarado siguen sobre el botón.

## Límites declarados

- Una comida dosificada con los hidratos escritos a mano no queda enlazada (ADR 0064) y sigue ofrecida hasta
  medianoche. Pasada la medianoche, la comida de ayer está en Comidas.
- El aviso de glucosa sigue teniendo prioridad sobre el de la comida: es el más urgente.

## iOS

La lista se deriva de módulos compartidos; solo los botones son de plataforma.

## Pruebas

- `PendingImportedMealsTest` (JVM): sin dosis, cubierta, ampliada, otro día, vacía, ya elegida, cambiada, desconocida.
- `ActivityDeviceTest.boloTakesTheAmountGivenBeforeNotingTheDose` (Pixel): ida al resultado y vuelta por las dos vías con lo
  escrito intacto.
- `ActivityDeviceTest.aMealReadTodayIsOfferedInBoloAndItsResultComesIntoViewAtOnce` (Pixel): de la lista al resultado,
  con el total y el botón de anotar dentro de la pantalla.
