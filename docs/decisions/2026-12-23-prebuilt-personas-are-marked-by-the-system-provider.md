# Prebuilt personas are ordinary personas with `provider: system`

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** UI team
- **Guard:** `PrebuiltPersonaIT`, `PrebuiltPersonaLayoutSeedTest`, `prebuiltPersonaSeed.test.ts`
- **Related:** ADR:2026-12-23-personas-pin-sub-menu-items-to-the-top-level

## Context
Personas ship with the product for the first time. The UI has to tell them from personas users
created, the server has to protect them, and an admin must be able to go back to what shipped after
customizing one. Roles and policies already solve the first two with `provider`.

## Decision
- A prebuilt persona is a seeded persona whose `provider` is `system`. A missing `provider` means a
  custom persona, so existing personas need no migration. Only seeding sets it: `createPersona` does
  not accept it, and an update that would mark a custom persona as `system` is rejected.
- The server refuses to delete it or to change its `provider`. The UI also offers no rename or
  description edit, but the API still accepts them, as for system roles. Users, teams and layout
  are editable as on any persona.
- Its layout is the same document every persona has, `persona.<fqn>`. A second seeded document,
  `personaDefault.<fqn>`, holds the layout as shipped. Reset copies the second over the first through
  the normal document API; nothing else writes to it.
- Assigning a team sets that team's existing `defaultPersona`, replacing the current one.
- `teams` on a persona is read-only: the teams whose default persona it is, derived from that relation
  when requested. It is never stored with the persona, `createPersona` does not accept it, and a value
  sent in an update is ignored.
- The list API filters with `provider` and `excludeProvider`, so each tab has correct pages and counts.

## Consequences
Shipping another persona takes one persona file, two layout files and an icon entry in the UI.
Seeding never overwrites, so changing a shipped layout reaches new installs only; existing installs
need a migration. A module the shipped sidebar does not list is visible by default, so adding an AI
module fails `prebuiltPersonaSeed.test.ts` until the layout lists it. If a customer already has a
persona with a shipped name, theirs is kept as a custom one and ours is not added. Its layout is
seeded apart from it, so if theirs has no saved layout it picks up the shipped one.
