# ADR 0132: glucosa en la pantalla de bloqueo

- Estado: **aceptado e implementado el 2026-12-27**; el propietario lo aprobó tras instalarlo en su Pixel («me
  convence, súbelo y fusiónalo en main»)
- Fecha: 2026-12-27
- Responsables de decisión: el propietario (diseño, probado antes con datos simulados en la rama
  `claude/lockscreen-glucose-demo`); Claude lo técnico
- Evidencia clínica requerida: ninguna. Es un visor: no calcula dosis ni cambia el motor, los avisos, los registros
  ni los envíos
- Relacionados: ADR 0023 (lectura y vigencia), ADR 0028 (IOB), ADR 0034 (formularios), ADR 0080 (límites de color),
  ADR 0083 (widget), ADR 0090 (flecha)

## Decisión

1. **Un fondo animado para el bloqueo.** Negro, con la glucosa, su flecha, su antigüedad y la línea de las últimas
   3 horas. Se ve al encender la pantalla sin desbloquear. La pantalla oscura se queda limpia: Android oculta ahí
   cualquier fondo de una app y el propietario descartó la notificación. Si se pone solo en el inicio, queda negro.
2. **Lo mismo que Inicio.** Lee `readDexcomScreen`, en solo lectura, con la misma vigencia, los mismos huecos y los
   mismos límites de color. Una lectura caducada nunca es el titular: todo pasa a gris, el titular es su antigüedad y el
   valor queda como «última». Sin lectura, dice la causa con las palabras de Inicio.
3. **Animación.** Una lectura no vista todavía se anima una vez al encender: un punto sube, empuja el final de la línea
   y la onda se calma en 1,7 s; las cifras cuentan a la vez. Si llegó con la pantalla oscura, espera. Después no se
   dibuja hasta que cambia lo que dice. Respeta el ajuste del sistema que elimina las animaciones.
4. **Nunca una cifra vieja al encender.** Al dejar de verse, el fondo se pinta de negro, así que el último dibujo no
   puede asomar horas después mientras se lee el dato nuevo.
5. **Insulina activa, opcional y apagada de serie.** Es el IOB del motor único, leído como lo leen los avisos. Si no se
   puede calcular, no aparece; nunca `0`. Con un decimal.
6. **Ajustes → Bloqueo**, con un único «Guardar»: mostrar el número y mostrar la insulina activa. Ocultar el número oculta
   también la insulina y la última lectura. Next no cambia el fondo: abre la pantalla del sistema y elige la persona.
7. **Rojo y naranja propios.** Más puros que los del tema oscuro: sobre negro y en línea fina, el rojo coral parecía
   naranja (informe del propietario). Los límites no cambian y el resto de la app conserva sus colores.
8. **Servicio.** `GlucoseWallpaperService` solo lo puede enlazar el sistema (`BIND_WALLPAPER`); sin permisos nuevos.
   `verify.ps1` comprueba esa forma. No escribe en ningún registro, no usa la red y no anota nada.

## Límites

- La franja está medida en la pantalla exterior del Pixel 10 Pro Fold; en otras pantallas podría rozar el reloj.
- Lo ya visto se recuerda en memoria: tras reiniciar Next, la última lectura se anima una vez más.
- iOS no admite fondos animados de terceros: la alternativa es un widget de bloqueo (WidgetKit), sin la animación.
- La copia local guarda las dos opciones, pero el fondo hay que ponerlo de nuevo en el móvil restaurado.

## Pruebas

- JVM: `LockViewTest` y `PushAnimationTest`, con lecturas sintéticas: vigencia, colores, huecos, escala, número oculto,
  insulina desconocida, animación y encaje entre la fecha y el candado.
- Emulador (Android 15), con lecturas sintéticas: animación, valor bajo, lectura caducada, sin lectura y fondo negro al
  encender. `NavigationDeviceTest` cubre Ajustes → Bloqueo.
- Pixel: instalado sobre la versión de `main` sin cambios en datos, permisos ni recepción Dexcom.
- Sin medir: el consumo de batería. Sin comprobar por Claude: la pantalla interior.
