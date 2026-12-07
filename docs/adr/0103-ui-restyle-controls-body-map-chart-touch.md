# ADR 0103: rediseño visual, paso 4 (controles propios, mapa corporal, gráfica táctil y flecha en el anillo)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («veo menus que estan igual de feos que antes sin cambiar, por ejemplo el
  de escaneo»; «creo que sobran las casillas con los puntos si se puede hacer directamente en el dibujo del cuerpo […]
  solo con el último punto es suficiente»; «La grafica de la glucosa se debria de poder tocar y desplazar un punto
  para seguir la curva y saber un valor a tal hora»; «la flecha no iba dentro?»; «arregla también la pantalla del
  historial»; «en la del asistente basal, el historial también queda como una lista»; «el historial de 14 días, que no debería de
  ser tan largo»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor, las lecturas, su vigencia, lo que se
  persiste ni la regla del punto sugerido

## Contexto

Los pasos 1 a 3 (ADR 0100 a 0102) vistieron las piezas del kit. Las pantallas que crean sus propios botones y campos
(Escanear, MyFitnessPal, historial, envíos externos, Basal, catálogo, comidas, Ajustes → Cálculo) seguían con los
controles de Android. El mapa corporal repetía en casillas los puntos del dibujo y enseñaba un historial sin fin. La
gráfica de Inicio no dejaba leer un punto, y el anillo de vigencia salía vacío con la flecha fuera, al lado del número.

## Decisión

1. **Controles propios**: `Surfaces.button`, `Surfaces.primary` y `Surfaces.field` visten los botones y campos que
   crea cada pantalla como los del kit (en relieve, 52 dp, texto de acento; la acción principal rellena; el campo, una
   caja redondeada con borde). Su tipo, texto, etiqueta y comportamiento no cambian. Escanear deja de repetir su título
   en una tarjeta de explicación.
2. **Mapa corporal**: el punto se elige tocando el dibujo. La lista de casillas solo aparece con TalkBack, para quien
   no puede tocar el dibujo; «Sin anotar punto» sigue donde estaba. La leyenda dice qué es rojo (el último) y verde
   (el sugerido). Desaparece el historial: el último punto ya está marcado en el dibujo. Lo anotado no se borra.
3. **Gráfica de Inicio táctil**: al tocarla y deslizar el dedo, una línea marca la **lectura real** más cercana en el
   tiempo y una etiqueta dice su valor y su hora («124 mg/dL · 15:58»). Nunca se interpola entre dos lecturas. La
   etiqueta va arriba de la gráfica, o al pie si la lectura está alta; el lector de pantalla la anuncia. Mientras el
   dedo está en la gráfica la página no se desplaza; la marca se queda hasta el siguiente toque.
4. **Flecha dentro del anillo**: en Inicio, mientras se enseña el número con su anillo, la flecha de tendencia de esa
   misma lectura (ADR 0090) va en el centro del anillo en lugar de tras el número. El lector de pantalla sigue diciendo
   la flecha en palabras con el valor. Bolo y el widget no cambian.
5. **Historial y historial de basal**: los totales del periodo van en una tarjeta, con el inicio del registro en letra
   pequeña; cada día, un encabezado discreto; cada anotación, una tarjeta con su icono (pluma azul para la insulina
   rápida, cubiertos para la comida, pluma ámbar para la basal) y lo anotado. Debajo, cada destino de envío en una línea
   con su estado y, si la hay, su acción como enlace («Enviar a Dexcom»); y «Editar» y «Cálculo» (antes «Ver u ocultar
   el cálculo») como enlaces pequeños. Los textos, totales, etiquetas y lo que hace cada acción no cambian.
6. **Historial (14 días) de Basal**: enseña los 3 días más recientes y «Ver los 14 días» despliega el resto («Ver
   menos» lo vuelve a plegar). Los 14 días y los contadores se siguen calculando igual; 3 es un tamaño de pantalla, no
   una ventana clínica.

## Consecuencias

- `GlucoseChartPlot` gana `readouts` (una por punto, en el mismo orden), compuesto en la pieza pura con prueba
  unitaria. `FreshnessRing.show` acepta la flecha.
- `EntryCards` es la tarjeta de una anotación, común a Historial y Basal; `ExternalSyncEntryViews` pone el estado y
  la acción de cada envío en una línea.
- Las pruebas de dispositivo del mapa corporal tocan el dibujo en la posición de cada punto.
