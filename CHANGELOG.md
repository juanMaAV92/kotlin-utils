# Changelog

## 0.4.0

El error tiene el mismo formato que en [go-utils](https://github.com/juanMaAV92/go-utils): `code`, `messages` y, solo si hay algo, `details`.

### Rompe compatibilidad
- `ErrorResponse` y `HttpErrorResponse` ya no tienen `timestamp`, y `details` es `null` cuando está vacío. La hora está en el log y en la traza.
- `PlatformException` ya no tiene `timestamp`: era su cuarto parámetro.
- La excepción de `validate` ya no lleva `details.target`, el nombre de una clase interna.

## 0.3.1

### Nuevo
- `Step` y `UndoableStep`: pasos de una saga como clases, con entrada y salida tipadas. Se ejecutan con `step(paso, entrada)` y se pueden mezclar con los de lambda. Un `Step` sin `undo` no deja un `undo` en la traza.

## 0.3.0

Cambios desde 0.2.0. La librería deja las coroutines: código bloqueante sobre hilos virtuales.

### Rompe compatibilidad
- Requiere Java 25 (antes 21); se compila con Kotlin 2.4.10.
- Se eliminan `flow` (`Step`, `AsyncStep`, `ParallelStep`, `FlowEngine`, DSL `flow {}`) y `context` (`FlowContext`). Los reemplazan `saga` y `Parallel`.
- Ya no depende de `kotlinx-coroutines-core`, que antes se exportaba al consumidor: quien lo use tiene que declararlo.
- `retry` es bloqueante: deja de ser `suspend`, `block` es una función normal y espera con `Thread.sleep` (parámetro `sleep`). Nunca reintenta si el hilo fue interrumpido: cuando tocaba reintentar, lanza `InterruptedException`; si no (error no reintentable o último intento), sale el error original.
- `retry` usa jitter por defecto: cada espera es aleatoria entre 0 y el delay actual (`jitter = false` para el comportamiento anterior).
- `isTransient` ya no reintenta HTTP 500 (se puede reactivar con `retryIf`).
- `PlatformException` tiene `kind: ErrorKind` como tercer parámetro (antes de `timestamp`). El constructor secundario `PlatformException(code, message, kind, cause)` también cambió su tercer parámetro posicional (antes era `cause`). Ambos rompen compatibilidad de fuente y binaria: quien construía con argumentos posicionales tiene que pasar a argumentos con nombre.
- `JsonStructuredLogger`: un atributo con el nombre de un campo fijo (`time`, `level`, `service`, `step`, `message`, `trace_id`, `span_id`) sale como `attr_<clave>` (igual que los reservados del pipeline, ver "Nuevo") para no duplicar claves en la línea (`level` es label de Loki y `time` el `Time_Key` de Fluent Bit). Cambia la salida de quien pasaba un atributo con alguno de esos nombres.
- `JsonStructuredLogger`: `level` en minúsculas por defecto (`LevelCase.UPPER` para el formato anterior), `time` con milisegundos fijos y `Z`, y categoría slf4j fija `structured` (`JsonStructuredLogger.CATEGORY`; antes, el nombre del servicio). Las configuraciones de logback con la clave del nombre del servicio dejan de aplicar.
- `JsonStructuredLogger` enmascara por defecto los atributos sensibles (`redactor = Redactor.NONE` para desactivarlo).

### Nuevo
- `saga` (`SagaScope`, `StepObserver`): pasos con resultado tipado y `undo` explícito en orden inverso. Un logger que lanza no tapa el error ni salta compensaciones.
- `StepObserver` envuelve también los `undo`, con el nombre `undo <paso>`, para que las compensaciones se vean en la traza. Un observer que falla u omite el bloque no salta ni repite un `undo`.
- `saga` registra un fallo de negocio (`PlatformException` de tipo `VALIDATION`, `UNAUTHORIZED`, `FORBIDDEN`, `NOT_FOUND` o `CONFLICT`) como `warn` sin stack trace; los demás fallos, como `error`. "Undo failed" siempre es `error`.
- `Parallel` (`both`, `map` con límite de concurrencia) en hilos virtuales, con `ContextPropagator`.
- `ErrorKind` y `ErrorKind.fromHttpStatus`; `HttpException` deriva su `kind` del status.
- `retry(jitter = …, random = …, sleep = …)`. Rechaza duraciones negativas y un `factor` que no sea positivo y finito antes del primer intento.
- `JsonStructuredLogger`: toda línea lleva `thread` (`threadLabel()`: el nombre del hilo o `virtual-<id>`) y, si no es null, `instance` (parámetro `instance`, por defecto `HOSTNAME`). Son nombres reservados, junto con `log`, `source`, `container_id`, `container_name`, `truncated` y `ecs_*`: un atributo así llamado sale como `attr_<clave>`.
- `JsonStructuredLogger`: tope de 15.000 bytes UTF-8 por línea, siempre JSON válido. Recorta `stack_trace` y luego los textos más largos (terminan en `… [truncated]`); si no alcanza, o si quedarían más de tres textos reducidos al puro marcador, quita los atributos y agrega `"truncated":true`.
- `JsonStructuredLogger.contractLine(…)`: arma una línea del mismo contrato sin escribirla, para los formateadores de logs de un framework.
- `JsonStructuredLogger(clock = …)` para fijar la hora (p. ej. en tests).
- `Redactor` / `DefaultRedactor` (por clave, sin distinguir mayúsculas, incluye claves compuestas) y `LevelCase`. También recorre mapas y listas anidados, como `details` de un error en una saga. Si el redactor lanza, el valor se enmascara.
- `validate` lanza su `PlatformException` con `kind = ErrorKind.VALIDATION`.
- Sources jar y control de API binaria (`apiCheck`).
- El jar deja de incluir `application.properties.example.txt`.

### Corregido
- `retry`: un `initialDelay` mayor que `maxDelay` espera como mucho `maxDelay`.
- `JsonStructuredLogger`: un `toString` que lanza ya no rompe el log (el valor se reemplaza por un marcador).
