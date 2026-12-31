# Instalar Bolus AI Next desde cero

Guía para una persona, o para un agente como Claude Code o Codex, que recibe este
repositorio y quiere tener la app funcionando en su propio móvil Android.

> [!CAUTION]
> **Solo con fines didácticos y de estudio.** No es un producto sanitario ni consejo médico, y
> no debe usarse para decidir un tratamiento. Se ofrece sin garantía: quien siga esta guía lo
> hace por su cuenta y riesgo, y el autor y quienes colaboran no se hacen responsables de los
> daños que cause su uso. El texto completo está en el [README](../README.md).

Lee también la advertencia del README sobre Dexcom: la glucosa
automática depende de una app Dexcom G7 modificada que este proyecto no incluye ni
explica cómo obtener. Sin ella, la app funciona escribiendo la glucosa a mano.

## Reglas para agentes

1. Lee [`AGENTS.md`](../AGENTS.md) antes de cambiar código. Sus decisiones fechadas
   son del autor y explican por qué el código es como es.
2. **No inventes ni copies valores clínicos.** Ratio, sensibilidad, objetivo, duración
   de la insulina, límites y dosis de basal los da la persona que va a usar la app,
   con su equipo médico. Los que aparecen en `docs/`, en las pruebas o en `AGENTS.md`
   son del autor o sintéticos: no sirven de ejemplo.
3. Si falta un dato, la app bloquea ese cálculo. Es lo esperado: pide el dato, no
   quites el bloqueo ni pongas `0`.
4. No desactives comprobaciones de `scripts/verify.ps1` para que pase.
5. No ayudes a modificar la app de Dexcom a partir de este repositorio: queda fuera
   de su alcance.
6. Antes de instalarla, explica a la persona el aviso de arriba. No le presentes la app como
   apta para tratarse.
7. No guardes en el repositorio claves, datos de salud ni copias de seguridad de la app.

## 1. Requisitos

| Qué | Versión | Para qué |
|---|---|---|
| Git | cualquiera reciente | descargar el código |
| JDK | 21 | compilar |
| Android SDK | Platform 36 y Build Tools 36 | compilar |
| `adb` (Platform Tools) | cualquiera reciente | instalar en el móvil |
| PowerShell | 7 | solo para `scripts/verify.ps1` |
| Python | 3.13, la versión de CI | solo para `scripts/verify.ps1` |
| Móvil Android | 8.0 (API 26) o posterior | usar la app |

- La recepción local de Dexcom necesita Android 9 o posterior y la báscula Bluetooth,
  Android 12. El autor solo la prueba en un Pixel 10 Pro Fold.
- Gradle no se instala aparte: lo descarga `gradlew`. La primera compilación necesita
  Internet.
- No hay versión para iPhone.
- `ANDROID_HOME` debe apuntar al SDK. `verify.ps1` usa `%LOCALAPPDATA%\Android\Sdk` si
  la variable no existe; `gradlew` a solas, no.

## 2. Compilar

```powershell
git clone https://github.com/DanielGTdiabetes/Bolus-ai-next.git
Set-Location Bolus-ai-next
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :android:app:assembleDebug
```

En Linux o macOS, con `ANDROID_HOME` definido:

```bash
./gradlew :android:app:assembleDebug
```

El resultado queda en `android/app/build/outputs/apk/debug/app-debug.apk`.

Para comprobar además todas las pruebas, como hace CI (Windows):

```powershell
.\scripts\verify.ps1
```

Descarga de GitHub la app anterior del autor para repetir unos casos de referencia. Sin
conexión, añade `-SkipLegacyVectors`.

## 3. Instalar en el móvil

1. Activa en el móvil las opciones de desarrollador y la depuración USB, conéctalo y
   acepta el aviso del móvil.
2. Comprueba que `adb devices` lo lista como `device`.
3. Instala:

```powershell
adb install -r .\android\app\build\outputs\apk\debug\app-debug.apk
```

- **Conserva la clave de firma.** El APK de depuración se firma con el
  `debug.keystore` del ordenador que lo compila. Desde otro ordenador, Android rechaza
  la actualización y habría que desinstalar, lo que borra todos los datos de la app.
- Si Android rechaza la actualización, no desinstales sin hacer antes una copia en
  Ajustes → Datos.
- `verify.ps1 -DeviceTests` instala y prueba en el móvil conectado. No lo ejecutes en un
  móvil que ya uses a diario sin una copia de los datos.

## 4. Primera configuración

La app empieza vacía. En **Más → Ajustes → Cálculo**, cada persona escribe sus datos y
pulsa «Guardar»:

| Tarjeta | Qué pide | Si falta |
|---|---|---|
| Insulina rápida que uso | Fiasp o NovoRapid | se anota Fiasp |
| General | unidad de glucosa y zona horaria | los ajustes no se usan |
| Franjas horarias | ratio de hidratos, sensibilidad (ISF) y objetivo, para las 24 horas | los ajustes no se usan |
| Límites del cálculo | paso de redondeo, bolo máximo y corrección máxima | se bloquea el paso que lo necesita |
| Acción de la insulina | curva, duración (DIA) y pico | no se calcula la insulina activa |
| Techo de IOB e intervalo entre bolos | `0` significa sin límite | un techo vacío bloquea |
| Fibra y grasa/proteína (Warsaw) | factores, umbrales y estrategia; factor `0` desactiva la regla | se bloquea la comida que la necesita |

