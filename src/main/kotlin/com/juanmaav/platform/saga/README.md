# Saga

Uso, parámetros y límites: [README principal](../../../../../../../README.md#saga).

## Log del fallo

La saga escribe `Saga failed, undoing steps` una vez, con su nombre como `step`:

| Fallo | Nivel | Contenido |
|---|---|---|
| `PlatformException` con `kind` `VALIDATION`, `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND` o `CONFLICT` | `warn`, sin stack trace | `error_code`, `error_details` |
| `PlatformException` con `kind` `TIMEOUT`, `UNAVAILABLE` o `INTERNAL` | `error` | `error_code`, `error_details` y la excepción |
| Cualquier otro `Throwable` | `error` | la excepción |

Cada `undo` que falla escribe además `Undo failed` como `error`, con el nombre del paso como `step` y el de la saga en `saga`. Si el logger lanza, no tapa el error original ni salta compensaciones.

`error_details` es el texto del mapa `details`. `JsonStructuredLogger` enmascara sus entradas por clave, también las anidadas, pero no el contenido de los textos ni los campos de tus clases.

## Observar los pasos

`StepObserver` envuelve cada paso, y cada `undo` con el nombre `undo <paso>`.

```kotlin
import com.juanmaav.platform.saga.StepObserver
import com.juanmaav.platform.saga.saga

val timing =
    StepObserver { name, block ->
        val start = System.nanoTime()
        try {
            block()
        } finally {
            logger.debug(name, "Step finished", mapOf("duration_ms" to (System.nanoTime() - start) / 1_000_000))
        }
    }

saga("create_account", logger, observer = timing) {
    step("create_remote_account") { accounts.create(userId) }
}
```

- Debe llamar `block` una vez, en el mismo hilo, y dejar pasar su fallo. Si no lo llama en un paso, el paso falla.
- Si el observer falla después de que la acción tuvo éxito, el paso falla y se deshace con su resultado.
- Si fallan la acción y el observer, sale el fallo de la acción y el del observer queda como `suppressed`.
- En un `undo`, nada de lo que haga el observer cambia el resultado: el `undo` corre una sola vez, aunque no llame `block`, y el fallo del observer queda como `suppressed`.

## Interrupciones y concurrencia

- Los `undo` corren con la marca de interrupción del hilo apagada, para que puedan hacer I/O; al terminar se restaura.
- Los pasos pueden correr en varios hilos, pero todos deben terminar antes de que salga el bloque: un paso que siga corriendo puede registrar un `undo` que nunca se ejecute. Con [`Parallel`](../concurrent/README.md) dentro del bloque eso se cumple.
