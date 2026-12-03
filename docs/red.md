# Red y protocolo

El servidor (`servidor.clj`) corre sobre http-kit (por defecto en `127.0.0.1:8082`) y expone estas rutas:

- `/` y recursos estáticos desde `public/`.
- `GET /health`: responde `ok` en texto plano.
- `GET /ws`: actualiza a WebSocket (devuelve 426 si no es una petición WebSocket). Cualquier otra ruta devuelve 404.

En el navegador, `conexion/websocket-url` construye `/ws` a partir del origen de la página (o del parámetro de consulta `server`). Para comandos de ejecución y contexto general, ver [Desarrollo](desarrollo.md) y [Arquitectura](arquitectura.md).

## Sala única e identidad

El servidor mantiene una sola sala compartida controlada por un agente de la sala (`sala.clj`), que serializa ingresos, entradas, ticks y salidas. Al abrirse una conexión en `/ws`, `servidor.clj` crea un token privado (`Object`) para ese canal, envía `{:type :ready}` y encola el ingreso en la sala.

La sala admite hasta 4 jugadores con los colores `:cyan`, `:crimson`, `:amber` y `:green`. Al aceptar una conexión, asigna un color libre y un identificador monótono `:player-N` (el cliente nunca elige su ID ni envía tokens), y responde con `{:type :identity :player-id :player-N :color ...}`. Una quinta conexión recibe `{:type :room-full}` sin modificar la sala.

## Mensajes EDN

Los mensajes por WebSocket viajan como un único valor EDN validado por `mensajes.cljc` (sin evaluación de código); el esquema de las instantáneas se valida en `esquema.cljc`.

| Dirección | Mensaje | Uso |
| --- | --- | --- |
| Cliente a servidor | `{:type :ping}` | Comprobación EDN de la conexión |
| Cliente a servidor | `{:type :input ...}` | Controles del jugador |
| Servidor a cliente | `{:type :ready}` / `{:type :pong}` | Canal listo y respuesta a `:ping` |
| Servidor a cliente | `{:type :identity :player-id ... :color ...}` | Identidad asignada por el servidor |
| Servidor a cliente | `{:type :snapshot :tick n :world ...}` | Instantánea autoritativa del mundo |
| Servidor a cliente | `{:type :room-full}` | Rechazo cuando la sala ya tiene 4 jugadores |
| Servidor a cliente | `{:type :error :code ...}` | Error (`:invalid-edn`, `:invalid-message`, `:unsupported-type`, `:connection-timeout`) |

La entrada del cliente tiene exactamente esta forma:

`{:type :input :horizontal -1|0|1 :jump? boolean :drop? boolean :attack? boolean :dash? boolean :antiknockback? boolean :recover? boolean :grenade? boolean :nova? boolean}`

Al recibir `:input`, el servidor identifica al jugador usando el token privado del canal y fusiona la dirección más reciente con las acciones puntuales pendientes hasta que las consume el siguiente tick.

## Ticks autoritativos e instantáneas

`reloj.clj` programa ticks cada 25 ms (40 Hz; `sala/tick-seconds` es `0.025`). Solo permite un tick pendiente en el agente de la sala: si hay sobrecarga, descarta pulsos extra en vez de acumular retraso. Cada tick ejecuta `partida/step` (ver [Partidas](partidas.md)), incrementa `:tick` y produce una instantánea con el mundo público (`:blast-bounds`, `:platforms`, `:players`, `:projectiles`, `:next-event-id` y `:match`).

La difusión usa `difusion.clj` con una cola de un solo elemento: si llega una instantánea nueva antes de enviar la anterior, la reemplaza. Así el envío a conexiones lentas no bloquea la simulación.

En el cliente, `conexion.cljs` valida cada instantánea con `mensajes/server-message?` y solo la acepta si llega por el socket abierto y admitido, incluye el `:player-id` propio en `:players` y trae un `:tick` estrictamente mayor que el último aceptado. El cliente dibuja esa instantánea directamente en el Canvas, sin predicción ni interpolación local.

## Latido, desconexión y modo local

`latido.clj` vigila las conexiones cada 5 s mediante tramas de control Ping/Pong de WebSocket con un desafío único y un plazo de 15 s medido con reloj monótono para recibir el pong correspondiente. Si el límite vence, el servidor envía `{:type :error :code :connection-timeout}` y retira la conexión.

Tanto el cierre del socket como la expiración encolan una única salida (`:leave`) en el agente de la sala, eliminando al jugador y su entrada pendiente; su color queda libre, pero los IDs nuevos siguen creciendo. El cliente no reconecta automáticamente: tras una desconexión, `:room-full` o `:connection-timeout`, limpia el estado de red, restaura el mundo local guardado y permite seguir jugando en modo local.
