# AGENTS.md

Este es un monorepo sobre un proyecto para la gestión de Flashcards, tarjetas que permiten el estudio por medio de la
repetición espaciada usando como base el algoritmo SM-2.

# Estructura del proyecto

Monorepo. Dos módulos independientes, sin sistema compartido de build. Cada uno tiene su propia toolchain.

| Módulo | Ruta     | Responsabilidades                                                                                 |
|--------|----------|---------------------------------------------------------------------------------------------------|
| API    | `api/`   | Backend del sistema dedicado al procesamiento de las peticiones y gestión de base de datos.       |
| Front  | `front/` | Frontend del sistema, su única responsabilidad es permitir a los usuarios gestionar sus tarjetas. |

# Fuentes de verdad

La documentación es la fuente de verdad a partir de la cual se implementa el código y toda funcionalidad del sistema.

| Documentación        | Ubicación               | Contenido                                                   |
|----------------------|-------------------------|-------------------------------------------------------------|
| Diseño de módulos    | `doc/api/`, `doc/front/`| SDD del backend, planes de implementación, diseño frontend  |
| Decisiones (ADRs)    | `docs/adr/`             | Decisiones arquitectónicas numeradas (`0001-slug.md`, ...)  |
| Lenguaje del dominio | `GLOSSARY.md` (raíz)    | Glosario del dominio — creación lazy vía `/domain-modeling` |
| Config del agente    | `docs/agents/`          | Issue tracker, labels de triage, reglas de consumo de docs  |

## Agent skills

### Issue tracker

GitHub Issues en `GIT-Marcos/flashcards`, gestionados vía MCP github (`gh` CLI no instalado). See `docs/agents/issue-tracker.md`.

### Triage labels

Vocabulario canónico de triage por defecto: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` en la raíz, ADRs en `docs/adr/`, diseño de módulos en `doc/`. See `docs/agents/domain.md`.

# Comandos

## API module (run from `api/`)

En Windows usar `.\mvnw.cmd` en lugar de `./mvnw`.

```bash
./mvnw clean package -DskipTests   # build completo sin tests
./mvnw test                        # tests (requiere Docker — Testcontainers)
./mvnw spring-boot:run             # arranca la API en :8080 (perfil dev)
```

## Frontend module (run from `front/`)

```bash
npm install          # dependencias
npm run dev          # dev server de Vite
npm run build        # build de producción (vite build)
npm test             # tests (Vitest + Testing Library) — loop de /tdd
npx tsc --noEmit     # typecheck (no hay script typecheck en package.json)
```

No hay linter configurado en `front/package.json`.

## Personalizados para el agente IA

Slash-commands del proyecto (`.opencode/commands/`), independientes del workflow:

| Comando                                      | Qué hace                                                                    |
|----------------------------------------------|-----------------------------------------------------------------------------|
| `/commit [--no-verify]`                      | Commit conventional con vista previa y confirmación                         |
| `/e2e-test [--skip-build]`                   | Suite E2E completa contra la API (Docker Compose + 13 tests curl)           |
| `/check-updates [--front-only|--back-only|--security-only]` | Análisis de versiones y seguridad — solo reporta, no modifica |
| `/review-docs`                               | Revisa la documentación y detecta desactualizaciones/inconsistencias        |

Skills del workflow (`.agents/skills/`, gestionadas por skills.sh — ver `skills-lock.json`): `/grill-with-docs`, `/to-spec`, `/to-tickets`, `/implement`, `/implement-spec`, `/tdd`, `/code-review`, `/pr`, `/retro`, `/diagnosing-bugs`, `/triage`, `/wayfinder`, `/improve-codebase-architecture`, `/ask-matt`, entre otras. El router oficial para elegir skill es `/ask-matt`.

## Developer Commands

```powershell
# PostgreSQL en localhost:5433 (docker-compose.yml vive en api/)
cd api; docker-compose up -d --env-file ..\.env

# API
cd api; .\mvnw.cmd test                  # tests (requiere Docker)
cd api; .\mvnw.cmd spring-boot:run       # API en :8080 (perfil dev)

