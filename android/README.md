# Cliente Android

App Android de Bolus AI Next (`org.bolusai.next`, Android 8.0 o posterior).

Para compilarla, instalarla y configurarla, sigue la
[guía de instalación](../docs/INSTALACION.md).

## Módulos

- `app/`: la app. La interfaz está en `ui/`, los casos de uso en `application/` y cada
  almacén o integración en su propio paquete. El cálculo vive fuera, en
  `shared/bolus-engine`.
- `sender-fixture/`: app sintética que solo usan las pruebas de identidad del emisor. No se
  distribuye ni usa datos reales.

## Permisos

El [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml) explica cada permiso, receptor
y servicio con el ADR que lo decidió. `scripts/verify.ps1` falla si aparece uno nuevo sin
decidir.

## Pruebas

```powershell
.\scripts\verify.ps1
```

Compila, pasa las pruebas JVM y lint, y comprueba las reglas de arquitectura sin usar un
móvil. Con un único dispositivo conectado (API 34 o superior):

```powershell
.\scripts\verify.ps1 -DeviceTests
```

Instala o actualiza Next y dos APK de prueba, que retira al terminar. Úsalo en un
dispositivo de pruebas o con una copia de los datos.
