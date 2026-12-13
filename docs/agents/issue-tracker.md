# Issue tracker: GitHub

Issues y specs de este repo viven como GitHub issues en `GIT-Marcos/flashcards`.
Todas las operaciones se hacen con las **tools MCP de github** — el CLI `gh` no está instalado en este entorno.

## Conventions

- **Create an issue**: `tools.github.issue_write` con `method: "create"`, `owner: "GIT-Marcos"`, `repo: "flashcards"`.
- **Read an issue**: `tools.github.issue_read` con `method: "get"` (también `get_comments`, `get_labels`, `get_sub_issues`, `get_parent`).
- **List issues**: `tools.github.list_issues` (filtros `labels`, `state`). Búsqueda semántica: `tools.github.search_issues`.
- **Comment on an issue**: `tools.github.add_issue_comment`.
- **Apply / remove labels**: `tools.github.issue_write` con `method: "update"` y `labels` (la lista completa de reemplazo — lee primero las actuales con `issue_read` `method: "get_labels"`).
- **Make an issue a sub-issue of a parent**: `tools.github.issue_write` `method: "create"` con `parent_issue_number`, o `tools.github.sub_issue_write` (`method: "add"` / `"remove"` / `"reprioritize"`; `sub_issue_id` es el database ID, no el `#number`).
- **Blocking**: las dependencias nativas de issues de GitHub **no están disponibles vía este MCP**. Fallback oficial: una línea `Blocked by: #<n>, #<n>` al inicio del body del hijo. Un ticket está desbloqueado cuando todos sus blockers están cerrados.
- **Close**: `tools.github.issue_write` `method: "update"`, `state: "closed"`, `state_reason: "completed" | "not_planned" | "duplicate"`.

File issues only into this repo (`GIT-Marcos/flashcards`). Never file into `mattpocock/skills`.

## Pull requests as a triage surface

**PRs as a request surface: no.** _(Este repo no trata PRs externos como feature requests; `/triage` lee este flag.)_

## When a skill says "publish to the issue tracker"

Create a GitHub issue.

## When a skill says "fetch the relevant ticket"

Read it as in **Read an issue** above.

## Wayfinding operations

Used by `/wayfinder`. The **map** is a single issue with **child** issues as tickets.

- **Map**: a single issue labelled `wayfinder:map`, holding the Notes / Decisions-so-far / Fog body.
- **Child ticket**: an issue linked to the map as a GitHub sub-issue (see **Make an issue a sub-issue of a parent**). Labels: `wayfinder:<type>` (`research`/`prototype`/`grilling`/`task`). Once claimed, the ticket is assigned to the driving dev.
- **Blocking**: see **Blocking** under Conventions.
- **Frontier query**: list the map's open sub-issues (`issue_read` `method: "get_sub_issues"`) with no assignee and no open blocker, in map order; the first wins.
- **Claim**: `issue_write` `method: "update"` con `assignees: ["GIT-Marcos"]`, la primera escritura de la sesión.
- **Resolve**: comment the answer, close the issue, then add a context pointer under the map's `## Decisions so far` heading.
