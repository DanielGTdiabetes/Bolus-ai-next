# ADR 0118: caducidad de la insulina abierta, el glucagón y las tiras de cetonas

- Estado: **aceptado e implementado el 2026-12-25** (pruebas JVM; las de dispositivo, escritas y compiladas, sin
  ejecutar en el Pixel)
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («prepara para hacerlas todas»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Es inventario: no calcula, no aconseja y ningún cálculo lo lee
- Fuente de Legacy: ninguna. `bolus_ai` solo cuenta agujas y sensores (ADR 0052)
- Amplía: ADR 0052 (Suministros). Relacionado: ADR 0034 (formularios), 0051, 0061 y 0086 (avisos locales con alarma
  inexacta), 0065 (Estado), 0070 (copia local)

## Contexto

Suministros solo decía cuántas agujas y sensores quedan. La insulina abierta dura un número de días y el glucagón y las
tiras de cetonas, que casi nunca se usan, caducan sin que nadie los mire. El propietario usa plumas: dos rápidas
recargables que se turnan, cada una con su cartucho, y una basal.

## Decisión

### 1. Qué se anota

| Artículo | Campos |
|---|---|
| Insulina rápida, dos plumas | nombre, abierta el, dura (días), avisar días antes |
| Insulina basal, una pluma | abierta el, dura (días), avisar días antes |
| Glucagón y tiras de cetonas | caduca el, cantidad (opcional), avisar días antes |

Todo lo escribe la persona y todo puede quedar en blanco. Sin fecha, «Sin anotar»; abierta sin duración, «Sin
duración»: nunca una fecha supuesta. Una fecha que no está en el calendario (31/02) se rechaza con su causa.

- Caduca «dura» días después del de apertura: abierta el 1 con 28 días, el 29. Ese día dice «Caduca hoy» y desde el
  siguiente «Caducó el dd/mm».
- La cantidad sigue la regla del recuento (entero, en blanco es no dicha), pero no se descuenta sola ni tiene umbral.
- «Nueva, abierta hoy» guarda ese artículo con la fecha de hoy y lo demás como está en sus campos, con un toque. El
  resto del formulario sigue escrito y sin guardar. Lo que no está en ese artículo lo guarda el único «Guardar».

### 2. Duraciones de los prospectos

Dos botones rellenan «Dura (días)» y nada más; ninguno se aplica solo. Con cualquier otra insulina se escribe.

- NovoRapid Penfill, 28 días por debajo de 30 °C («up to 4 weeks»):
  <https://www.medicines.org.uk/emc/product/4779/pil>.
- Toujeo, 42 días por debajo de 30 °C («máximo de 6 semanas», §6.3):
  <https://www.ema.europa.eu/es/documents/product-information/toujeo-epar-product-information_es.pdf>.

Consultados el 2026-12-25. Next no conoce la temperatura: el botón la dice y la persona decide.

### 3. Aviso

- «Avisar días antes» en blanco: solo el mismo día. Con un número, una vez al día desde esos días antes hasta el día en
  que caduca.
- Una caducidad no pasa en silencio: si ese día quedó sin aviso (móvil apagado o reiniciado, notificaciones
  desactivadas), la siguiente comprobación a partir de las 9:00 da uno solo tardío, con «caducó el dd/mm». Después, nada
  más para esa fecha. Solo si la fecha se anotó antes del día en que caduca (en la zona actual del móvil); una fecha que
  se escribe ya caducada solo se ve en pantalla. Cambiar el nombre o los días de aviso no cuenta como volver a anotarla;
  anotar una nueva antes del aviso tardío lo anula.
- Hacia las 9:00 de la hora local. Es una hora técnica, la de la comprobación diaria de suministros de `bolus_ai`.
- El aviso de agujas solo se comprueba al anotar una dosis, así que este lleva su propia alarma inexacta
  (`SupplyExpiryReceiver`, no exportado y sin filtros) y se comprueba también al abrir Next y tras guardar en
  Suministros. Sin permisos nuevos.
- También con cada lectura de Dexcom, en su propio hilo, porque la alarma se pierde al reiniciar. El proceso recuerda
  hasta cuándo no puede tocar nada y no abre la base de datos antes; la primera lectura tras arrancar sí la abre.
- Se registra antes de mostrarse: uno por artículo y día aunque el proceso muera a mitad. Con las notificaciones
  o su canal desactivados no se registra, y sale cuando se vuelven a permitir: con la siguiente lectura, al abrir Next
  o, como tarde, con la comprobación diaria que queda puesta mientras espera.
- El texto dice el artículo y sus fechas («Insulina rápida «Azul», abierta el 01/12/2026, caduca el 29/12/2026»). No
  nombra dosis ni dice si seguir usándola. Al tocarlo abre Suministros. Anotar una nueva retira el de la anterior.

### 4. Fechas

Son días del calendario local (`AAAA-MM-DD`), no instantes: ni un viaje ni el cambio de hora mueven una fecha. «Hoy» y
las 9:00 salen de un reloj y una zona inyectados. Una alarma puesta en otra zona vuelve a mirar al saltar: si allí aún
no es el día, se pone para las 9:00 de allí; si ya se avisó ese día, no se repite. Un día de apertura posterior a hoy se
rechaza, salvo el ya guardado, que un viaje hacia el oeste puede dejar un día por delante.

### 5. Datos

`supplies.db` v2 añade la tabla `supply_expiry_events`, de solo anexado como la primera: declaraciones completas por
artículo y avisos por día. La migración desde v1 solo crea la tabla nueva; la de agujas y sensores, sus filas y sus
reglas quedan igual. Un «Guardar» escribe recuentos y fechas en una transacción, todo o nada. La copia local incluye la
tabla y restaura también copias de la v1. Estado enseña el aviso, su canal y su próxima comprobación.

Una insulina caducada no bloquea ni cambia Bolo: `verify.ps1` comprueba que solo Suministros, sus avisos y Estado leen
estas fechas.

### 6. iOS

Las reglas y el cálculo de días están en `shared/supplies`, sin dependencias de plataforma. Un cliente iOS programaría
los avisos con `UNCalendarNotificationTrigger`, que sobrevive al reinicio.

## Límites

- La alarma se pierde al reiniciar el móvil. Sin lecturas de Dexcom ni abrir Next, el aviso espera hasta que ocurra una
  de las dos cosas.
- Corregir la fecha y abrir una nueva son la misma anotación; el registro conserva las anteriores sin mostrarlas.

## Pruebas

`SupplyExpiryTest` (calendario, 29 de febrero, fin de mes y de año, ventana del aviso, aviso tardío único, una vez al día, todo o nada),
`SupplyExpiryAppTest` (formulario, textos, cambio de hora, cambio de zona, entrega, notificaciones
desactivadas y permitidas de nuevo, insulina sustituida, cuándo una lectura no abre la base de datos), `LocalBackupStoresTest` (copia,
restauración y migración de v1 sobre SQLite real). De dispositivo: `SqliteSupplyStoreDeviceTest` y
`SupplyExpiryDeviceTest`.
