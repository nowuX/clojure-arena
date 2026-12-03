# Arquitectura

ClojureScript maneja los eventos del navegador y la presentación; Clojure ejecuta el servidor
http-kit, el agente de la sala, el planificador de simulación, el trabajador de publicación y el
planificador de latidos. Los módulos `.cljc` comparten funciones puras sobre valores inmutables.
Consulta [Red](red.md), [Simulación](simulacion.md), [Combate](combate.md)
y [Partidas](partidas.md) para el detalle.

## Vista general

```mermaid
flowchart LR
    Build["shadow-cljs: compilar recursos"] --> HTTP["Ring / http-kit: estáticos y /health"]
    HTTP --> Browser["Navegador: Canvas / DOM / RAF"]
    Browser <-->|"WebSocket /ws"| Room["Agente de la sala"]
    Tick["Planificador cada 25 ms"] --> Room
    Shared["Núcleo puro .cljc"] -.-> Browser
    Shared -.-> Room
```

`shadow-cljs` compila el cliente en recursos estáticos que Ring y http-kit sirven junto con
`/health` y `/ws`. En modo compartido, toda la partida corre en un único agente de la sala que
avanza cada 25 ms con el núcleo puro `.cljc`. El navegador comparte esos módulos para validar
mensajes y simular en local; en modo compartido no simula física y se limita a enviar entradas,
validar instantáneas y dibujar cada cuadro.

## Entrada, concurrencia y conexión

```mermaid
flowchart LR
    Events["Eventos: A D W S / Shift Q E R F / clic principal / blur"] --> Transport["Transporte: EDN exacto, sin ID"]
    Transport --> Socket["Límite del socket: adjunta token privado"]
    Socket -->|"join / input"| Agent["Agente de la sala (send)"]
    Ticker["Planificador cada 25 ms: a lo sumo un tick pendiente"] -->|"tick confiable"| Agent
    Heartbeat["Latido: ping cada 5 s, pong coincidente, límite 15 s"] -->|"al expirar"| Retire["Retiro idempotente del socket"]
    Close["Cierre del socket"] --> Retire
    Retire -->|"quita canal y encola leave"| Agent
```

Un único agente de la sala posee todos los registros de jugador como mapas inmutables (no agentes
separados) y serializa `join`, `input`, `tick` y `leave` con `send`. Solo el servidor asigna
identidad desde un token privado que nunca viaja en EDN; los ID monótonos son independientes de los
colores y ni cookies ni pestañas reanudan identidades retiradas. Si la sala aún tiene un tick
pendiente, el planificador descarta el pulso en lugar de acumular ticks de recuperación. La membresía, las entradas y los
cuerpos cambian en la misma transición. En paralelo, el latido vigila con reloj monótono (ping cada 5 s,
límite 15 s) y el retiro idempotente quita el canal y encola `leave` una sola vez. Al apagar,
`servidor/stop!` detiene planificadores y publicación, cierra canales HTTP y espera la limpieza.

## Un tick de la sala

```mermaid
flowchart LR
    Agent["Agente de la sala"] --> Match["partida/step: despacho de fase"]
    Match -->|"en curso"| Game["mundo/step: contendientes elegibles (dt 0.025)"]
    Game --> Capture["Captura puntuaciones, reloj y resultado"]
    Capture --> Envelope["Sobre confirmado: :room y :effects"]
    Match -->|"espera / cuenta regresiva / pausa entre partidas"| Envelope
```

Cada tick confiable llama a `partida/step` con `dt` de `0.025` s: en espera no corre física; al
expirar la cuenta regresiva inicia la partida con los miembros actuales, y al terminar la pausa
entre partidas los reinicia sin crear otro planificador ni ID nuevos. Solo en curso corre `mundo/step`; cualquier fase termina en el sobre
confirmado `{:room ... :effects [...]}`. Consulta [Simulación](simulacion.md), [Combate](combate.md) y
[Partidas](partidas.md) para las reglas; en resumen, un tick en curso sigue seis pasos:

