# Agent access via MCP

The project's direction is that the system does **not** integrate AI: each user brings their own
AI agent (their model, their keys, their MCP client), and the system only exposes authenticated
**Tools** for it. We therefore embed a remote MCP server (Spring AI MCP server webmvc starter,
STREAMABLE protocol) in the API, authenticated with per-user **Agent Tokens** — opaque,
SHA-256-hashed, revocable credentials sent as `Authorization: Bearer`, following the pattern
already proven by refresh tokens. All AI reasoning happens in the user's agent; the system makes
no LLM calls and stores no AI provider keys.

This decision retires the server-side **AI Generation** feature (backend calls to LLM providers
using user-stored, AES-256-GCM-encrypted provider keys), including the API-key encryption scheme
that ADR-0001 introduced. ADR-0001 is deleted along with that feature (the removal task covers
it); git keeps its history.

## Considered Options

- **OAuth 2.1 (canonical MCP auth for remote servers)** — rejected: it requires running an
  authorization server (dynamic client registration per the MCP auth spec), too much surface for
  a single-maintainer project. Agent Tokens work with every CLI/desktop MCP client and are the
  pattern the codebase already trusts.
- **Local stdio MCP server** — rejected: requires distributing and maintaining a runtime binary,
  excludes web-based MCP clients, and still needs a credential against the REST API.
- **Keep server-side AI Generation alongside MCP** — rejected: it is the inverse pattern
  (the system calls the LLM), contradicts the minimal-AI-integration direction, and had no
  frontend consumers.

## Consequences

- Migrations are rebased freely (no consumers beyond the developer; DB may be reset): the V8 slot
  is repurposed from `user_api_keys` to `agent_tokens` instead of adding a drop migration.
- The system stores no AI provider keys and makes no LLM calls; reintroducing any system-side AI
  requires a new ADR.
- Agents can act only through the exposed tools (Decks/Cards CRUD); Reviews and account
  management stay out of the MCP surface by design.
- The rate limit for MCP tool calls is configurable via environment variable, mirroring the
  auth-endpoint limits.
