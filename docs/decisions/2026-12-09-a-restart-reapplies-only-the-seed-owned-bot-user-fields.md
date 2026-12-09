# A restart re-applies only the seed-owned fields of a bot user

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** author and backend reviewers of open-metadata/OpenMetadata#37502
- **Guard:** `BotUserSeedTest` (a restart with the seed a bot was created from writes nothing; a
  restart re-applies each seed-owned field and keeps the rest); `BotUserSeederIT` (a restart keeps
  the bot's teams and version, and a changed seed keeps its teams)
- **Related:** open-metadata/OpenMetadata#37499, open-metadata/OpenMetadata#37502,
  ADR:2026-11-12-seeded-bot-display-name-is-reapplied-on-every-start,
  ADR:2026-11-03-seeded-policies-are-not-reset-on-startup

## Context

Every start seeds the bot users from `json/data/botUser/*.json`. Seeding built a new `User` from
the seed and wrote it with a PUT. A PUT replaces the whole user, and the seed carries no teams, so
every start removed each bot's team memberships, wrote a new version and reindexed the bot and its
teams. Personas, domains, profile and description were reset the same way.

Skipping the write when "nothing changed" needs to know what the seed changes. A separate list of
compared fields would have to track the fields the seed sets, and a field added to one but not the
other fails silently on existing installs only.

## Decision

`BotUserSeeder.applySeed` is the one definition of what a bot user seed owns: `displayName`,
`isBot`, `isAdmin` (false) and the roles. Seeding applies it in both cases:

- **No stored bot:** the bot is created from the seed, with `applySeed` plus the fields set on
  creation only (name, email, the impersonation grant).
- **Stored bot:** the stored bot, read with every field a write carries, with `applySeed` applied.
  When that equals the stored bot and the bot has a token, nothing is written. Otherwise the result
  is written back whole, so every field the seed does not own keeps its stored value.

Roles count as equal when they name the same roles by id.

## Consequences

- A restart with an unchanged seed writes nothing: no version, change event or reindex.
- A changed seed (a new role, a renamed bot) reaches existing installs on their next start without
  touching the bot's teams.
- An admin's edits to fields the seed does not own (teams, description, personas, domains,
  profile) survive restarts. Before this record a restart reset them.
- A new seed-owned field is added to `applySeed` only. A field left out of it reaches neither new
  nor existing installs, so the omission shows on the first test of the seed.
- Revisit if a seed must own a field whose stored form differs from what a read returns; the
  equality check would then see a change on every start.