1. Avanza una vez a cada contendiente conectado sin abandono con su intención o entrada neutra; los jugadores en reaparición descuentan su temporizador, los eliminados quedan quietos, los observadores nunca entran y el bloqueo inicial ignora movimiento y acciones voluntarias hasta aterrizar con apoyo.
2. Descuenta protección y enfriamientos, resuelve Q y E antes de moverse, elige a lo sumo una acción ofensiva con `combate/select-offensive-action` (`:nova > :grenade > :melee`), ejecuta la locomoción (bajar, saltar o Dash) y evalúa colisiones y agarre de bordes en su trayectoria.
3. Resuelve primero las caídas fuera de límites de círculo completo (consumiendo una vida antes del combate), barre las granadas preexistentes con `granadas/sweep-projectiles` para detectar detonaciones y genera las recién lanzadas con `:next-event-id` monótono.
4. Reúne golpes cuerpo a cuerpo y explosiones radiales (granadas y Nova) y los resuelve juntos sobre esa misma instantánea con `combate/resolve-hits`, aplicando daño, impulsos evaluados con el porcentaje final, atribución del último golpe y carga de Nova.
5. Atribuye las caídas fuera de límites (`:eliminations` y carga de Nova o `:self-falls`), captura puntuaciones, reloj y `:simulation-tick`, comprueba el fin (último contendiente antes que límite de tiempo) y fija el resultado una sola vez, limpiando proyectiles al terminar la partida.
6. Confirma el mundo, incrementa el tick de la sala, consume las acciones puntuales conservando la dirección horizontal y captura la instantánea para los miembros actuales.

## Publicación y vista en el navegador

```mermaid
flowchart TD
    Envelope["Sobre confirmado"] --> Watch["Watch: efectos capturados"]
    Watch --> Identity["Identidad o sala llena (un token)"]
    Watch --> Queue["Cola acotada: última instantánea"]
    Queue --> Worker["Trabajador de publicación: codifica una vez"]
    Identity --> Session["Navegador: admite la sesión o cierra si la sala está llena"]
    Session -.->|"habilita recepción"| Validate["Navegador: valida socket, mundo exacto, ID y tick mayor"]
    Worker -->|"destinatarios capturados"| Validate
    Validate --> Visible["Mundo visible"]
    Offline["offline-world local (ticks de 25 ms)"] -->|"sin conexión o al desconectar"| Visible
    Visible --> Frame["Un mundo por RAF: Canvas y panel"]
```

Un watch lee el sobre confirmado y entrega los efectos capturados sin volver a leer la sala:
identidad o sala llena van a un token, y las instantáneas pasan por una cola acotada de un elemento
que reemplaza la pendiente más antigua fuera de la física. El trabajador de publicación codifica
cada instantánea una vez para los destinatarios capturados. Una sesión admitida con socket abierto suspende la física local; el cliente valida socket actual,
esquema exacto, ID propio y tick estrictamente mayor, y dibuja Canvas y panel con un solo mundo por RAF sin
interpolación ni predicción. Sin conexión corre un `offline-world` local (cuadros acotados a 100 ms,
ticks de 25 ms) que se restaura al desconectar en lugar de un mundo de red.

## Jugadores y panel

Una caída fuera de límites cuesta una vida; si aún quedan vidas, activa 3 s de reaparición y
devuelve al jugador a su punto guardado (mismo ID y color) con 2 s de protección y su anillo en el
Canvas. Si llega a cero vidas queda eliminado y nunca reaparece; las admisiones nuevas inician en
espera con cero vidas. El panel reutiliza filas
por ID exacto y solo reescribe cuando cambian los valores, mientras el Canvas redibuja en cada RAF
sobre 800 × 480. `cliente/init` registra manejadores de eventos, bucle RAF y transporte;
`cliente/stop!` detiene el transporte y limpia manejadores, cachés y bucle, y ninguna caché modifica el mundo inmutable.

