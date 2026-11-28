# Validación del techo de IOB y del aviso de apilamiento — 2026-11-28

ADR 0033. Fases 3 y 7, en modo de prueba. Ningún resultado es utilizable para
tratamiento.

## Legacy

Solo lectura. Reglas fijadas en `bcac891d85e6fb3e84398c118061e6aeae3f73f1`;
`main` estaba en `e48c4ab896751091f323379b17c6211aff793487`, con los ficheros
de cálculo idénticos. Se descargó un commit de cada SHA a una carpeta temporal
y se ejecutó únicamente la función pura `_calculate_core` con entradas
sintéticas, como en las capturas anteriores. Nada se escribió en Legacy.

## Qué se ejecutó

`.\scripts\verify.ps1 -DeviceTests` sobre la rama `claude/iob-ceiling` con
`main` `150d6a1` fusionado, en el Pixel 10 Pro Fold (`rango`, Android 17,
API 37, build `CP3A.261005.005`), único dispositivo en `adb devices`.

- Gradle `BUILD SUCCESSFUL`.
- Vectores de Legacy reproducidos desde el SHA fijado, incluido
  `CandidateIobCeilingLegacyVectors.kt` (28 casos).
- Instrumentación `OK (207 tests)`.

Las APK de prueba se retiraron al terminar. Next quedó instalada con la versión
de esta rama.

## Qué demuestra

- Paridad exacta con Legacy en los 28 casos: techo no alcanzado, justo en el
  techo, recorte de la parte inmediata, recorte con IOB, IOB en el techo o por
  encima, techo 0 y ausente, parte extendida retirada o recortada, techo antes
  del ejercicio, redondeo y bolo máximo después, parada por glucosa baja y el
  aviso de apilamiento por debajo, en y por encima del intervalo.
- El aviso de apilamiento no cambia ninguna dosis; lo comprueba la captura en
  Legacy y la prueba del motor en Next.
- Un techo sin declarar bloquea su paso; `0` declarado no limita.
- En dispositivo: las pruebas existentes de perfil, cálculo de prueba y
  registro de dosis pasan con el esquema de contenido 5.
  `ClinicalProfileLimitsDeviceTest` rechaza `max_iob` en una versión de
  esquema 2, donde no existe.

## Qué no demuestra

- No hay prueba instrumentada propia del bloque nuevo de Ajustes → Cálculo ni
  del paso «C1) Techo de IOB» en Bolo: están cubiertos por las pruebas JVM de
  sus textos y por las pruebas de dispositivo que recorren esas pantallas, no
  por una que los edite.
- No se ha hecho el recorrido manual: declarar el techo en un perfil real,
  confirmarlo y ver un bolo recortado.
- La repetición en sombra con los cálculos reales no se ha vuelto a ejecutar
  con este motor. En la ejecución anterior ningún cálculo quedó excluido por el
  techo, así que no se espera cambio, pero no está comprobado.
- Las reglas siguen sin aprobación clínica.

## Estado del teléfono

Antes de las pruebas el receptor Dexcom de Next se puso en su estado por
defecto y al terminar se volvió a habilitar (`dumpsys package` lo muestra en
`enabledComponents`). Entre ambos momentos Next no recibió lecturas. La pasada
se coordinó con las otras sesiones que usan el Pixel. Dexcom, Legacy y la app
del reloj no se tocaron.