Lo demás de esa pantalla (bolo dual, espera antes de comer, Autosens, redondeo según la
flecha, curva de absorción y ajuste de la basal) es opcional y empieza apagado o vacío.

**Revisa las cifras que la app propone.** Al activar algunas opciones, el formulario
rellena valores que eligió el autor para él, y varias reglas llevan cifras suyas fijas en
el código:

- límites de Autosens, umbrales del bolo dual automático, esperas con Fiasp y NovoRapid,
  cambio máximo por la flecha y pico de NovoRapid;
- la sugerencia de basal, de 2 U en 2 U y pensada para Toujeo;
- la pregunta por un bolo de más de 12 U y el recordatorio de comidas desde 15 g;
- los hidratos, que se dan por absorbidos en 4 horas.

La app solo conoce Fiasp y NovoRapid como insulinas rápidas. Otra insulina exige cambiar
código y pruebas, no solo un nombre.

Prueba después un cálculo en **Bolo** con la glucosa escrita a mano, que vale 10 minutos,
y compáralo con el que haces habitualmente. Las reglas son candidatas sin validación
clínica.

## 5. Glucosa automática de Dexcom

Este paso solo sirve si el móvil ya tiene una app Dexcom G7 compatible. **El código
publicado solo acepta la instalación del autor.** Antes de leer un mensaje, Next exige que
las apps con el permiso de Dexcom sean exactamente estas:

| App | Qué se comprueba |
|---|---|
| `com.dexcom.g7` | versión exacta y firma |
| `org.bolusai.companion` | firma; es la app anterior del autor |
| `com.wtachtsugar` | firma; es la app del reloj del autor |
| `org.bolusai.next` | que sea la propia Next |

Si falta una, sobra otra o cambia una firma, Next rechaza las lecturas y guarda el
bloqueo aunque después todo vuelva a su sitio.

### Adaptarlo a otra instalación

Es un cambio de código de seguridad: decide de qué app se fía Next para la glucosa.
Quien lo haga debe saber de dónde sale cada app que añade a la lista.

1. Lee la política completa en el
   [ADR 0023](adr/0023-dexcom-existing-transport-trust.md).
2. Cambia a la vez, con los mismos valores:
   - la lista y `POLICY_VERSION` en
     [`DexcomPermissionSetPolicy.kt`](../android/app/src/main/java/org/bolusai/next/glucose/dexcom/DexcomPermissionSetPolicy.kt);
     la versión anterior pasa a `PREVIOUS_POLICY_VERSIONS`;
   - la tabla de valores del ADR 0023;
   - la comprobación «ADR 0023, I-5 (a)» de `scripts/verify.ps1`;
   - las pruebas `DexcomPermission*`.
3. Mantén la firma exacta de cada app. No sustituyas la comparación por «aceptar
   cualquiera»: otra app podría enviar una glucosa falsa al cálculo.
4. Compila, pasa `verify.ps1` e instala.

### Activar la recepción

El receptor viene desactivado. Con la app instalada:

```powershell
adb shell pm grant org.bolusai.next com.dexcom.cgm.EXTERNAL_PERMISSION
```

```powershell
adb shell run-as org.bolusai.next pm enable --user 0 org.bolusai.next/.glucose.dexcom.DexcomG7Receiver
```

**Más → Diagnóstico** dice si el receptor está activo y, si algo lo bloquea, la causa.
Compara varias lecturas con la app de Dexcom antes de usarlas en Bolo.

## 6. Conexiones opcionales

Todas empiezan apagadas. Cada persona usa sus cuentas y escribe sus claves en la app,
nunca en el código.

| Conexión | Dónde | Qué necesita |
|---|---|---|
| Avisos de glucosa | Ajustes → Avisos | permiso de notificaciones y glucosa automática |
| Nightscout | Ajustes → Nightscout | dirección y API secret |
| Anotar en Dexcom | Ajustes → Dexcom | una app Dexcom que admita esas notas |
| Fotos del plato | Ajustes → IA / Visión | clave de Anthropic u OpenAI, o un servidor compatible en la red local; la foto se envía a ese servicio |
| MyFitnessPal | Más → MyFitnessPal | iniciar sesión en la propia pantalla |
| Copia automática | Ajustes → Datos | elegir un archivo; no va cifrado |

Al encender los envíos a Dexcom o Nightscout, comprueba que ninguna otra app anota las
mismas dosis: quedarían repetidas.

## 7. Comprobación final

- [ ] Ajustes → Cálculo dice «Guardado · en uso para el cálculo».
- [ ] Un bolo de prueba coincide con el cálculo hecho a mano con esos mismos datos.
- [ ] Más → Estado del sistema no muestra fallos inesperados.
- [ ] Con glucosa automática: valor, hora y flecha coinciden con la app de Dexcom.
- [ ] Hay una copia de seguridad hecha en Ajustes → Datos.
