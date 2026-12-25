# ADR 0101: rediseño visual, paso 2 (menos texto de relleno, «Más» agrupado y la alarma a pantalla completa)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («Hay mucho texto de relleno, me gusta el diseño que has preparado que
  queda más limpio todo»; de la alarma: «revísala, que creo que se puede mejorar»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor, los bloqueos fail-closed, los
  códigos estables, lo que se persiste, los avisos ni sus causas
- Aspecto actualizado por el [ADR 0126](0126-december-redesign.md)

## Contexto

El paso 1 (ADR 0100) cambió la base común. Visto en el Pixel, al propietario le sobraba texto de relleno y prefería
lo limpio de la maqueta. También pidió revisar la pantalla del aviso de hipoglucemia a pantalla completa
(ADR 0098), que usaba botones planos y cuadrados del sistema y dejaba la glucosa debajo del texto.

## Decisión

1. **Cabecera**: el título de la pantalla, más grande, sin el rótulo «Bolus AI Next» encima.
2. **Textos de relleno fuera**: «Tu día, en un vistazo» y su línea en Inicio, «Acciones rápidas», y «Todo en un solo
   sitio» y su línea en Más. Ningún texto que diga una causa, una antigüedad o un estado se quita.
3. **Enlaces**: la flecha «›» escrita tras el nombre pasa a ser un icono dibujado; el lector de pantalla dice solo
   el nombre. Las acciones de Inicio (Mis platos, Calcular, Báscula, Alimentos) y las fuentes de la comida de Bolo
   (Comidas, Mis platos, Alimentos) son baldosas con icono encima del nombre; «Calcular» es la acción principal
   de Inicio, con el relleno del acento.
4. **Más**: cada grupo es una tarjeta con filas: icono sobre una baldosa del color del grupo, nombre, una línea de
   lo que hay y la flecha. El nombre del grupo va pequeño, en mayúsculas y en su color. Las filas conservan la
   etiqueta `link:<ruta>`, así que se recorren y abren como cualquier enlace.
5. **Alarma a pantalla completa**: icono de aviso arriba, el título, la glucosa grande en su propia tarjeta con su
   estado, su antigüedad y su flecha, el texto, y los botones al pie: «Entendido» grande y blanco, «30 min» y
   «Descartar» uno al lado del otro con borde. El rojo que parpadea llega por detrás de las barras del sistema.
   Textos, etiquetas, botones, acciones, parpadeo, vibración y cierre son los del ADR 0098.

## Fuera de este paso

- La tarjeta de glucosa con el anillo de vigencia, la actividad reciente en filas con icono (sus líneas llegan
  ya compuestas) y las gráficas.
- Una línea de Bolo que el propietario ve como relleno al calcular y que no se ha identificado todavía; se mirará
  con el resultado de este paso en el móvil.

## Consecuencias

- Las cadenas `overview_intro`, `overview_detail`, `quick_actions`, `menu_intro`, `menu_detail` y
  `open_destination` desaparecen; cada entrada de Más gana una línea `menu_detail_*`.
- Ninguna etiqueta de prueba cambia. El nombre de cada grupo de Más se escribe en mayúsculas en pantalla.
