# Context Health settings declare their defaults in the schema

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial) · v2 2026-12-18 (conflict judging and search caps)
- **Deciders:** Shreyansh Verma
- **Guard:** `SystemResourceIT.contextHealthSettingsBelowTheSchemaMinimumAreRefusedWithoutAHook`,
  `SystemResourceIT.contextHealthConflictCapsAcceptZeroAndRefuseValuesOutsideTheirBounds`
- **Related:** open-metadata/openmetadata-collate#9386, ADR:2026-12-15-a-settings-type-can-register-a-validate-and-after-save-hook, ADR:openmetadata-collate/2026-12-10-context-health-analysis-runs-as-a-clustered-cron-job

## Context

Collate reads `contextHealthSettings` through `/v1/system/settings` every time it runs the analysis
or serves a page, often before an administrator has saved anything. Each field it reads needs a
value from the start. Keeping those values in Collate code as well as in the schema would mean two
copies to drift apart, and the UI and the settings form would not see Collate's copy at all.

## Decision

`openmetadata-spec/.../configuration/contextHealthSettings.json` is the only place these defaults
live. The generated class starts with them, and Collate keeps no copy:

| Field | Default | Bound |
|---|---|---|
| `schedule` | `0 2 * * *`: daily at 02:00, read in UTC | a valid cron, checked by Collate's validate hook |
| `fixThresholds.minConversations` | 20 | at least 1 |
| `fixThresholds.minUsers` | 3 | at least 1 |
| `conflicts.maxJudgedPerRun` | 500 | 0–5000 |
| `conflicts.maxSearchedPerRun` | 5000 | 0–100000 |
| `privacy.sampleVisibility` | `ADMINS` | `ADMINS` or `NOBODY` |
| `surfaces` | `[]` | names Collate defines |

- **Thresholds:** a fix is proposed only when the evidence comes from at least 20 conversations
  and 3 distinct users, so one user's habits cannot produce a fix on their own. A threshold of 0
  would propose a fix with no evidence, so the minimum is 1.
- **Sample visibility:** sample questions are users' own words, so only admins see them unless an
  admin turns them off for everyone.
- **Schedule:** once a day, at a low-traffic hour.
- **Conflict caps:** each bounds one run's conflict step, and 0 turns that work off. The judge
  costs about 0.0125 to 0.0235 credits a pair, so 500 pairs is about 6 to 12 credits a night
  while a backlog drains; 5,000 searches cover the design's scale of about 7,500 definitions in
  two runs. The maxima, 5,000 pairs and 100,000 definitions, bound what an admin can ask of one run
  (ADR:openmetadata-collate/2026-12-16-context-health-finds-conflicting-definitions-and-judges-each-pair-once).

`sampleVisibility` is an inline enum without a `javaType`, because the Java generator starts a
field at its default only for an enum it generates itself.

`PUT` and `PATCH /v1/system/settings` check a value against these bounds before storing it, as
they do for the search and glossary settings, so a server without Collate's hook refuses a
threshold below 1 too.

## Consequences

- Changing a default is a schema change here, and Collate and the UI pick it up from the
  generated code.
- A stored or submitted threshold of 0 is now refused. No release has shipped these settings, so
  no stored row needs a migration.
