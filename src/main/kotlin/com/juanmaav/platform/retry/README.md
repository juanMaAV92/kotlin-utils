# Retry

Uso, parámetros y límites: [README principal](../../../../../../../README.md#retry).

## Qué se reintenta por defecto

Lo decide `isTransient`:

| Error | Se reintenta |
|---|---|
| `IOException` (incluye `SocketTimeoutException` y `ConnectException`) | sí |
| `HttpException` 408, 429, 502, 503, 504 | sí |
| `HttpException` con otro status, incluidos 400, 401, 403, 404 y 500 | no |
| `PlatformException` y cualquier otra excepción | no |
| `InterruptedException` | nunca, sea cual sea `retryIf` |
| `Error` | nunca, sea cual sea `retryIf` |

El 500 queda fuera porque la operación pudo haberse aplicado. Para una operación idempotente:

```kotlin
import com.juanmaav.platform.exception.HttpException
import com.juanmaav.platform.retry.isTransient
import com.juanmaav.platform.retry.retry

val user = retry(retryIf = { isTransient(it) || (it is HttpException && it.httpStatus == 500) }) { users.find(id) }
```

## Interrupciones

- Una `InterruptedException`, del bloque o de la espera, sale de inmediato.
- Si toca reintentar y el hilo está interrumpido, antes o después de la espera (p. ej. un cliente convirtió la interrupción en un error de I/O y dejó la marca), se lanza `InterruptedException` con ese error como `suppressed`.
- Si no tocaba reintentar (error no reintentable o último intento), sale el error original.

## Log

Con `logger`, cada reintento escribe una línea `warn` con `step = "retry"`, el mensaje `Attempt 1/3 failed, retrying in <espera>` y los atributos `attempt`, `max_attempts`, `delay_ms`, `error_type` y `error_message`. El último fallo no se registra: sale como excepción. Si el logger lanza, se ignora: no corta los reintentos.
