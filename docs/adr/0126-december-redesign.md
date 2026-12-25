# ADR 0126: rediseño de diciembre de 2026 (dibujos con datos del motor, losetas y vista del Fold)

- Estado: **aceptado e implementado el 2026-12-25**; pendiente la revisión en el Pixel
- Fecha: 2026-12-25
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («hemos creado un nuevo diseño de pantallas, revísalo y adáptalo a la app,
  que no perdamos nada y no choque con nada»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor, los bloqueos fail-closed, los umbrales,
  los códigos estables, lo que se persiste ni lo que se envía
- Origen: carpeta de diseño del propietario (`docs/design`: guía, capturas, pantallas en HTML, iconos e imágenes). No se
  incluye en el repositorio por su tamaño (21 MB) y porque es material de trabajo; en la app entran solo los iconos,
  redibujados como vectores, el plato vacío y las plumas
- Modifica en lo visual: ADR 0040, 0100, 0101, 0102, 0103 y 0119

## Decisión

1. **Piezas comunes.** `Surfaces`, `Pieces`, `FormKit` y `DuoIcon` dan tarjetas, botones, campos, interruptores,
   losetas e iconos de dos tintas a todas las pantallas. Vistas nativas, sin WebView ni bibliotecas nuevas.
2. **Los dibujos solo pintan lo que ya se calculó.** El IOB, el COB, el reparto de la dosis, la curva de glucosa, el
   anillo de una comida y las franjas del día salen del motor o de lo escrito. La curva de «Acción de la insulina» pide
   al motor único de IOB lo que queda de una dosis de una unidad con los ajustes guardados; no hay fórmula en la vista.
3. **Lo que falta no se dibuja.** Sin glucosa vigente no hay número, un hueco de lecturas corta la curva, una comida con
   un nutriente sin anotar no tiene anillo y una acción de insulina no válida no tiene curva. Nunca un cero en su lugar.
4. **El color no va solo.** Cada dibujo lleva su cifra o su texto, y TalkBack lee ese texto y salta el adorno.
5. **Bolo y su resultado.** La dosis va grande sobre la pluma, con su reparto. Avisos, preguntas, causas y desglose son
   los de antes, en el mismo orden y por encima del botón de anotar. Total, avisos y botón se siguen viendo juntos sin
   desplazar (ADR 0108): si la pluma no deja sitio, es la pluma la que no se dibuja. La cuenta de la corrección («menos
   IOB») va bajo el botón, con el resto de cómo salió el total.
6. **Ajustes, Estado y Diagnóstico.** Losetas para las secciones; en Cálculo, los grupos que se tocan poco están plegados
   bajo su icono y se abren solos si tienen un valor no válido. En Estado, cada elemento dice siempre su nivel y su
   causa; el código y las horas se abren al tocar si no hay nada que revisar.
7. **Fold desplegado.** Desde 600 dp de ancho las pestañas pasan a la izquierda y las mismas tarjetas, en el mismo orden,
   van en dos columnas (`ScreenColumns`). Ninguna tarjeta se crea, se repite ni se quita al desplegar. «Más» usa cuatro
   losetas por fila.
8. **Notificaciones** dice también que quedan pocas agujas o pocos sensores (decisión del propietario del 2026-12-25), con
   la misma frase y el mismo umbral que Suministros, y un botón para abrirlo.
9. **Letra grande.** Con la fuente ampliada, las filas de dos o tres tarjetas pasan a una columna.

## Diferencias con el diseño

- El reparto del dual sigue en Ajustes → Cálculo. Cambiarlo en cada bolo, con el deslizador de la captura, sería una
  función nueva.
- La segunda dosis sigue en su tarjeta (ADR 0091), sin pantalla propia.
- Las losetas de «Más» describen cada pantalla; no llevan el dato del momento.
- En el Fold las dos columnas se desplazan juntas, no por separado.
- El aviso de suministros no tiene «Descartar»: desaparece al reponer.
- El visor de Escanear enseña un plato vacío, no la foto de comida de la muestra. «Mi plato» y el código de barras siguen
  como bloques de Escanear, sin pantallas de solo acceso.
- El rescate guardado no enseña «Ahora» con la glucosa (ADR 0113).
- Se usa la Inter Bold que ya está en la app; el diseño pide también SemiBold y ExtraBold.

## Pruebas

`RedesignTest` (anillos, pasos, columnas, símbolos de la curva y huecos), contraste mínimo de 4,5:1 de los textos nuevos
en los dos temas (`PresentationTest`, `DarkThemeDeviceTest`) y las pruebas de pantalla existentes.
`ScreenTourDeviceTest` abre todas las pantallas con un día sintético y guarda una imagen de cada una, en claro, oscuro,
con letra grande o en ancho, para revisar el aspecto sin datos reales. Falta la revisión en el Pixel.

## Reversión

Revertir la integración. No hay migraciones ni datos nuevos; los ajustes y registros guardados no cambian.
