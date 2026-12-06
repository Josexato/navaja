# Control remoto TV

Maneja un Android TV o Google TV (Xiaomi TV Box, Mi Box, Mi TV Stick y otros) desde el teléfono, por la red Wi‑Fi.
Lo principal: **escribir en el televisor con el teclado del teléfono**, con dictado y portapapeles, en vez de ir
letra por letra con las flechas.

No pasa por internet ni por ningún servidor, no usa Google Home ni ADB, y no hay que instalar nada en el televisor:
habla con el servicio de control remoto que Android TV ya trae.

## Cómo se usa

1. En el inicio, abrir **Control remoto TV**. Navaja busca los televisores de la red; si el tuyo no aparece, se
   escribe su dirección IP (está en los ajustes del televisor, en Red o en Acerca de).
2. **Emparejar** (una sola vez): el televisor muestra un código de seis caracteres y se escribe en el teléfono.
3. Desde entonces Navaja recuerda el televisor y se conecta sola al abrir la pantalla.

Tres pestañas:

- **Control:** flechas y OK, Inicio, Atrás, Menú, encendido, volumen y silencio, reproducir, adelantar, retroceder,
  y accesos a YouTube, Netflix, Prime Video y Disney+.
- **Numérico:** del 0 al 9, Borrar y OK. Cada toque sale al instante.
- **Texto:** el teclado normal del teléfono. Dos formas:
  - *Al escribir:* cada letra llega al televisor mientras se escribe, con sus correcciones y borrados.
  - *Al enviar:* se escribe o se pega el texto completo y se manda con un botón.

## Cómo está armado

| Clase | Qué hace |
|---|---|
| `tv/core/Wire` | Lo mínimo de Protocol Buffers que el protocolo usa, escrito a mano (sin librería). |
| `tv/core/TvIdentity` | La llave y el certificado con que el teléfono se presenta al televisor. |
| `tv/core/TvPairing` | El emparejamiento con el código en pantalla (puerto 6467). |
| `tv/core/TvRemote` | La conexión de control (puerto 6466): teclas, texto, enlaces, y mantenerla viva. |
| `tv/core/TvText` | Traduce cada cambio de la caja de texto a «borrar tantos» y «agregar esto». |
| `tv/core/TvDevice` | Un televisor conocido. |
| `tv/TvDiscovery` | Busca televisores en la red (mDNS, servicio `_androidtvremote2._tcp`). |
| `tv/TvStore` | Guarda la identidad cifrada y la lista de televisores. |
| `tv/TvActivity` | La pantalla. |

Todo `tv/core` es Java sin Android: se prueba en una PC.

Decisiones que el código sostiene:

- **El teléfono sabe con qué televisor habla.** El televisor no tiene un certificado emitido por nadie, así que no se
  lo puede comprobar como a un sitio web. Al emparejar, el código de la pantalla prueba que es ese televisor (se
  calcula con su certificado y el del teléfono). Después se recuerda la huella de su certificado y no se acepta otro.
- **La identidad del teléfono se guarda cifrada** con una llave del Keystore de Android y no va a los respaldos.
- **Lo que se escribe no se guarda:** ni en el almacenamiento, ni en el estado de la pantalla, ni en los registros.
- **Al salir de la pantalla se corta la conexión.** No queda nada abierto en segundo plano.
- **Si se cae el Wi‑Fi, reintenta sola** (seis veces, cada vez con más espera) sin pedir el código de nuevo.
- **Sin librerías nuevas:** el protocolo se escribió en Java siguiendo la implementación de referencia en Python
  [`tronikos/androidtvremote2`](https://github.com/tronikos/androidtvremote2) (Apache 2.0). No se copió su código.

## Cómo se probó

- `TvRemoteTest`: 14 pruebas contra un televisor simulado (`FakeTv`) que habla TLS de verdad en la misma máquina:
  emparejar con el código, código mal escrito, teléfono sin emparejar, teclas y números, escribir letra por letra
  con ñ, tildes y emojis, la autocorrección, pegar una dirección entera, mantener la conexión, perderla y
  reconectar sin volver a emparejar, y rechazar un certificado distinto.
- La tarjeta del inicio, en un navegador.

**Sin probar: nada de esto corrió contra un televisor real.** El televisor simulado se escribió leyendo la misma
referencia que el control, así que un error de lectura del protocolo estaría en los dos lados y las pruebas no lo
verían. Lo primero es probarlo en un Xiaomi TV Box.

## Lo que hay que mirar en el televisor real

- **Que empareje y conecte.** Es lo menos seguro: depende de que el televisor acepte el certificado que arma Navaja.
- **Escribir «al escribir»:** si las letras se duplican o el texto se reemplaza entero en vez de agregarse, el
  televisor interpreta el mensaje de otra forma que la supuesta y hay que ajustarlo.
- **Borrar:** se manda una tecla de borrar por carácter. Se supone que el cursor del televisor está al final.
- **Tildes y ñ:** dependen de que la app del televisor acepte texto por esta vía.
- **Apps con teclado propio** (algunas de video): pueden no recibir texto. La pantalla lo avisa cuando el televisor no
  informó de ningún cuadro de texto.
- **El botón Buscar** manda la tecla de búsqueda de Android; en muchos televisores abre el asistente.
- **Los accesos a apps** usan enlaces conocidos de cada una; no se comprobó ninguno.
- **Encender un televisor apagado del todo** no se puede: sin red no escucha. Sí sirve para sacarlo del reposo.

## Lo que falta

- Dejar apretada una flecha o el volumen para repetir.
- Elegir qué accesos a apps mostrar.
- Avisar si el televisor está apagado o encendido.
