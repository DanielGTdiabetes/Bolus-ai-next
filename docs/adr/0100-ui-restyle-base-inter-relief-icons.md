# ADR 0100: rediseño visual, paso 1 (Inter, colores, relieve e iconos de la barra)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario («ahora parece hecha por IA al 100 % con algo estándar de
  plantilla»; de la maqueta eligió «3D, Inter, azul»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor, los bloqueos fail-closed, los
  códigos estables, lo que se persiste ni ningún texto
- Aspecto actualizado por el [ADR 0126](0126-december-redesign.md)

## Contexto

El estudio del 2026-12-07 encontró que la interfaz parecía de plantilla: iconos hechos con caracteres de texto
(⌂ ♡ ◎ + ☰), todas las tarjetas y botones iguales y planos, la fuente del sistema y una sola tinta azul. Con la
maqueta «Bolus AI Next · maqueta de interfaz» (artefacto privado del propietario) el propietario eligió relieve 3D,
la fuente Inter y el acento azul.

El rediseño va por pasos. Este primero cambia la base común, de modo que llega a todas las pantallas que usan el
kit (`ProfileViews`, `FormKit`, `ScreenRenderer`), también a las añadidas después:

1. **Inter** (SIL Open Font License 1.1, `docs/licenses/OFL-Inter.txt`) como fuente de la app, en regular y
   negrita, incluida en el APK: sin red ni servicios de Google. Las cifras de los textos del kit usan dígitos de
   ancho fijo (`tnum`), para que una cifra que cambia no mueva el resto.
2. **Colores** de la maqueta en los dos temas, con los mismos nombres de recurso. Todo par de texto y fondo sigue
   con contraste AA (≥ 4,5:1), que comprueban `PresentationTest` y `DarkThemeDeviceTest`.
3. **Relieve**: tarjetas con un degradado suave hacia arriba y sombra de elevación; botón principal con degradado
   del acento y sombra de su color; botones secundarios elevados. En el tema claro la sombra sustituye al borde;
   en el oscuro, donde la sombra apenas se ve, se conserva el borde.
4. **Iconos vectoriales** en la barra inferior (estilo Material Symbols Rounded, dibujados como `VectorDrawable`,
   sin librerías) con una píldora del acento detrás del icono de la pestaña abierta. La etiqueta sigue debajo y
   el lector de pantalla dice la misma etiqueta de antes.

## Fuera de este paso

- Pasos siguientes: la tarjeta de glucosa con el anillo de vigencia, la jerarquía de botones de Inicio y Bolo,
  la actividad en filas con icono, «Más» agrupado, la cabecera sin «Bolus AI Next» y las gráficas (franja del
  rango del perfil, último punto resaltado, marcas con icono). Cada uno con su ADR o como enmienda de este.
- La etiqueta «Dexcom conectado» y el selector de horas de la gráfica de la maqueta son funciones nuevas, no
  presentación: no entran sin decisión propia.

## Consecuencias

- El tamaño del APK crece en unos 690 KB por las dos fuentes.
- Las gráficas dibujadas con `Paint` siguen con la fuente del sistema hasta su paso.
- Ningún texto, etiqueta de accesibilidad ni etiqueta de prueba (`tag`) cambia, salvo la etiqueta visible de las
  pestañas, que pierde el carácter que hacía de icono (`tab_label`).
