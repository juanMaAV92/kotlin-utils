# Reglas para escribir código en kotlin-utils

Solo lo que ni el compilador ni `./gradlew build` comprueban. El uso de cada pieza está en el [README](README.md).

Antes de terminar: `./gradlew ktlintFormat build`. Si cambiaste la API pública, corre antes y por separado `./gradlew apiDump`, y revisa el diff de `api/kotlin-utils.api`: si no, `build` falla.

## Alcance

- Sin framework, sin archivos de configuración y sin más dependencia en ejecución que `slf4j-api`: todo se ajusta por parámetros.
- Código bloqueante para hilos virtuales. Nada de coroutines ni de `Future` en la API.
- Los dominios no conocen HTTP salvo `HttpException`: `ErrorKind` es la categoría, el status lo pone el consumidor.
- Nada específico de un servicio, una empresa o un producto.

## API

- Lo público es el contrato: agrega lo mínimo, con KDoc que diga qué hace al fallar.
- Mientras sea `0.x` una versión menor puede romper; anótalo en `CHANGELOG.md`.
- Un parámetro nuevo lleva default que conserve el comportamiento.
- Los argumentos inválidos fallan antes de hacer nada, para no tapar el error del bloque del usuario.

## Fallos, interrupciones y concurrencia

- El error original nunca se reemplaza: los secundarios van como `suppressed`.
- `InterruptedException` no se traga ni se reintenta, y la marca de interrupción se conserva.
- Un observer, redactor o logger que lance no puede saltar un `undo` ni cambiar el resultado.
- Nada de `ThreadLocal` implícito: el contexto cruza hilos con `ContextPropagator`.
- Sin estado global mutable: varias instancias conviven en un proceso.

## Logs

- El JSON se arma a mano, sin Jackson ni Gson.
- Fuera de `JsonStructuredLogger`, ninguna clase crea su logger: recibe un `StructuredLogger` por constructor o parámetro.
- El contrato de línea (campos, enmascarado, tope de 15.000 bytes) lo leen colectores y consultas: cambiarlo rompe consumidores aunque la API no cambie.

## Pruebas y documentación

- Prueba comportamiento observable, sin `sleep` para sincronizar: usa latches, y `sleep`/`clock`/`random` inyectados.
- Los ejemplos de los README deben compilar; si cambias una firma o un default, actualiza el README principal y el del paquete.
- Cada tema tiene un solo dueño: los parámetros en el README principal, el detalle en el del paquete.
