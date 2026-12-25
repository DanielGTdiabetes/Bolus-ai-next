# ADR 0116: copia automática diaria en un archivo elegido una vez

- Estado: **aceptado e implementado el 2026-12-25**
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («prepara para hacerlas todas», tras leer la lista de propuestas); Claude lo
  técnico
- Evidencia clínica requerida: ninguna
- Modifica: ADR 0070, que dejaba la copia solo a mano y «sin recordatorio de hacer copia». El formato del archivo, la
  copia a mano y la restauración no cambian

## Contexto

`bolus_ai` está parado y el teléfono guarda la única copia completa de los datos. La copia local (ADR 0070) solo se hace
si alguien se acuerda.

## Decisión

En Ajustes → Datos, bajo «Copia de seguridad», la tarjeta «Copia automática»:

- **Apagada por defecto.** «Elegir archivo y activar» abre el selector del sistema (`ACTION_CREATE_DOCUMENT`): un archivo
  del teléfono, de Google Drive o de otra app. Next guarda el permiso de lectura y escritura sobre ese único documento.
  No añade código de red, permiso de almacenamiento ni proveedor de contenido. Elegir ya activa y hace la primera copia:
  no hay nada más que rellenar, así que no hay «Guardar».
- **La tarjeta avisa** de que el archivo no va cifrado, de que quien pueda abrir ese sitio puede leerlo y de que un
  archivo guardado solo en el teléfono se pierde con él.
- **Una por día local**, en la primera ocasión: al abrir Next, tras guardar una lectura de Dexcom y con una alarma
  inexacta (`setAndAllowWhileIdle`, 00:10). Un hilo propio; el receptor de Dexcom solo la pone en cola, después de
  guardar la lectura y de los envíos que provoca. Un día distinto del de hoy nunca es «hoy», así que un reloj atrasado hace una copia nueva en lugar
  de esperar a que el reloj alcance la fecha anterior.
- **Se ve** «Última copia automática: fecha» y, si falla, la causa real y desde cuándo. «Estado» la lista como fuente y
  el aviso como notificación. Los fallos van también al registro técnico, solo con su código.
- **Aviso local** si pasan 3 días sin una copia buena, como mucho uno al día; abre Ajustes → Datos y se retira solo
  cuando hay copia o se apaga.

### Nunca una copia mala en lugar de una buena

En todo momento existe una copia entera y comprobada: la del archivo elegido o una privada.

1. Se escribe entera en un archivo privado provisional, se vuelve a leer con el lector estricto del ADR 0070 (hash por
   almacén, mismos almacenes y filas) y se compara su SHA-256. Solo entonces ocupa, de un paso, el lugar de la copia
   privada. Un almacén que no se puede leer para la copia y se dice cuál es; el archivo elegido no se toca.
2. Antes de escribir se **lee** el archivo elegido. Sin permiso, sin archivo o sin conexión, no se abre para escribir y
   lo que tenía sigue entero. Si ya es igual a la copia, no se reescribe.
3. Se sustituye su contenido, se vuelve a leer entero y se comparan longitud y SHA-256 (hasta tres lecturas, para un
   proveedor lento).
4. Solo entonces cuenta como buena, y solo después de anotarlo se borra la privada.

Si la escritura se corta, la privada sigue y va al archivo en la siguiente ocasión, aunque ese día no se pueda hacer otra.

**Por qué no dos archivos «A» y «B».** Alternar dos documentos exige elegir dos veces en el selector, y tras un corte la
persona tendría que averiguar cuál de los dos es el bueno. Los dos suelen estar además en el mismo proveedor: si Drive
está sin conexión, fallan juntos. La copia privada no depende de ningún proveedor.

**Un proveedor puede ir lento, sin conexión o no dejar truncar.** Cada llamada tiene un límite de 2 minutos; si no vuelve,
no se le llama otra vez mientras siga pendiente. Si no admite `wt` se escribe con `w` solo cuando la copia nueva no es más
corta que lo que había; si es más corta, se rechaza sin tocarlo. Una escritura que el proveedor termina tarde se reconoce
en la siguiente ocasión por su contenido. Mientras falla se reintenta a la hora, y cada vez con más espera hasta 6 horas,
para no subir el mismo archivo con cada lectura; «Reintentar ahora» no espera.

**Un archivo recién elegido que ya tiene otra copia de Next no se sobrescribe**: el selector deja tocar un archivo que ya
existe, y podría ser la copia del teléfono anterior. Se dice y se pide un archivo nuevo.

### Restaurar

- Se restaura desde el archivo con «Restaurar copia», sin cambios.
- Durante una restauración, o con una a medias tras cerrarse el proceso, no se copia nada. La restauración espera a que
  termine la copia en curso (90 s) o se rechaza con su causa.
- El archivo elegido y el estado son de este teléfono y **no entran en la copia**: el permiso no viaja. Tras restaurar
  queda apagada con «vuelve a elegir el archivo». Viven en `noBackupFilesDir/auto-backup`, fuera de la copia de Android.
- Un estado que no se puede leer se dice como error; nunca se toma por «apagada». Elegir archivo otra vez lo arregla.

Los plazos (un día, 3 días, 1 a 6 horas, 2 minutos) son constantes técnicas, no clínicas. No cambian el motor, los
registros ni los envíos.

## Límites

- La lectura de comprobación la contesta el proveedor. Con Google Drive puede salir de su caché en el teléfono: Next sabe
  que Drive tiene la copia entera, no que ya la haya subido. La tarjeta lo dice.
- Si el teléfono se pierde justo entre un corte de escritura y el reintento, el archivo elegido está a medias y la copia
  buena estaba en el teléfono.
- Lo anotado después de la última copia no está en ella: es diaria.
- Como en el ADR 0070, un almacén que escribe mientras se copia espera, y Android abandona esa espera a los pocos
  segundos. Por eso la ocasión normal es justo después de guardar una lectura, con minutos hasta la siguiente.
- La alarma retiene el proceso 10 s como mucho, para no retrasar una lectura. Si Android cierra Next a mitad, cuenta como
  intento fallido con esa causa y se repite.
- La alarma se pierde al reiniciar el teléfono; vuelve con la siguiente lectura o al abrir Next.
- iOS: las reglas y el orden de los pasos están en `shared/local-backup`; faltaría el adaptador de su selector de
  documentos.

## Pruebas

- `AutoBackupTest` (módulo compartido, destinos falsos): apagada por defecto, copia buena, una al día, corte, corte
  silencioso, proveedor lento, permiso perdido, almacén ilegible, restauración en curso o marcada, reloj atrasado, proceso
  cerrado a mitad, estado que no se guarda, archivo con otra copia, reintentos y aviso.
- `AutoBackupControlTest` (archivos y SQLite reales en un directorio temporal): lo anterior tras un reinicio, cambio de
  archivo, restauración del archivo automático con el restaurador existente, estado dañado y proveedor que no contesta.
- `AutoBackupTextTest` (textos, causas y «Estado») y `BackupRegistryCoverageTest`.
- `AutoBackupDeviceTest` (dispositivo, destino en memoria): tarjeta, copia, fallo, apagado, restauración y barrera. La
  instrumentación no puede construir el acceso a documentos reales.
- `verify.ps1`: receptor no exportado, alarma inexacta, sin red ni registro del contenido, reglas puras, un solo archivo
  con acceso al documento y barrera de instrumentación.
- Pendiente en el teléfono: Google Drive real, con y sin conexión.