## Módulos

| Módulo | Responsabilidad | Funciones clave |
| --- | --- | --- |
| `mundo.cljc` (puro) | Física de jugadores, habilidades, Dash, reaparición y paso del mundo | `mundo/make-player`, `mundo/step`, `mundo/step-player`, `mundo/resolve-ring-out` |
| `colisiones.cljc` (puro) | Colisiones en trayectoria contra plataformas sólidas y semisólidas | `colisiones/collide-platforms-with-segments`, `colisiones/collide-platforms`, `colisiones/grounded?` |
| `bordes.cljc` (puro) | Agarre y estado en esquinas superiores de `:main` | `bordes/sweep-capture`, `bordes/hanging?`, `bordes/clear-ledge-state` |
| `combate.cljc` (puro) | Prioridad ofensiva y resolución multifuente de daño, impulsos y carga de Nova | `combate/select-offensive-action`, `combate/pending-melee-events`, `combate/radial-blast-event`, `combate/resolve-hits` |
| `granadas.cljc` (puro) | Creación, barrido en trayectoria, detonación y limpieza de granadas | `granadas/make-grenade`, `granadas/sweep-projectiles`, `granadas/remove-for-owner` |
| `partida.cljc` (puro) | Fases de partida, contendientes, puntuaciones, resultados y reinicios | `partida/add-player`, `partida/remove-player`, `partida/step`, `partida/result-for` |
| `mensajes.cljc` (puro) | Contrato de mensajes: decodificación EDN segura y fusión de entradas | `mensajes/read-client-message`, `mensajes/merge-pending-input`, `mensajes/server-message?` |
| `esquema.cljc` (puro) | Validación del esquema de las instantáneas del mundo | `esquema/snapshot-message?` |
| `sala.clj` | Agente de la sala, transiciones `join`/`input`/`tick`/`leave` y efectos confirmados | `sala/make-room`, `sala/apply-room-message`, `sala/enqueue-room-message!` |
| `reloj.clj` | Planificador cada 25 ms con a lo sumo un tick pendiente | `reloj/make-driver`, `reloj/start!`, `reloj/stop!` |
| `difusion.clj` | Cola acotada de una instantánea y trabajador de publicación dedicado | `difusion/start!`, `difusion/publish!`, `difusion/stop!` |
| `latido.clj` | Pings de control cada 5 s, validación de pong y límite de 15 s con reloj monótono | `latido/make-driver`, `latido/start!`, `latido/stop!` |
| `servidor.clj` | Servidor Ring/http-kit, ciclo WebSocket, difusión y apagado coordinado | `servidor/start!`, `servidor/stop!`, `servidor/broadcast-world!` |
| `conexion.cljs` | Sesión WebSocket del cliente, envío de entradas y validación de mensajes | `conexion/start!`, `conexion/stop!`, `conexion/send-input!` |
| `cliente.cljs` | Ciclo de vida, modo local `offline-world` y bucle RAF | `cliente/init`, `cliente/stop!`, `cliente/frame`, `cliente/advance-world!` |
| `controles.cljs` | Manejadores de eventos de teclado y puntero, y acciones pendientes | `controles/handle-key-down!`, `controles/read-inputs`, `controles/consume-inputs!` |
| `dibujo.cljs` | Dibujo del mundo en el Canvas | `dibujo/draw-world`, `dibujo/draw-player` |
| `imagenes.cljs` | Carga opcional de sprites de luchadores, fondo, plataformas y granadas; si no cargan, se dibujan figuras simples | `imagenes/draw-fighter-sprite!`, `imagenes/draw-platform-sprite!`, `imagenes/choose-fighter-frame` |
| `musica.cljs` | Banda sonora que cambia según la fase de la partida, con controles en la página | `musica/sync-track!`, `musica/bind-controls!`, `musica/stop!` |
| `panel.cljs` | Panel de jugadores y de partida en el DOM | `panel/render-players!`, `panel/render-match!` |
