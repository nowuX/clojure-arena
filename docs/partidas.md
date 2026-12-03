# Partidas

El estado público de cada partida vive en `:match` dentro del mundo de la sala y avanza mediante `partida/step` (en `src/clojure_arena/partida.cljc`). El agente de la sala ejecuta cada tick y publica una instantánea a las conexiones; los detalles de red están en [red.md](red.md) y la estructura general en [arquitectura.md](arquitectura.md).

## Fases y reloj

- `:waiting`: fase inicial con menos de 2 conexiones. Los jugadores en espera tienen 0 vidas y no participan en la física ni en el combate.
- `:countdown`: comienza al llegar a 2 conexiones y se cancela si el total baja de 2. Quienes se unan durante los 3 s entran en el mismo inicio.
- `:running`: al terminar la cuenta regresiva se incrementa `:id`, se fija la lista de contendientes y `partida/step` delega cada tick en `mundo/step`. El reloj de 180 s (7200 ticks a 40 Hz) solo corre en esta fase.
- `:finished`: congela la física, el combate y el reloj mientras corre la pausa entre partidas de 5 s y se muestra el resultado confirmado.

## Contendientes, observadores y vidas

Quienes se conectan durante `:running` o `:finished` entran como observadores en espera (0 vidas, sin cuerpo en Canvas y sin efecto sobre la partida), aunque cuentan dentro de la capacidad de 4 conexiones. La simulación solo procesa a los contendientes sin abandono.

Cada contendiente inicia con 3 vidas y 2 s de protección inicial. Ante caídas fuera de límites pierde una vida; si aún le quedan, reaparece tras 3 s con bloqueo inicial y 2 s de protección, y si llega a 0 queda eliminado (ver [simulacion.md](simulacion.md)).

## Resultado, atribución y abandono

Tras cada tick en `:running` (y también tras una salida), se revisa primero si queda 1 contendiente sin abandono con vidas (`:last-contender`, ganador) o ninguno (`:no-contenders`, empate). Si el reloj llega a 0, el resultado se decide por tiempo (`:time-limit`) según `partida/ranked-standings`: más vidas primero y luego menor porcentaje acumulado; un empate exacto en ambos termina en empate. Los abandonos quedan al final y el ID solo da un orden estable de pantalla.

En cada caída fuera de límites, si el último atacante registrado de la víctima sigue como contendiente sin abandono y el golpe ocurrió dentro de los últimos 320 ticks (8 s), ese atacante suma `+1` en `:eliminations` (y gana carga de Nova; ver [combate.md](combate.md)). De lo contrario, la víctima suma `+1` en `:self-falls`. Estos contadores no cambian el criterio de victoria.

Si un contendiente abandona o se desconecta, `partida/remove-player` guarda su último color, vidas y porcentaje, marca `:forfeited?` en `true`, elimina sus proyectiles y comprueba si la partida quedó decidida. El abandono no descuenta vidas ni suma eliminaciones ni autocaídas; si sale un observador, solo se libera su espacio.

## Reinicio entre partidas

Al terminar la pausa entre partidas de 5 s, se limpian los proyectiles, el resultado y la lista de contendientes, y todas las conexiones actuales (incluidos observadores y eliminados) vuelven a estado de espera. Si siguen conectadas al menos 2 conexiones, empieza una nueva cuenta regresiva de 3 s; si no, la sala regresa a `:waiting`. Los IDs, los colores y el tick de sala monótono se conservan entre partidas.

## Valores principales

| Parámetro | Valor |
| --- | --- |
| Conexiones (mínimo / máximo) | 2 para iniciar / 4 en sala |
| Cuenta regresiva / partida / pausa entre partidas | 3 s / 180 s (7200 ticks) / 5 s |
| Vidas / reaparición / protección inicial | 3 / 3 s / 2 s |
| Ventana de atribución | 320 ticks (8 s) |
