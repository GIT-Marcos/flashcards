# Domain Docs

How the engineering skills should consume this repo's domain documentation when exploring the codebase.

## Before exploring, read these

- **`GLOSSARY.md`** at the repo root (single context — no `GLOSSARY-MAP.md` in this repo).
- **`docs/adr/`**: read ADRs that touch the area you're about to work in.
- **`doc/`**: design documents of the modules — `doc/api/` (backend, incl. `SDD.md`), `doc/front/` (frontend). Read the ones for the module you touch.

If any of these files don't exist, **proceed silently**. Don't flag their absence; don't suggest creating them upfront. The `/domain-modeling` skill (reached via `/grill-with-docs` and `/improve-codebase-architecture`) creates them lazily when terms or decisions actually get resolved.

## File structure

Single-context repo:

```
/
├── GLOSSARY.md                        ← lenguaje del dominio (creación lazy)
├── docs/
│   ├── adr/                           ← decisiones arquitectónicas (0001-slug.md, ...)
│   └── agents/                        ← config del agente (tracker, labels, este doc)
└── doc/
    ├── api/                           ← diseño del backend (SDD.md, planes)
    └── front/                         ← diseño del frontend
```

## Use the glossary's vocabulary

When your output names a domain concept (in an issue title, a refactor proposal, a hypothesis, a test name), use the term as defined in `GLOSSARY.md`. Don't drift to synonyms the glossary explicitly avoids.

If the concept you need isn't in the glossary yet, that's a signal: either you're inventing language the project doesn't use (reconsider) or there's a real gap (note it for `/domain-modeling`).

## Flag ADR conflicts

If your output contradicts an existing ADR, surface it explicitly rather than silently overriding:

> _Contradicts ADR-0002 (csrf-security), but worth reopening because…_
