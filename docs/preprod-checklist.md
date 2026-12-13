# Checklist pre-deploy (nivel 4 — manual)

> Los niveles 1-3 corren automáticamente vía lefthook (`pre-commit` = nivel 1; `pre-push` = niveles 2+3).
> Este checklist cubre lo que **solo puede validar un humano** antes de un despliegue importante a prod.
> Ejecutarlo **antes del merge a main** (el deploy se dispara desde `main`). Secciones 1-5 pre-merge, 6 post-deploy.

## 0. Prerrequisitos

- [ ] Docker corriendo
- [ ] Working tree limpio y push verde (el `pre-push` completó la suite L2+L3)
- [ ] Commit vía `/commit` en sesión dedicada (diff revisado en el IDE)

## 1. Suite E2E

- [ ] Ejecutar `/e2e-test` (Docker Compose + API + 13 tests curl)
- [ ] Informe: 13/13 en verde, o warnings entendidos y aceptados

## 2. Regresiones de dominio (contra la API local, perfil dev)

- [ ] Review concurrente de la misma card → **409 Conflict** (el cliente reintenta)
- [ ] Review cerca de medianoche en zona no-UTC → `nextReviewDate` normalizado a `startOfDay` del usuario (SM-2)
- [ ] Rate limit en auth: exceder el límite de login → **429**, y no bloquea a usuarios legítimos
- [ ] `POST /webhook/maileroo` con firma HMAC-SHA256 inválida → rechazado
- [ ] Notificaciones: el scheduler no duplica emails (umbral 20h) — solo si se tocó el sistema de notificación
- [ ] Refresh token: cookie `httpOnly` + `SameSite=None; Secure`, **nunca** en el body de respuesta

## 3. Perfil prod

- [ ] Arrancar con el perfil `prod` y TODAS las env vars obligatorias: `DB_URL`, `DB_USER`, `DB_PASSWORD`,
      `JWT_SECRET_KEY`, `PWD_FINGERPRINT_SECRET`, `ADMIN_USERNAME`, `ADMIN_EMAIL`, `ADMIN_PSW_HASH`,
      `ADMIN_ZONE`, `ALLOWED_ORIGINS`, `MAILEROO_API_KEY`, `MAILEROO_WEBHOOK_SECRET`, `APP_URL`
- [ ] `/actuator/health` → `UP`; Swagger UI **desactivado**; `/actuator/**` (no-health) exige `ROLE_ADMIN`
- [ ] Si el cambio toca cifrado de API keys: ensayar la rotación
      (`API_KEY_ENCRYPTION_SECRET_V2` + `KeyReEncryptionRunner`) en staging antes de prod

## 4. Dependencias (si el cambio actualiza librerías)

- [ ] `/check-updates --security-only` — sin CVEs críticos o aceptados explícitamente

## 5. Migraciones (si hay `V9__*.sql` o cambios en V1-V8)

- [ ] La migración se prueba contra una **copia real de datos de prod** (el seed de V6 y datos existentes
      no rompen las constraints nuevas)
- [ ] Flyway aplica limpio desde cero (L3 ya lo valida en Testcontainers, pero la copia real es la prueba
      de compatibilidad de datos)

## 6. Post-deploy

- [ ] `GET /actuator/health` en prod → `UP`
- [ ] Smoke de un flujo crítico en prod (login + review)

## 7. Flujo de despliegue

- [ ] Push (el `pre-push` ejecuta L2+L3 una última vez)
- [ ] PR `dev` → `main` y merge (el deploy se dispara desde `main`)
