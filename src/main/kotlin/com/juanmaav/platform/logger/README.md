# Contrato de logs

Uso y parámetros del logger: [README principal](../../../../../../../README.md#logs).

Una línea es un objeto JSON plano:

```json
{"time":"2026-03-22T10:15:30.123Z","level":"info","service":"orders","step":"process_payment","message":"Payment processed","thread":"main","instance":"orders-7d9f","amount":50000}
```

## Campos

| Campo | Cuándo | Contenido |
|---|---|---|
| `time` | siempre | UTC, ISO-8601 con milisegundos y `Z` |
| `level` | siempre | `fatal`, `error`, `warn`, `info` o `debug`. `fatal` sale por el nivel `error` de slf4j |
| `service` | siempre | Nombre del servicio |
| `step` | siempre | Operación |
| `message` | siempre | Texto legible |
| `thread` | siempre | Nombre del hilo o, si está en blanco (usual en hilos virtuales), `virtual-<id>` (`threadLabel()`) |
| `instance` | si no es `null` | Parámetro `instance` |
| `trace_id`, `span_id` | si `traceProvider` devuelve una traza | Traza y span actuales |
| atributos | los que se pasen | En la raíz, sin anidar |
| `error_type`, `error_message`, `stack_trace` | `error()` con excepción | Detalle del error |

Un atributo llamado como un campo fijo (`time`, `level`, `service`, `step`, `message`, `thread`, `instance`, `trace_id`, `span_id`), como uno que agregue el recolector (`log`, `source`, `container_id`, `container_name`, `ecs_*`) o `truncated` sale como `attr_<clave>`.

El atributo `traceId` es especial: pasa a ser `trace_id` cuando no hay traza del `traceProvider`, y se descarta cuando sí la hay.

## Trazas

```kotlin
import com.juanmaav.platform.logger.JsonStructuredLogger
import com.juanmaav.platform.logger.TraceInfo

val logger =
    JsonStructuredLogger(
        serviceName = "orders",
        // currentSpan() representa a tu librería de trazas
        traceProvider = { currentSpan()?.let { TraceInfo(it.traceId, it.spanId) } },
    )
```

## Enmascarado

`DefaultRedactor` reemplaza por `***` el valor de todo atributo cuya clave contenga `password`, `token`, `secret`, `authorization`, `cookie`, `credential` o `api_key` (también `apiKey` y `api-key`), sin distinguir mayúsculas (`accessToken` y `token_count` incluidas). Mira la clave del atributo y las de los mapas y listas que contenga, hasta 10 niveles y mientras quepan en una línea (lo demás se omite con `…`); no los campos de tus clases, que se escriben con su `toString()`. Puedes pasar otro `Redactor`, o `Redactor.NONE`; si lanza una excepción, el valor se enmascara.

## Categoría slf4j

Todas las líneas salen por la categoría `JsonStructuredLogger.CATEGORY` (`structured`). El JSON ya viene armado: envía esa categoría a un appender que imprima el mensaje tal cual (`%m%n`) y que no herede los appenders padre (`additivity="false"` en Logback). Si no, queda con prefijos de texto o escapado dentro del JSON de tu framework.

## Tope por línea

Una línea ocupa como máximo 15.000 bytes UTF-8 (ya escapada) y siempre es JSON válido, para que Docker o el recolector no la partan:

1. Se recorta `stack_trace`; todo texto cortado termina en `… [truncated]`.
2. Si no alcanza, se recortan los textos más largos, `message` incluido.
3. Si no alcanza, o si quedarían más de tres textos reducidos al puro marcador, se quitan los atributos y se agrega `"truncated":true`. Quedan los campos fijos, `logger` y `error_*`.

## Formateadores de framework

`contractLine` devuelve, sin escribirla, una línea del mismo contrato, para que los logs de tu framework salgan con los mismos campos, escapado y tope. Ejemplo para `java.util.logging`:

```kotlin
import com.juanmaav.platform.logger.JsonStructuredLogger
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord

class ContractFormatter(
    private val logger: JsonStructuredLogger,
) : Formatter() {
    override fun format(record: LogRecord): String =
        logger.contractLine(
            level =
                when (record.level) {
                    Level.SEVERE -> "error"
                    Level.WARNING -> "warn"
                    Level.INFO -> "info"
                    else -> "debug"
                },
            step = "framework",
            message = formatMessage(record),
            loggerName = record.loggerName.orEmpty(),
            threadName = Thread.currentThread().name,
            threadId = Thread.currentThread().threadId(),
            error = record.thrown,
            time = record.instant,
        ) + "\n"
}
```

`level` y `loggerName` se escriben como llegan (`level` con la caja de `levelCase`). `traceId`, `spanId` y `error` son opcionales (default `null`) y `time` toma por default la hora del `clock` del logger. `contractLine` no consulta el `traceProvider`.
