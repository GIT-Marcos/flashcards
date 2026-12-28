# ADR-005: Refresh Tokens Rotativos con Sesiones en Servidor

**Date:** 2026-12-23
**Status:** Accepted

## Context

La implementación anterior emitía access y refresh tokens como JWT firmados con la misma clave. El filtro de
autenticación solo comprobaba `userId` y expiración, sin validar `tokenType`, por lo que un refresh token (7 días) o
un token de unsubscribe (30 días, incluido en emails) podían usarse como Bearer token con acceso completo a la API.

Además, el refresh token era stateless:

- No se invalidaba al rotarlo: el token anterior seguía siendo válido hasta expirar.
- `POST /auth/logout` solo borraba la cookie (soft logout); un refresh token robado seguía siendo válido.
- Ni el reset de contraseña ni el cambio de contraseña revocaban sesiones existentes.
- Al ser JWT con `subject = username`, un cambio de username invalidaba los refresh tokens.

## Decision

### 1. Validación estricta del tipo de token

- El claim `tokenType` es obligatorio. El filtro JWT solo autentica tokens con `tokenType=ACCESS`
  (`JwtService.extractAccessTokenUserId`).
- Los tokens inválidos, expirados, sin `tokenType` o de otro tipo (`PASSWORD_RESET`, `UNSUBSCRIBE`) se ignoran y la
  petición continúa como anónima; los endpoints públicos no se rompen y los protegidos responden 401 vía
  `AuthenticationEntryPoint`.
- El refresh token deja de ser JWT y pasa a ser un token opaco.

### 2. Refresh tokens opacos, rotativos y con estado en PostgreSQL

Tabla `refresh_tokens` (migración `V9`), una fila por emisión:

| Columna | Descripción |
|---|---|
| `id` | PK `BIGSERIAL` |
| `family_id` | UUID de la sesión/familia; una familia nueva por login |
| `user_id` | FK a `users(id)` `ON DELETE CASCADE` |
| `token_hash` | SHA-256 hex del token opaco (único); el token en claro nunca se persiste |
| `expires_at` | Expiración deslizante: `now + 7 días` en cada emisión |
| `revoked_at` | Fecha de revocación/rotación (nullable) |
| `created_at` / `updated_at` | Auditoría (`BaseEntity`) |

- **Login:** genera 32 bytes aleatorios Base64URL, crea una familia nueva y persiste el hash con expiración a 7 días.
  Se permiten múltiples familias concurrentes (multi-dispositivo).
- **Refresh (`/auth/refresh-token`):** búsqueda por hash con `SELECT ... FOR UPDATE` (lock pesimista para serializar
  refresh concurrentes).
  - Fila activa y vigente → se marca `revoked_at = now`, se inserta una nueva fila en la misma familia con
    expiración `now + 7 días`, y se emiten nuevo access token + nueva cookie.
  - Fila con `revoked_at != null` → **reuso**: se revoca toda la familia y se responde 401 (la transacción hace
    commit de la revocación antes de lanzar el error).
  - Fila inexistente o expirada → 401.
  - Cualquier fallo de refresh añade `Set-Cookie` con `Max-Age=0`.
- **Reuso estricto (sin ventana de gracia):** si dos pestañas refrescan simultáneamente con el mismo token, la
  segunda petición se considera reuso y revoca la familia; ambas vuelven a login. Es el trade-off aceptado de la
  opción más simple de implementar (sin coordinación cross-tab en el front).
- **Logout:** lee la cookie opcional, revoca la familia de ese token y siempre limpia la cookie (204 idempotente).
- **Reset de contraseña** y **cambio de contraseña (`PATCH /users/me`)**: revocan todas las filas activas del
  usuario. El borrado del usuario cascadea por FK.
- **Limpieza:** tarea `@Scheduled` diaria (cron configurable `application.security.refresh-token.cleanup-cron`,
  default `0 0 3 * * *`) que borra filas con `expires_at` o `revoked_at` anteriores a 15 días.

### 3. Access tokens

Los access tokens siguen siendo JWT stateless de 15 minutos y no se revocan inmediatamente al hacer logout/reset;
el riesgo residual queda acotado a su expiración. La revocación inmediata de access tokens (por ejemplo con `sid` +
consulta de sesión o `tokenVersion`) queda como posible evolución futura.

### 4. Errores de autenticación

`SecurityConfig` configura `AuthenticationEntryPoint` (401 `ProblemDetail`) y `AccessDeniedHandler` (403
`ProblemDetail`). Sin esto, Spring Security devolvería 403 por defecto para peticiones sin autenticar y el front
(que solo refresca ante 401) rompería su flujo de refresh al expirar el access token.

## Alternatives considered

| Alternativa | Por qué se descartó |
|---|---|
| Mantener refresh JWT + `tokenVersion` en `users` | Solo permite revocación global; no hay logout por dispositivo, ni rotación, ni detección de reuso. |
| Redis/Valkey como almacén principal | Añade un servicio externo, coste y punto de fallo; requiere configurar persistencia para no perder sesiones/revocaciones. PostgreSQL ya está disponible y soporta el volumen esperado. Redis queda como posible caché futura. |
| Ventana de gracia de 60 s para tokens recién rotados | Resuelve concurrencia multi-pestaña sin tocar el front, pero añade lógica y casos límite; se prefirió el reuso estricto y la opción más simple. |
| Claves de firma separadas por tipo de token | Más variables de entorno y gestión de claves; la validación estricta de `tokenType` con una sola clave es suficiente y el refresh ya no es JWT. |
| Refresh JWT con `sid`/`jti` y tabla de sesiones | El JWT no aporta al validar contra BD; el token opaco reduce superficie y evita acoplarse a claims mutables como username. |

## Consequences

- `POST /auth/refresh-token` y `POST /auth/logout` dejan de ser stateless: requieren consulta/escritura en
  `refresh_tokens`.
- Los refresh tokens emitidos antes del despliegue dejan de ser válidos (no tienen fila en BD); los usuarios deben
  iniciar sesión de nuevo. No había usuarios en producción al momento de la decisión.
- No se requieren cambios en el frontend: el refresh sigue viajando en cookie `HttpOnly` y el formato opaco es
  transparente para el SPA.
- Nueva tabla con RLS y policy permisiva siguiendo V7 para compatibilidad con Supabase.

## Related Code

- `api/src/main/resources/db/migration/V9__refresh_tokens.sql`
- `api/src/main/java/com/cards/api/entity/RefreshToken.java`
- `api/src/main/java/com/cards/api/repo/RefreshTokenRepository.java`
- `api/src/main/java/com/cards/api/service/RefreshTokenService.java`
- `api/src/main/java/com/cards/api/service/JwtService.java`
- `api/src/main/java/com/cards/api/security/JwtAuthenticationFilter.java`
- `api/src/main/java/com/cards/api/security/SecurityConfig.java`
- `api/src/main/java/com/cards/api/service/AuthService.java`
- `api/src/main/java/com/cards/api/controller/auth/AuthController.java`
- `api/src/main/java/com/cards/api/service/UserService.java`
