# Combate

El combate comparte las mismas reglas puras en local y en línea (`combate.cljc`, `mundo.cljc` y `granadas.cljc`). El movimiento, el Dash y las vidas están en [Simulación](simulacion.md); las fases y contendientes en [Partidas](partidas.md); y el orden del tick en [Arquitectura](arquitectura.md).

## Prioridad ofensiva e inmunidad

En cada tick, `combate/select-offensive-action` acepta como máximo una acción ofensiva con prioridad `:nova > :grenade > :melee`. Una acción de mayor prioridad que no esté lista no bloquea a las demás. Ninguna acción ofensiva se acepta durante el bloqueo inicial, un Dash o la preparación de Nova.

La inmunidad (`combate/immune-target?`) combina la protección de reaparición (`2` s) y un Dash activo (`8` ticks). Bloquea tanto el porcentaje como el empuje y consume el golpe sin diferirlo (`inmunidad > Q`). Lanzar `R` o activar `F` termina al instante la protección de reaparición.

## Resumen de acciones

| Acción | Daño | Alcance o duración | Enfriamiento | Empuje |
| --- | --- | --- | --- | --- |
| Cuerpo a cuerpo | `+10` | Radio `60` px (semidisco frontal) | `0.25` s | `200 + 3P` |
| Granada (`R`) | `+35` | Radio `100` px, `1.5` s de vuelo | `13` s | `(300 + 4P)` radial |
| Nova (`F`) | `+65` | Radio `125` px, `0.25` s preparación | `100` de carga | `(400 + 4P)` radial |
| Anti-empuje (`Q`) | `0` | `5` s activo | `10` s | Suprime impulsos nuevos |
| Recuperación (`E`) | `-30 %` de `P` | Instantáneo (`P * 0.7`) | `12` s | Sin cambio en velocidad |

## Ataques y habilidades

### Cuerpo a cuerpo

No tiene preparación: se acepta y resuelve en el mismo tick tras el movimiento sobre un semidisco frontal de radio `60` px, sin bloqueo por plataformas. Suma `+10` de porcentaje y aplica un impulso en dirección `(±0.8, -0.6)` con magnitud `200 + 3P`, usando el porcentaje final `P` del objetivo en ese tick.

### Granada (`R`)

Cada jugador puede tener como máximo una granada activa. Sale frente al lanzador con radio `6` px, velocidad `(±320, -260)` unidades/s y gravedad `600` unidades/s². Detona una vez al tocar una plataforma sólida, la cara superior de una semisólida al descender, un rival activo (incluso inmune) o al cumplirse su mecha de `1.5` s. Desaparece sin detonar si sale de los límites, si el dueño pierde una vida o sale de la sala, o al terminar la partida. No se detona con el propio lanzador ni le causa daño.

### Nova (`F`)

La carga `:nova-charge` va de `0` a `100`, no aumenta con el tiempo, se conserva al reaparecer y se reinicia en cada partida nueva. Sube con daño de cuerpo a cuerpo o granada (`+0.5` por punto infligido con tope `+20` por evento; `+0.2` por punto recibido con tope `+5` por tick) y suma `+15` por cada eliminación acreditada. El daño de Nova no genera carga.

Al llegar a `100`, `F` consume la carga e inicia `10` ticks (`0.25` s) de preparación. Durante esa preparación sigue la física normal, pero se bloquean saltos, bajar a través de semisólidas, Dash y habilidades; una caída fuera de límites cancela la explosión sin reembolso. Al completarse, detona desde el centro del jugador con radio `125` px y `+65` de porcentaje.

### Anti-empuje (`Q`) y recuperación (`E`)

`Q` anula los impulsos nuevos durante `5` s, pero el objetivo sigue sumando porcentaje (y generando carga de Nova). No termina la protección de reaparición.

`E` reduce el porcentaje a `P * 0.7` si `P > 0`, antes de evaluar los golpes del tick, sin alterar la velocidad ni el empuje previo. Tanto `Q` como `E` pueden dejarse en cola durante un Dash para ejecutarse en el primer tick posterior.

## Resolución simultánea y atribución

Tras el movimiento y las caídas fuera de límites, `combate/resolve-hits` resuelve todos los golpes pendientes del tick (cuerpo a cuerpo, granadas y Nova) sobre una misma instantánea compartida y sin depender del orden del mapa de jugadores:

1. Excluye autogolpes, objetivos inactivos e inmunes, y marca cada `:source-id` para evitar repeticiones.
2. Suma primero todos los porcentajes válidos de cada objetivo en `:accumulated-percentage`.
3. Calcula todos los impulsos del tick con ese `P` final y los acumula por eje en velocidad y el impulso recibido (`:knockback-vx`, `:knockback-vy`), salvo si `Q` está activa. En granada y Nova, el empuje radial tiene sesgo ascendente y se reduce linealmente hasta quedar en el `60 %` en el borde del radio.

Cada golpe efectivo actualiza `:last-hit-by` (el rival que más porcentaje aportó en ese tick) y `:last-hit-tick`. Ante una caída fuera de límites, `partida.cljc` acredita la eliminación (y `+15` de carga de Nova) a `:last-hit-by` si ese contendiente no abandonó y el golpe ocurrió dentro de los últimos `320` ticks (`8` s); de lo contrario, cuenta como autocaída.
