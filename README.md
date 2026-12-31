# kotlin-utils

Librería Kotlin de código bloqueante para hilos virtuales de Java 25: sagas con compensación, tareas en paralelo, reintentos, errores tipados, validación y logs JSON estructurados. No depende de ningún framework ni lee archivos de configuración: todo se ajusta con parámetros de constructores y funciones.

[![CI](https://github.com/juanMaAV92/kotlin-utils/actions/workflows/ci.yml/badge.svg)](https://github.com/juanMaAV92/kotlin-utils/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/juanMaAV92/kotlin-utils?label=release)](https://github.com/juanMaAV92/kotlin-utils/releases)

[Documentación](https://juanmaav92.github.io/kotlin-utils) · [Changelog](CHANGELOG.md) · [Ejemplo de uso](https://github.com/juanMaAV92/kotlin-quarkus-blueprint) · [Licencia MIT](LICENSE)

## Instalación

Requiere **Java 25** y **Kotlin 2.4**. Se publica en GitHub Packages, que pide un token con el permiso `read:packages` incluso para paquetes públicos ([guía paso a paso](https://juanmaav92.github.io/kotlin-utils#install)).

```kotlin
// build.gradle.kts
repositories {
    mavenCentral()
    maven {
        url = uri("https://maven.pkg.github.com/juanMaAV92/kotlin-utils")
        credentials {
            username = System.getenv("GITHUB_USERNAME")
            password = System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    implementation("com.juanmaav:kotlin-utils:0.4.0")

    // la librería escribe los logs con slf4j: elige un backend
    implementation("ch.qos.logback:logback-classic:1.5.18")
}

kotlin {
    jvmToolchain(25)
}
```

Todas las llamadas bloquean el hilo que las invoca: úsalas desde hilos virtuales (o un pool apto para I/O bloqueante), nunca desde un event loop ni desde un hilo de UI.

## Una saga mínima

```kotlin
import com.juanmaav.platform.logger.JsonStructuredLogger
import com.juanmaav.platform.saga.saga
import java.util.UUID

val logger = JsonStructuredLogger(serviceName = "accounts")

fun createAccount(userId: String): String =
    saga("create_account", logger) {
        val key = UUID.randomUUID().toString()
        val id =
            step("create_remote_account", undo = { accounts.cancel(key) }) {
                accounts.create(userId, idempotencyKey = key)
            }
        step("save_account_id", undo = { users.clearAccountId(userId, id) }) {
            users.saveAccountId(userId, id)
        }
        id
    }
```

(`accounts` y `users` son tus propios clientes.)

Si `save_account_id` lanza:

1. Se escribe una línea `Saga failed, undoing steps`.
2. Se deshace `save_account_id`: el paso que falló también se deshace, porque una llamada con timeout pudo haberse aplicado.
3. Se deshace `create_remote_account`: el `undo` cancela lo que ese intento creó, y solo eso. Borrar por `userId` podría llevarse una cuenta que ya existía.
4. `createAccount` relanza la misma excepción.

Si la que lanza es `accounts.create`, solo corre el `undo` de `create_remote_account`. Con un timeout no se sabe si la cuenta se creó; la clave sirve en los dos casos. (`undo` recibe además el resultado del paso, o `null` si el paso falló.)

## Saga

`saga` corre pasos con resultado tipado. Si algo lanza, dentro de un paso o entre pasos, ejecuta los `undo` en orden inverso y relanza la misma excepción. El uso es el de la [saga mínima](#una-saga-mínima).

| Función | Parámetro | Default | Descripción |
|---|---|---|---|
| `saga` | `name` | obligatorio | Nombre de la operación; es el `step` del log de fallo |
| | `logger` | obligatorio | `StructuredLogger` donde se escriben los fallos |
| | `observer` | `StepObserver.NONE` | Envuelve cada paso y cada `undo`, p. ej. para trazas |
| | `block` | obligatorio | Los pasos; su resultado es el de la saga |
| `step` | `name` | obligatorio | Nombre del paso |
| | `undo` | `null` | Compensación. Recibe el resultado del paso, o `null` si el paso falló |
| | `action` | obligatorio | El trabajo del paso |
| `step` | `step` | obligatorio | El paso como clase: `Step`, o `UndoableStep` si tiene `undo` |
| | `input` | obligatorio | Lo que recibe `run`, y `undo` si algo falla |

### Pasos en clases

Cuando un paso tiene dependencias o lógica propia, va en su clase. `run` hace el trabajo y `undo` lo revierte. Si no hay nada que revertir, implementa `Step` y no tiene `undo`.

```kotlin
import com.juanmaav.platform.saga.Step
import com.juanmaav.platform.saga.UndoableStep
import com.juanmaav.platform.saga.saga

class CheckStock(private val stock: StockClient) : Step<Order, Unit> {
    override val name = "check_stock"

    override fun run(input: Order) = stock.check(input.items)
}

class ReserveStock(private val stock: StockClient) : UndoableStep<Order, Reservation> {
    override val name = "reserve_stock"

    override fun run(input: Order): Reservation = stock.reserve(input.id, input.items)

    // Por el id del pedido y no por la reserva: `output` es null si `run` falló.
    override fun undo(input: Order, output: Reservation?) = stock.release(input.id)
}

fun placeOrder(order: Order): Receipt =
    saga("place_order", logger) {
        step(checkStock, order)
        val reservation = step(reserveStock, order)
        step(charge, Charge(order, reservation))
    }
```

Los pasos corren en el orden en que están escritos: llamar a `step` ya ejecuta el paso. Los que no dependen entre sí pueden ir juntos en [`Parallel`](#parallel): `parallel.both({ step(a, x) }, { step(b, y) })`.

Límites:

- La pila de `undo` vive en memoria: si el proceso muere a la mitad, no se compensa. Si eso no es aceptable, usa un outbox.
- `undo` debe tolerar `null` y que la acción no se haya aplicado.
- Un `undo` que falla no se reintenta: se loguea, queda como `suppressed` del error original y los demás siguen.
- Todos los pasos deben terminar antes de que salga el bloque.

[Severidad del log, `StepObserver` e interrupciones](src/main/kotlin/com/juanmaav/platform/saga/README.md)

## Parallel

Corre tareas bloqueantes a la vez, cada una en su hilo virtual. El primer fallo interrumpe a las demás y se relanza. Solo retorna cuando todas terminaron.

```kotlin
import com.juanmaav.platform.concurrent.Parallel

val parallel = Parallel()

fun profile(id: String): Profile {
    val (user, orderList) = parallel.both({ users.find(id) }, { orders.listByUser(id) })
    val invoices = parallel.map(orderList, concurrency = 8) { billing.fetch(it.invoiceId) }
    return Profile(user, orderList, invoices)
}
```

| Función | Parámetro | Default | Descripción |
|---|---|---|---|
| `Parallel` | `propagator` | `ContextPropagator.NONE` | Copia el contexto del hilo que llama al de cada tarea |
| `both` | `a`, `b` | obligatorios | Las dos tareas; devuelve un `Pair` |
| `map` | `items` | obligatorio | Colección de entrada; el resultado conserva su orden |
| | `concurrency` | obligatorio | Máximo de tareas a la vez, al menos 1 |
| | `block` | obligatorio | Se aplica a cada elemento |

Límites:

- No tiene timeout propio: ponlo en los clientes que llames.
- La cancelación es por interrupción: una tarea que la ignora retrasa el retorno.
- Los hilos nuevos no heredan ningún `ThreadLocal` (trazas, MDC), tampoco un `InheritableThreadLocal`: solo lo que lleve un `ContextPropagator`.
- `map` crea un hilo virtual por elemento, aunque solo `concurrency` trabajen a la vez.

[Cancelación y contexto entre hilos](src/main/kotlin/com/juanmaav/platform/concurrent/README.md)

## Retry

Reintenta un bloque con backoff exponencial y jitter cuando falla por un error transitorio: por defecto `IOException` y `HttpException` 408, 429, 502, 503 y 504.

```kotlin
import com.juanmaav.platform.retry.retry
import kotlin.time.Duration.Companion.seconds

val invoice = retry { billing.send(order) }

val ticket =
    retry(maxAttempts = 5, initialDelay = 2.seconds, logger = logger) {
        licenses.renew(deviceId)
    }
```

| Parámetro | Default | Descripción |
|---|---|---|
| `maxAttempts` | `3` | Intentos en total, contando el primero |
| `initialDelay` | `100.milliseconds` | Espera base antes del primer reintento |
| `factor` | `2.0` | Multiplicador de la espera base |
| `maxDelay` | `10.seconds` | Tope de la espera base |
| `logger` | `null` | Si se pasa, registra cada reintento como `warn` |
| `retryIf` | `::isTransient` | Decide si una excepción se reintenta |
| `jitter` | `true` | Cada espera es aleatoria entre 0 y la espera base |
| `random` | `Random.Default` | Fuente del jitter |
| `sleep` | `Thread.sleep` | Cómo esperar; en pruebas, para no dormir |

Límites:

- No tiene timeout por intento ni plazo total.
- Solo se reintentan excepciones (`Exception`): un `Error` o una `InterruptedException` salen de inmediato.
- Reintentar puede repetir un efecto: usa operaciones idempotentes.
- `maxAttempts` menor que 1, duraciones negativas o un `factor` que no sea positivo y finito, lanzan `IllegalArgumentException` antes del primer intento.

[Qué se reintenta, interrupciones y log](src/main/kotlin/com/juanmaav/platform/retry/README.md)

## Errores tipados

`PlatformException` lleva un código estable, uno o más mensajes y una categoría de dominio (`ErrorKind`) que tu adaptador traduce a su protocolo.

```kotlin
import com.juanmaav.platform.exception.ErrorKind
import com.juanmaav.platform.exception.ForbiddenException
import com.juanmaav.platform.exception.HttpException
import com.juanmaav.platform.exception.PlatformException

fun findOrder(id: String): Order =
    orders.find(id)
        ?: throw PlatformException(code = "ORDER_NOT_FOUND", message = "Order $id not found", kind = ErrorKind.NOT_FOUND)

val denied = ForbiddenException("Cannot delete admin users")
val downstream = HttpException(code = "BILLING_DOWN", message = "Billing is down", httpStatus = 503)

val body = denied.toErrorResponse() // code, messages y, si hay algo, details
val httpBody = downstream.toHttpErrorResponse() // además, httpStatus
```

| Tipo | Parámetros y defaults |
|---|---|
| `PlatformException` | `code`, `message` o `messages`, `kind = INTERNAL`, `cause = null`. Con `messages` acepta además `details = emptyMap()` |
| `HttpException` | `code`, `message` o `messages`, `httpStatus = 500`, `cause = null`. Con `messages` acepta además `details = emptyMap()`. El `kind` sale del status |
| `ForbiddenException` (403) | `message = "Insufficient permissions"`, `details = emptyMap()` |
| `UnauthorizedException` (401) | `message = "Authentication required"`, `details = emptyMap()` |

Límites: la librería define el formato del error, no lo serializa ni registra el handler de tu framework. `details` es `null` cuando no hay nada: configura tu serializador para omitirlo.

[Categorías, status HTTP y handler](src/main/kotlin/com/juanmaav/platform/exception/README.md)

## Validación

Acumula todas las comprobaciones que fallan y lanza una sola excepción.

```kotlin
import com.juanmaav.platform.validation.validate

validate(order) {
    check(value.id.isNotBlank()) { "id must not be blank" }
    check(value.amount > 0) { "amount must be positive" }
}
```

| Parámetro | Default | Descripción |
|---|---|---|
| `value` | obligatorio | El objeto a validar; dentro del bloque es `value` |
| `block` | obligatorio | Los `check(condición) { mensaje }` |

La excepción es una `PlatformException` con `code = "VALIDATION_FAILED"`, `kind = VALIDATION`, todos los mensajes en `messages`.

Límites: se evalúan todas las condiciones, así que una no puede dar por hecho que la anterior pasó. No usa anotaciones ni reflexión sobre los campos. Dentro de una saga, valida antes del primer `step`: si falla, no hay nada que deshacer.

## Logs

`JsonStructuredLogger` escribe un objeto JSON plano por línea, a través de slf4j, con los atributos en la raíz.

```kotlin
import com.juanmaav.platform.logger.JsonStructuredLogger

val logger = JsonStructuredLogger(serviceName = "orders")

logger.info("process_payment", "Payment processed", mapOf("amount" to 50000))
logger.error("process_payment", "Payment rejected", error = failure, attributes = mapOf("order_id" to orderId))
```

```json
{"time":"2026-03-22T10:15:30.123Z","level":"info","service":"orders","step":"process_payment","message":"Payment processed","thread":"main","instance":"orders-7d9f","amount":50000}
```

| Parámetro | Default | Descripción |
|---|---|---|
| `serviceName` | obligatorio | Campo `service` |
| `traceProvider` | `null` | De dónde salen `trace_id` y `span_id` |
| `redactor` | `DefaultRedactor` | Enmascara atributos sensibles |
| `levelCase` | `LevelCase.LOWER` | `level` en minúsculas o mayúsculas |
| `clock` | `Clock.systemUTC()` | Hora de cada línea |
| `instance` | variable `HOSTNAME` | Campo `instance`; si es `null`, se omite |

| Método | Parámetros y defaults |
|---|---|
| `fatal`, `warn`, `info`, `debug` | `step`, `message`, `attributes = emptyMap()` |
| `error` | `step`, `message`, `error = null`, `attributes = emptyMap()` |

Qué niveles se escriben lo decide tu backend de slf4j.

Límites:

- El enmascarado mira las claves, también las de mapas y listas anidados, pero no los valores: no revisa `message`, el texto de las excepciones ni los campos de tus propias clases.
- Un valor que no sea texto, número, booleano o `null` se escribe como su `toString()`.
- Cada línea ocupa como máximo 15.000 bytes; lo que sobra se recorta.

[Contrato de logs: campos, enmascarado, tope y formateadores](src/main/kotlin/com/juanmaav/platform/logger/README.md)

## Pruebas

Con un JDK 25:

```bash
./gradlew build          # compila, prueba, revisa el estilo y la API pública
./gradlew ktlintFormat   # corrige el estilo
./gradlew apiDump        # actualiza api/kotlin-utils.api tras cambiar la API
```

## Versiones

Mientras la versión sea `0.x`, una versión menor puede romper compatibilidad; cada cambio queda en el [CHANGELOG](CHANGELOG.md). Publicar un tag `vX.Y.Z` sube esa versión a GitHub Packages.

De 0.2.0 a 0.3.0: `flow` y `context` se reemplazan por `saga` y `Parallel`, `retry` es bloqueante y se requiere Java 25.
