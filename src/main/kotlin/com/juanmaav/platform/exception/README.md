# Errores

Tipos, parámetros y defaults: [README principal](../../../../../../../README.md#errores-tipados).

```
PlatformException
└── HttpException        (agrega httpStatus)
    ├── ForbiddenException
    └── UnauthorizedException
```

## Categorías

`ErrorKind` es la categoría de dominio: `VALIDATION`, `NOT_FOUND`, `CONFLICT`, `UNAUTHORIZED`, `FORBIDDEN`, `TIMEOUT`, `UNAVAILABLE` e `INTERNAL` (el default). El dominio no conoce HTTP. Para tus propios errores puedes heredar:

```kotlin
import com.juanmaav.platform.exception.ErrorKind
import com.juanmaav.platform.exception.PlatformException

class UserNotFoundException(
    id: String,
) : PlatformException("USER_NOT_FOUND", listOf("User $id not found"), kind = ErrorKind.NOT_FOUND)
```

`HttpException` sirve para errores de servicios HTTP externos y deriva su `kind` del status con `ErrorKind.fromHttpStatus`:

| Status | `kind` |
|---|---|
| 400, 422 | `VALIDATION` |
| 401 | `UNAUTHORIZED` |
| 403 | `FORBIDDEN` |
| 404 | `NOT_FOUND` |
| 409 | `CONFLICT` |
| 408, 504 | `TIMEOUT` |
| 429, 502, 503 | `UNAVAILABLE` |
| cualquier otro | `INTERNAL` |

## Handler

Escríbelo una vez en tu adaptador HTTP: traduce `kind` a status y usa `toErrorResponse()` como cuerpo. La traducción la eliges tú; por ejemplo:

```kotlin
import com.juanmaav.platform.exception.ErrorKind
import com.juanmaav.platform.exception.PlatformException

fun statusOf(error: PlatformException): Int =
    when (error.kind) {
        ErrorKind.VALIDATION -> 400
        ErrorKind.UNAUTHORIZED -> 401
        ErrorKind.FORBIDDEN -> 403
        ErrorKind.NOT_FOUND -> 404
        ErrorKind.CONFLICT -> 409
        ErrorKind.TIMEOUT -> 504
        ErrorKind.UNAVAILABLE -> 503
        ErrorKind.INTERNAL -> 500
    }
```