# Front
cd front; npm install
cd front; npm run dev
```

## Setup de hooks (una vez por clone)

```powershell
npm i -g lefthook    # binario global
lefthook install     # instala los hooks en .git/hooks
```

`lefthook.yml` define la verificación local del repo: `pre-commit` corre el nivel 1 (tests unitarios de API,
tests de front, typecheck) y `pre-push` corre los niveles 2+3 (suite completa de API con Testcontainers +
build de front). El `pre-push` **aborta si Docker no está corriendo**. El nivel 4 (pre-deploy) es manual:
ver [`docs/preprod-checklist.md`](docs/preprod-checklist.md).

# Política de commits y pushes

- **Los commits los hace el dev, manualmente, con `/commit`** — idealmente en una sesión de IA dedicada
  exclusivamente a eso, para revisar en el IDE qué ha modificado el agente. El alcance del commit lo
  controla el dev.
- **El agente nunca ejecuta `git commit` ni `git push`** en sesiones de trabajo: ni por iniciativa propia
  ni bajo orden explícita. Si el dev pide un commit durante una sesión de trabajo, el agente remite a la
  sesión dedicada con `/commit`.
- `--no-verify` solo se aplica cuando el dev lo pasa explícitamente a `/commit` (el comando muestra en su
  vista previa un banner con las verificaciones que se saltan). El agente nunca lo añade por su cuenta.
- Un push a `main` dispara el deploy a prod.

# Workflow del agente

El harness de OpenCode usa los agentes nativos por defecto + las skills de
[mattpocock/skills](https://github.com/mattpocock/skills) instaladas en `.agents/skills/`
(gestionadas con skills.sh, ver `skills-lock.json`). No hay agente planificador primario:
la disciplina del flujo vive en las skills.

## Flujo principal (idea → ship)

1. **`/grill-with-docs`** — entrevista que afina la idea y deja rastro (`GLOSSARY.md`, ADRs).
   **Entrada obligatoria para trabajo no-trivial** (features, refactors grandes). Fuera de un
   directorio de trabajo, usar `/grill-me` (stateless).
2. **`/to-spec` → `/to-tickets`** — spec publicada al tracker y troceada en tickets con
   dependencias declaradas.
3. **Ejecución**, según tamaño:
   - Por ticket: `/implement` con ventana de contexto fresca por ticket (`/clear` entre tickets).
   - Spec completa: `/implement-spec` — subagentes en paralelo sobre la frontera de tickets listos.
4. **`/tdd`** dentro de la implementación (rojo-verde-refactor, una slice vertical cada vez).
5. **`/code-review`** — revisión de dos ejes (Standards + Spec) del diff; **`/pr`** para el cuerpo del PR —
   como mínimo la estructura del repo [`.github/pull_request_template.md`](.github/pull_request_template.md);
   PRs grandes pueden añadir el visual de la skill (diff-sketch, Mermaid) dentro de "Qué cambia".
6. **`/retro`** — al cerrar una sesión, propone mejoras al entorno del agente (checks deterministas,
   estándares de código), no al código.

## Rutas de entrada (on-ramps)

- Bugs y peticiones acumulándose → **`/triage`** (solo para issues que no creaste tú).
- Bug difícil o regresión → **`/diagnosing-bugs`** → después `/retro`.
- Esfuerzo enorme y brumoso → **`/wayfinder`** (produce decisiones; entrega en `/to-spec`, nunca directo a `/implement`).

## Higiene de contexto

- Los pasos 1-2 van en una sola ventana de contexto sin compactar.
- Cada `/implement` arranca fresco, solo con su ticket y su spec.
- En límites de fase, `/compact` es el default; `/clear` solo si nada de lo anterior importa para lo siguiente.

## Mantenimiento

- `/improve-codebase-architecture` cada pocos días: encuentra oportunidades de simplificación
  que entran al flujo por `/grill-with-docs`.
- Ante la duda sobre qué skill usar: `/ask-matt`.

## Notas

- Las skills model-invoked (`tdd`, `code-review`, `pr`, `diagnosing-bugs`, `domain-modeling`,
  `codebase-design`, `research`, `prototype`, `writing-for-agents`) las alcanza el agente solo
  cuando la tarea encaja; también pueden invocarse manualmente.
- Si una skill referencia `gh` CLI o herramientas de Claude Code, usar el equivalente de este
  entorno (MCP github, tools nativas de OpenCode) según `docs/agents/issue-tracker.md`.

# Database

- PostgreSQL via Docker Compose: `docker-compose up -d`
- Port: 5433 (mapped from 5432)
- Credentials: `postgres:password`, DB: `flashcards_db`
- Migrations: Flyway (check `src/main/resources/db/migration`)
- V1-V9: shared across all profiles (`db/migration/`)
    - V1: incluye tabla `pending_registrations` (verificación de email — guarda SHA-256 del token opaco + datos del
      registro pendiente, TTL 24h)
    - V6: seed de datos de prueba (1 usuario `test_user` con 7 decks, ~83 cards, 5 sesiones, ~72 reviews)
    - V8: tabla `agent_tokens` (Agent Tokens opacos hasheados del agente IA del usuario, ver ADR-0006; sin scopes ni
      expiry — la revocación manual es el único control de vida útil; máx 5 activos por usuario)
    - V9: tabla `refresh_tokens` (refresh tokens opacos hasheados, familias, rotación/revocación, TTL deslizante 7d)
- V5 uses Flyway placeholders (`${ADMIN_USERNAME}`, `${ADMIN_EMAIL}`, etc.) resolved from each profile's YAML
    - Dev config: ver `.env.example` — variables inyectadas por el IDE vía `.env`

# Deployment Profiles

| Profile         | File                    | Purpose                               |
|-----------------|-------------------------|---------------------------------------|
| `dev` (default) | `application-dev.yaml`  | Local development with Docker Compose |
| `prod`          | `application-prod.yaml` | Full production                       |

See [`.env.example`](.env.example) for the full list with descriptions and defaults.
Required for `prod`: `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET_KEY`, `PWD_FINGERPRINT_SECRET`, `ADMIN_USERNAME`,
`ADMIN_EMAIL`, `ADMIN_PSW_HASH`, `ADMIN_ZONE`, `ALLOWED_ORIGINS`, `MAILEROO_API_KEY`, `MAILEROO_WEBHOOK_SECRET`,
`APP_URL`

# API Endpoints

## Security matrix

| Security level     | Matcher                                                                                                                      | Endpoints                                   |
|--------------------|------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------|
| `permitAll`        | `/auth/**`, `/unsubscribe/**`, `/webhook/**`, `/v3/api-docs/**`, `/swagger-ui/**`, `/actuator/health`, `/actuator/health/**` | Auth, Unsubscribe, Webhook, Swagger, Health |
| `hasRole('ADMIN')` | `/actuator/**` (non-health), `/admin/**`                                                                                     | Admin                                       |
| Agent Token        | `/mcp/**`                                                                                                                    | MCP Server                                  |
| `authenticated`    | All other requests                                                                                                           | Users, Agent Tokens, Decks, Cards, Reviews, Sessions |

> Refresh token is an opaque (non-JWT) random token stored hashed (SHA-256) in `refresh_tokens`, rotated on every
> refresh and revoked on logout/reset/password change (see ADR-0005). It is set as `httpOnly` cookie with
> `SameSite=None; Secure` (all profiles) — never in response body (`@JsonIgnore` on `AuthResponse.refreshToken`).
> Access tokens are JWT with mandatory `tokenType=ACCESS`; invalid/non-access tokens are ignored by the JWT filter.
> `JWT_SECRET_KEY` is validated at startup: it must be valid Base64 decoding to >= 32 bytes (fail-fast) and is cached.
> Unauthenticated protected requests return 401 `ProblemDetail`; authenticated without role returns 403 `ProblemDetail`.
> Login returns the same generic 401 (`Invalid Credentials`) for unknown users and wrong passwords.
> `/mcp/**` never accepts JWTs: `JwtAuthenticationFilter` skips that path and `AgentTokenAuthenticationFilter`
> rejects it with 401 `ProblemDetail` (missing header → `Agent Token Required`; malformed / unknown / revoked →
> `Invalid Agent Token`) before any tool can run. A valid token leaves the owner's `SecurityUser` in the
> `SecurityContext` for the MCP tools to resolve the acting user.
> Container `ASYNC`/`ERROR` re-dispatches of already-authorized requests (the app's async endpoints like the
> MCP SSE stream re-enter the chain without re-running the auth filters) are permitted via
> `dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)`; normal requests to `/error` remain
> `authenticated`.

## Auth Controller (`/auth`)

| Method | Path                    | Request                 | Response                       | Notes                                                                                                                                                 |
|--------|-------------------------|-------------------------|--------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------|
| `POST` | `/auth/signup`          | `RegisterRequest`       | `SignupResponse` (202)         | `@Valid`: username 4-50 chars, password 8-20 with complexity regex, valid IANA zone. Sends verification email. If an active pending matches email+username+password, rotates its token and resends; conflicting pendings return generic 202 without modification |
| `GET`  | `/auth/confirm`         | Query param `token`     | HTML page (200)                | Shows "Confirm Email" button (Thymeleaf)                                                                                                              |
| `POST` | `/auth/confirm`         | Form param `token`      | HTML page (200)                | Validates token (pending row lookup by SHA-256), creates user, shows result page (Thymeleaf)                                                          |
| `POST` | `/auth/login`           | `LoginRequest`          | `AuthResponse` (200)           | Authenticate via username/password; creates a new refresh session family. Unknown user and wrong password return the same generic 401 |
| `POST` | `/auth/refresh-token`   | Cookie `refresh_token`  | `AuthResponse` (200)           | Rotates opaque refresh token (strict reuse detection revokes family); 401 clears cookie                                                              |
| `POST` | `/auth/logout`          | Cookie `refresh_token` (optional) | `Void` (204)        | Revokes current session family and clears refresh cookie (idempotent)                                                                                 |
| `POST` | `/auth/forgot-password` | `ForgotPasswordRequest` | `ForgotPasswordResponse` (202) | Sends password reset email if account exists. Always returns 202 to avoid user enumeration; email send failures are logged (sync send, residual timing side-channel)                                     |
| `POST` | `/auth/reset-password`  | `ResetPasswordRequest`  | `ResetPasswordResponse` (200)  | Validates JWT, updates password and revokes all user refresh sessions. Token invalidated after use                                                    |

## User Controller (`/users/me`) — authenticated

| Method   | Path        | Request            | Response       | Notes                                |
|----------|-------------|--------------------|----------------|--------------------------------------|
| `GET`    | `/users/me` | —                  | `UserResponse` | Current user profile                 |
| `PATCH`  | `/users/me` | `PatchUserRequest` | `UserResponse` | Partial update (all fields optional) |
| `DELETE` | `/users/me` | —                  | `Void` (204)   | Permanently deletes own account      |

## Agent Token Controller (`/users/me/agent-tokens`) — authenticated

Agent Tokens (ADR-0006): credenciales opacas `fat_` + ≥256 bits aleatorios, guardadas solo como SHA-256; el valor en
claro se devuelve una sola vez, en la respuesta del POST de creación. Sin scopes ni expiry — la revocación manual es el
único control de vida útil. Máximo 5 tokens activos por usuario (los revocados no cuentan para el cap).

| Method   | Path                               | Request                   | Response                            | Notes                                                                                          |
|----------|------------------------------------|---------------------------|-------------------------------------|------------------------------------------------------------------------------------------------|
| `POST`   | `/users/me/agent-tokens`           | `CreateAgentTokenRequest` | `AgentTokenCreatedResponse` (201)   | Devuelve `{token (una vez), id, name, createdAt}`; el 6º token activo falla con 409              |
| `GET`    | `/users/me/agent-tokens`           | —                         | `List<AgentTokenResponse>` (200)    | Solo tokens activos: `{id, name, createdAt, lastUsedAt}` — jamás el valor ni el hash            |
| `DELETE` | `/users/me/agent-tokens/{tokenId}` | —                         | `Void` (204)                        | Revoca el token (idempotente); id desconocido o de otro usuario → 404 genérico (sin IDOR)       |

## MCP Server (`/mcp`) — Agent Token

Servidor MCP remoto embebido en la API (ADR-0006): cada usuario conecta **su propio agente** y actúa con su
identidad mediante Agent Tokens. Starter `spring-ai-starter-mcp-server-webmvc` **2.0.4** (línea 2.x construida
contra Boot 4.1; la 2.1.x arrastra Boot 4.2). Protocolo **STREAMABLE** explícito (SSE está deprecado), endpoint
`/mcp`, `type: SYNC`, capabilities **solo tools** (resources/prompts/completion desactivados), `instructions`
que describen el alcance (solo gestión de Decks/Cards).

- **Auth:** filtro `AgentTokenAuthenticationFilter` para `/mcp/**` (`Authorization: Bearer fat_…`, SHA-256 lookup,
  revocados rechazados); `JwtAuthenticationFilter` no procesa `/mcp/**`. La identidad llega a las tools vía `SecurityContext`.
- **Tools:** adaptadores finos sobre los servicios existentes (`DeckService`, `CardService`); validaciones y
  paginación idénticas a REST (keyset `pageSize` ≤ 100, tiebreaker `id`). Errores de negocio como error-content
  de la tool (`RuntimeException` → `CallToolResult.isError=true`), con semántica "not found" genérica sin IDOR.
- **Serialización:** las tools serializan con el `JsonMapper` de Jackson 3 del stack MCP (`tools.jackson`),
  no con el `ObjectMapper` de Boot — el de Boot no soporta `Instant` sin módulo jsr310 en este contexto.
- **Rate limiting:** bucket4j por usuario sobre las tool calls (`rate-limiter.mcp.per-minute`, env
  `MCP_RATE_LIMIT_PER_MINUTE`, default 60; compartido entre los Agent Tokens del usuario). Al agotarse el bucket la
  tool devuelve error-content claro de límite (nunca 500). Handshake y `tools/list` no consumen bucket.
- **lastUsedAt:** cada tool call con éxito actualiza `last_used_at` del Agent Token de forma throttled (máx. 1
  escritura/min por token, update condicional atómico en DB), visible vía `GET /users/me/agent-tokens`.

| Tool                                        | Parámetros                              | Notas                                                                          |
|---------------------------------------------|-----------------------------------------|--------------------------------------------------------------------------------|
| `list_decks(pageSize, lastId, cursorValue)` | `pageSize` ≤ 100, keyset sobre `createdAt` | Devuelve `{decks[], pagination{hasNext, lastId, cursorValue}}`; solo decks del dueño |
| `create_deck(name)`                         | nombre ≤ 100 (misma validación que REST) | Devuelve el deck creado (incl. `id`); duplicado → error-content "already exists" |
| `update_deck(deckId, name)`                 | nombre ≤ 100 (misma validación que REST) | Renombra solo decks del dueño; ajeno o inexistente → "Deck not found" genérico |
| `delete_deck(deckId)`                       | —                                       | Borra el deck y sus cards en cascada (acción referencial de DB); ajeno o inexistente → "Deck not found" genérico; devuelve `{deleted, id}` |

**Tools de Cards** (`CardMcpTools`, sobre `CardService`; ownership estricto y validaciones iguales a REST):

| Tool                                        | Parámetros                              | Notas                                                                          |
|---------------------------------------------|-----------------------------------------|--------------------------------------------------------------------------------|
| `create_cards(deckId, cards)`               | `cards` = 1-50 ítems `{front, back}`    | Bulk agent-friendly: inválidas (front >255, back >5000, blank) y fronts duplicados (en deck o en lote) se **saltan**; devuelve `{created[], createdCount, skippedCount}`; 0 o >50 → error claro "between 1 and 50"; ajeno o inexistente → "Deck not found" genérico. Carrera concurrente (front insertado entre el pre-check y el INSERT — el índice unique la detecta, Postgres aborta la transacción) → fallo atómico con mensaje de reintento, sin estado parcial. El record de entrada `CardInput` no lleva constraints en el schema a propósito: el validador de schema del SDK MCP rechazaría la llamada entera antes de que la tool pudiera saltar cards |
| `get_card(cardId)`                          | —                                       | Devuelve la card con `nextReviewDate`; ajena o inexistente → "Card not found" genérico |
| `list_cards(deckId, pageSize, lastId, cursorValue)` | keyset espejo REST (`nextReviewDate` ASC, tiebreaker `id`) | Solo cards de decks del dueño; ajeno → "Deck not found" genérico; devuelve `{cards[], pagination{hasNext, lastId, cursorValue}}` |
| `update_card(cardId, front?, back?)`        | ambos opcionales; front ≤255, back ≤5000 | Patch parcial (ambos null → sin cambios); duplicado → error-content; ajena o inexistente → "Card not found" genérico |
| `delete_card(cardId)`                       | —                                       | Borra la card (el historial de reviews se preserva, FK SET NULL) y recalcula `hasPendingCards`; ajena o inexistente → "Card not found" genérico; devuelve `{deleted, id}` |

- **Test seam:** `McpServerIntegrationTest` — cliente MCP SDK real (`HttpClientStreamableHttpTransport`) contra
  `/mcp` sobre la app completa con Testcontainers: handshake, `tools/list`, tool call OK (aislamiento entre
  usuarios, keyset), rechazos auth KO (raw HTTP con `ProblemDetail` exacto + cliente real sin token válido).

## Deck Controller (`/decks`) — authenticated

| Method   | Path              | Request                         | Response                     | Notes                                     |
|----------|-------------------|---------------------------------|------------------------------|-------------------------------------------|
| `POST`   | `/decks`          | `CreateDeckRequest`             | `DeckResponse` (201)         | Name max 100 chars                        |
| `PATCH`  | `/decks/{deckId}` | `PatchDeckRequest`              | `DeckResponse`               | Update deck name                          |
| `DELETE` | `/decks/{deckId}` | —                               | `Void` (204)                 | Deletes deck + all cards                  |
| `GET`    | `/decks`          | `CursorPaginationRequest`       | `Window<DeckResponse>`       | Paginated list of user's decks            |
| `GET`    | `/decks/due`      | `CursorPaginationRequest`       | `Window<DeckResponse>`       | Decks with cards due for review           |

## Card Controller (`/cards`) — authenticated

| Method   | Path                           | Request                         | Response                     | Notes                                     |
|----------|--------------------------------|---------------------------------|------------------------------|-------------------------------------------|
| `POST`   | `/cards/deck/{deckId}`         | `CreateCardRequest`             | `CardResponse` (201)         | front max 255 chars, back max 5000        |
| `PATCH`  | `/cards/{cardId}`              | `PatchCardRequest`              | `CardResponse`               | Update front/back                         |
| `DELETE` | `/cards/{cardId}`              | —                               | `Void` (204)                 | Permanently deletes card                  |
| `GET`    | `/cards/deck/{deckId}/pending` | `CursorPaginationRequest`       | `Window<CardResponse>`       | Cards due for review in a deck            |
| `GET`    | `/cards/deck/{deckId}`         | `CursorPaginationRequest`       | `Window<CardResponse>`       | All cards in a deck                       |
| `GET`    | `/cards/{cardId}`              | —                               | `CardResponse`               | Single card by ID                         |

## Review Controller (`/reviews`) — authenticated

| Method | Path                     | Request         | Response       | Notes                                                        |
|--------|--------------------------|-----------------|----------------|--------------------------------------------------------------|
| `POST` | `/reviews/card/{cardId}` | `ReviewRequest` | `CardResponse` | Quality 0-5 (0=blackout, 5=perfect) — SM-2 spaced repetition |

## Session Controller (`/sessions`) — authenticated

| Method | Path              | Request                   | Response                  | Notes                                                                 |
|--------|-------------------|---------------------------|---------------------------|-----------------------------------------------------------------------|
| `GET`  | `/sessions`       | `CursorPaginationRequest` | `Window<SessionResponse>` | Paginated study session history                                       |
| `GET`  | `/sessions/stats` | —                         | `UserStatsResponse`       | Aggregated stats (total reviews, accuracy rate, quality distribution) |

## Admin Controller (`/admin`) — `ROLE_ADMIN`

| Method   | Path                                  | Request                   | Response               | Notes                                   |
|----------|---------------------------------------|---------------------------|------------------------|-----------------------------------------|
| `GET`    | `/admin/users`                        | `CursorPaginationRequest` | `Window<UserResponse>` | All registered users                    |
| `GET`    | `/admin/users/{userId}/decks`         | `CursorPaginationRequest` | `Window<DeckResponse>` | Decks of a specific user                |
| `GET`    | `/admin/decks/{deckId}/cards`         | `CursorPaginationRequest` | `Window<CardResponse>` | Cards of a specific deck                |
| `GET`    | `/admin/cards/{cardId}`               | —                         | `CardResponse`         | Single card by ID                       |
| `DELETE` | `/admin/users/{userId}`               | —                         | `Void` (204)           | Permanently deletes any user            |
| `DELETE` | `/admin/decks/{deckId}`               | —                         | `Void` (204)           | Permanently deletes any deck            |
| `DELETE` | `/admin/cards/{cardId}`               | —                         | `Void` (204)           | Permanently deletes any card            |
| `POST`   | `/admin/users/notifications/{userId}` | —                         | `Void` (204)           | Triggers review reminder email manually |

## Unsubscribe Controller — `permitAll`

| Method | Path                         | Request           | Response        | Notes                                                     |
|--------|------------------------------|-------------------|-----------------|-----------------------------------------------------------|
| `GET`  | `/unsubscribe?token={token}` | Query param token | HTML page (200) | Unsubscribes user from review reminder emails (Thymeleaf) |

## Webhook Controller — `permitAll`, HMAC-verified

| Method | Path                | Request          | Response     | Notes                                                                                               |
|--------|---------------------|------------------|--------------|-----------------------------------------------------------------------------------------------------|
| `POST` | `/webhook/maileroo` | Raw JSON payload | `Void` (200) | Processes email delivery events; signature verified via `x-maileroo-signature` header (HMAC-SHA256) |

## Cursor Pagination (Keyset)

All list endpoints use keyset pagination via `CursorPaginationRequest` as query parameters:

| Parameter     | Type                 | Default               | Description                                 |
|---------------|----------------------|-----------------------|---------------------------------------------|
| `lastId`      | `Long`               | —                     | ID of last item from previous page (cursor) |
| `cursorValue` | `Instant` (ISO 8601) | —                     | Sort-field value of last item               |
| `pageSize`    | `Integer`            | `15` (max `100`)      | Items per page                              |
| `direction`   | `Sort.Direction`     | (depends on endpoint) | `ASC` or `DESC`                             |

Factory methods define default sort per endpoint:

- `forDecks()` — `createdAt` ASC
- `forCards()` — `nextReviewDate` ASC
- `forSessions()` — `startTime` DESC
- `forUsers()` — `createdAt` ASC

Secondary sort is always `id ASC` as tiebreaker.

# SM-2 Spaced Repetition Algorithm

The review system implements the SM-2 algorithm (Piotr Wozniak, 1987) with timezone-aware date normalization:

- **Quality:** 0 (blackout) to 5 (perfect). Quality `< 3` = fail, `>= 3` = pass.
- **Fail path:** `intervalDays = 1`, `repetitionCount = 0` (full reset). EF still updated.
- **Success path:** `n=0 → 1 day`, `n=1 → 6 days`, `n>=2 → round(interval × EF)`. Increments `repetitionCount`.
- **EF formula:** `EF' = EF + (0.1 - (5 - q) × (0.08 + (5 - q) × 0.02))`, clamped to minimum `1.3`.
- **Order:** Interval uses the **pre-update** EF (per SM-2 spec); EF is updated after interval calculation.
- **Next review:** `reviewMoment + intervalDays`, normalized to user's `startOfDay` hour in their IANA timezone.
- **Snapshot:** `CardReviewLog` stores quality, EF, interval, repetitionCount, and nextReviewDate **after** the review.
- **Orchestrator:** `ReviewService.review()` loads card with authorization, validates `nextReviewDate`, applies SM-2,
  persists `CardReviewLog`, updates `StudySession` metrics. Concurrent reviews produce HTTP 409 Conflict via `@Version`
  optimistic locking.

# Observability

- **Metrics:** Micrometer vía Spring Boot Actuator
    - Contadores, timers y gauges expuestos en `/actuator/metrics` y `/actuator/prometheus`
    - Métricas registradas: `decks.created.total`, `email.delivery.time`, `users.active.count`,
      `scheduled.tasks.failed.total`
- **Health checks:** `/actuator/health` (DB incluida)

# Notification System

- **Scheduler:** Cron `NOTIFY_CRON: 0 0 * * * *` (every hour), timezone-aware — sends at `NOTIFY_MIN_HOUR` (default 9
  AM) in each user's IANA zone
- **Threshold:** `NOTIFY_THRESHOLD_HOURS` (default 20h) minimum gap between consecutive notifications to the same user
- **Query:** JPQL `EXISTS` subquery finds users with decks containing cards due (`nextReviewDate <= now`)
- **Pending flags:** After processing, `DeckService.updatePendingFlagsForUsers()` updates `hasPendingCards` in
  `REQUIRES_NEW` transaction
- **Email client:** `MailerooClient` (maileroo-java-sdk 1.0.0) with 30s timeout, API key from `MAILEROO_API_KEY` env var
- **Retry:** `RetryTemplate` — 3 attempts, exponential backoff 2s→4s→8s (max 10s), only on `IOException`
- **Async path:** `@Async("mailExecutor")` — pool 1/2 core/max, queue 10
- **Sync path:** `sendReviewReminderSync()` — blocking, used by admin trigger (
  `POST /admin/users/notifications/{userId}`), re-throws as `RuntimeException`
- **Template:** Thymeleaf `templates/email/review-reminder.html` with `username` and `appUrl` variables
- **DB update inside retry:** `UserService.updateUserNotificationTimestamp(userId, now)` runs in `REQUIRES_NEW` inside
  the retry callback, so transient DB failures also get retried
- **Webhook rollback:** On `failed` event via `POST /webhook/maileroo`, `lastNotificationSent` is reset to `null` so the
  scheduler re-queues the user
- **Metrics tracked:**
    - `flashcards.email.delivery.time` — Timer, percentile histogram, SLA targets 500ms/1s/2s/5s
    - `flashcards.email.failed.total` — Counter, incremented after all retries exhausted

# Application Events

The project uses Spring's `ApplicationEventPublisher` with two async events:

| Event                     | Trigger                                               | Listener                                           | Executor                           | Phase                                       |
|---------------------------|-------------------------------------------------------|----------------------------------------------------|------------------------------------|---------------------------------------------|
| `UserLoginEvent`          | `AuthService.login()`                                 | `UserLoginEventListener.handleLastLoginUpdate()`   | `updateLastLoginExecutor` (1:1:10) | `@TransactionalEventListener(AFTER_COMMIT)` |
| `UserTimeZoneUpdateEvent` | `TimeZoneInterceptor` when `Time-Zone` header differs | `UserSettingsEventListener.handleTimeZoneUpdate()` | `systemEventsExecutor` (1:2:20)    | `@EventListener` + `@Transactional`         |

- **UserLoginEvent:** Published after successful login. Updates `lastLogin` via JPQL `UPDATE` in `REQUIRES_NEW`
  transaction (runs only if login tx commits).
- **UserTimeZoneUpdateEvent:** Published by `TimeZoneInterceptor` on `/reviews/**` (and by `AuthService.login` on
  `/auth/login`). `/auth/refresh-token` is not registered with the interceptor; the timezone updates after a new
  login (the frontend warns the user in Settings).
  Validates `Time-Zone` header (IANA), skips if unchanged. Listener validates zone, finds user, and `save()` only if
  zone actually differs.
- **Executor pools:** 4 named executors in `AsyncConfig`, all using `LoggingCallerRunsPolicy` (logs pool saturation then
  runs in caller thread).

# Common Issues

- Java 21 required (check `java.version` in pom.xml)
- Tests require Docker running for TestContainers
- Email service needs Maileroo API key (`MAILEROO_API_KEY`) in .env — see `.env.example`
- Metrics require `management.endpoints.web.exposure.include=metrics,prometheus` (ya configurado en todos los perfiles)
- Swagger UI only available in dev profile (disabled in prod for security)
- Malformed JSON or a missing request body returns 400 `ProblemDetail` (`Bad Request` /
  `Failed to read request`) via `GlobalExceptionHandler`.
- Rate limits apply to auth endpoints (login, register, refresh-token, logout) — configurable in `application.yaml`
  under `rate-limiter.auth.*` — and to MCP tool calls per user (`MCP_RATE_LIMIT_PER_MINUTE`, default 60, bound under
  `rate-limiter.mcp.per-minute`). `RateLimitingFilter` writes the 429 response directly (`ProblemDetail` +
  `Retry-After`); `TooManyRequestsException` has been removed. MCP exhaustion surfaces as tool error-content.
- Concurrent review on the same card produces HTTP 409 Conflict (optimistic locking via `@Version`). The client should
  retry the request.
- Filter execution order in the security chain: `AgentTokenAuthenticationFilter` → `JwtAuthenticationFilter` →
  `RateLimitingFilter` → `AuthorizationFilter` (all registered with `addFilterBefore(UsernamePasswordAuthenticationFilter.class)`;
  the last registered filter executes first — execution order is the reverse of registration order).
