# Simulación

La física del juego se implementa con funciones puras en `src/clojure_arena/mundo.cljc`, `src/clojure_arena/colisiones.cljc` y `src/clojure_arena/bordes.cljc`, compartidas entre cliente y servidor. La simulación avanza en pasos fijos de `dt = 0.025` s (40 Hz) mediante `step` (y `step-player` para un jugador aislado), sin depender de teclado, reloj ni Canvas (véase [Arquitectura](arquitectura.md)).

## Arena, cuerpos y constantes

El mundo (`initial-world`) se dibuja sobre un Canvas de 800 x 480 e incluye una plataforma sólida principal (`:main`, 460 x 16) y tres plataformas semisólidas (120 x 8). Cada jugador es un círculo de radio `16` con posición, velocidad, orientación (`:facing`) y vidas. Al aparecer comienza con bloqueo inicial (`:spawn-locked? true`), que ignora los controles mientras siguen actuando la gravedad y las colisiones hasta aterrizar en una plataforma.

| Parámetro | Valor |
| --- | --- |
| Tick fijo (`dt`) | 0.025 s (40 Hz) |
| Velocidad, aceleración y fricción horizontal | 220 unidades/s, 880 unidades/s², 1100 unidades/s² |
| Gravedad y salto | 980 unidades/s², -420 unidades/s |
| Dash (velocidad, duración, enfriamiento) | 400 unidades/s, 8 ticks (0.2 s), 2.5 s |
| Borde (alcance, colgado, subida) | 32 px, 40 ticks (1 s), 8 ticks (0.2 s) |
| Vidas, reaparición y protección | 3 vidas, 3 s, 2 s |

## Movimiento, Dash y colisiones

En cada tick se acepta como máximo una acción de locomoción (borde, bajar a través, salto o Dash) y se mantiene separada la velocidad horizontal voluntaria del impulso recibido en combate:

- **Desplazamiento y gravedad**: moverse a izquierda o derecha actualiza `:facing` y acelera hacia ±220 unidades/s; sin entrada, la fricción frena hacia cero. El impulso recibido decae por separado en cada tick con esa misma fricción. La gravedad suma `980 * dt` a `vy`.
- **Salto y bajar a través**: `W` salta desde una plataforma o consume el único salto aéreo (`:air-jumps-left`, recuperado al aterrizar). Pulsar `S` sobre una semisólida (sin bloqueo inicial) guarda `:drop-through-platform-id` para atravesarla; la excepción se limpia al pasar debajo o volver arriba.
- **Dash**: con `Shift` (sin bloqueo inicial ni enfriamiento) el jugador avanza a 400 unidades/s en su orientación durante 8 ticks, bloqueando otras acciones de movimiento y ataques sin alterar gravedad ni saltos aéreos. Chocar contra una superficie sólida opuesta detiene el avance del Dash pero conserva su duración y la inmunidad; en el primer tick tras terminar el Dash, la velocidad voluntaria se acota a 220 unidades/s.
- **Colisiones por barrido**: `colisiones/collide-platforms` (y `colisiones/collide-platforms-with-segments`) resuelve hasta 4 contactos por tick contra las plataformas. La plataforma sólida bloquea por todas sus caras y esquinas; las semisólidas solo detienen trayectorias descendentes sobre la parte superior y sus esquinas superiores.

## Borde de la plataforma principal

`bordes.cljc` permite colgarse de las dos esquinas superiores de `:main` (no de semisólidas). Si un jugador activo está sin bloqueo inicial, Dash, preparación de Nova ni bajada activa, no asciende (`vy >= 0`), tiene `:ledge-grab-available? true` y no mantiene la dirección hacia afuera, `bordes/sweep-capture` lo ancla al entrar a 32 px o menos de la esquina por fuera del lateral y a su altura o por debajo, y suspende la gravedad hasta 40 ticks.

- **Soltarse**: pulsar `S`, mantener la dirección hacia afuera o agotar los 40 ticks libera al jugador y reanuda la física normal.
- **Subir**: pulsar `W` inicia una subida de 8 ticks en dos etapas si `bordes/climb-path-clear?` confirma que no hay sólidos en el camino (puede cancelarse con `S` o manteniendo la dirección hacia afuera). Completarla equivale a aterrizar y restaura el salto aéreo y el agarre; el agarre también se restaura al aterrizar, reaparecer o caer fuera de límites.

## Límites, caídas y reaparición

Los límites (`:blast-bounds`) son `{:left -80 :right 880 :top -160 :bottom 560}`, más amplios que el Canvas visible. `outside-arena?` devuelve verdadero solo cuando el círculo completo queda estrictamente fuera de algún borde.

En las caídas fuera de límites, `resolve-ring-out` descuenta una de las 3 vidas, limpia velocidades y estados activos, y pasa al jugador a reaparición (`3` s) o a eliminado si llega a 0. Al vencer la espera, `step-respawn` reconstruye un cuerpo nuevo en su punto de aparición con bloqueo inicial y `2` s de protección contra golpes (`grant-spawn-protection`, mostrada con un anillo blanco). Los ataques, porcentajes, impulsos e inmunidades se describen en [Combate](combate.md).
