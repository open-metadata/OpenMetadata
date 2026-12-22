# A setting is stored only if the settings read maps it back to its type

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Shailesh Parmar
- **Guard:** `SystemResourceIT#test_profilerConfiguration_refusesUnknownMetricAndRecoversFromAStoredOne`
- **Related:** Issue #40511, PR #40630, ADR:2026-11-23-a-settings-write-that-fails-is-thrown

## Context
`PUT /system/settings` stored a `profilerConfiguration` holding an unknown metric (`MEAN`). Every
read maps a stored row to its Java type through `SettingsRowMapper.getSettings`, so that one row
then failed every read. `GET /system/settings` returned an empty list, hiding every setting, and
every later write of the setting failed with a 500, so no API call could repair it. Only some
setting types were validated on write, and a type with no case in the mapper was stored the same
way.

## Decision
- Every settings write maps the JSON it is about to store back through
  `SettingsRowMapper.getSettings`, in `SystemRepository.prepareSettingForUpdate`, which API writes,
  administration commands, seeds and reconciled deployment values all pass through. A value that
  does not map, including a `SettingsType` with no case there, is refused with a 400 and not stored.
- A `SettingsType` can be written only once `SettingsRowMapper.getSettings` has a case for it.
- `GET /system/settings` skips and logs a stored row that no longer maps, instead of failing or
  emptying the list. A database error is no longer turned into an empty list.
- `PUT /system/settings` reads the stored row as raw JSON, so a valid value overwrites one that no
  longer maps.

## Consequences
What reads cannot use can no longer be stored, so one bad value cannot hide every setting. Adding a
`SettingsType` takes a case in `SettingsRowMapper.getSettings` before anything can write it. A row
stored before this rule is not migrated: `GET /system/settings/{name}` still answers 204 for it and
`PATCH` still fails on it, and a `PUT` repairs it. Revisit if a setting must be stored that the
server never reads.
