# Parallel

Uso, parámetros y límites: [README principal](../../../../../../../README.md#parallel).

## Fallos y cancelación

- El primer fallo en el tiempo interrumpe a las demás tareas, evita que arranquen las pendientes y se relanza tal cual. Los otros fallos quedan como `suppressed`; las `InterruptedException` de la cancelación no.
- Solo una `InterruptedException` cuenta como cancelación: una tarea que responda a la interrupción con otra excepción (p. ej. de I/O) termina en `suppressed`.
- Si interrumpen al hilo que espera, se cancelan las tareas, se esperan y se lanza `InterruptedException`. Si ya estaba interrumpido al llamar, no corre ninguna.
- `map` devuelve en el orden de entrada, pero no garantiza el orden de arranque.
- Los hilos se llaman `parallel-<n>`.

## Contexto entre hilos

`ContextPropagator.wrap` se llama en el hilo que invoca (ahí se captura el contexto) y el `Runnable` que devuelve corre en el hilo de la tarea; debe ejecutarla exactamente una vez y dejar pasar su fallo.

Ejemplo con el MDC de slf4j (declara `org.slf4j:slf4j-api` en tu proyecto: la librería solo lo trae en runtime):

```kotlin
import com.juanmaav.platform.concurrent.Parallel
import org.slf4j.MDC

val parallel =
    Parallel { task ->
        val context = MDC.getCopyOfContextMap()
        Runnable {
            context?.let(MDC::setContextMap)
            task.run()
        }
    }
```
