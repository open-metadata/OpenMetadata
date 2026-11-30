# Released NonSensitive date templates

These are the exact DateRecognizer and SpacyRecognizer entries, in seed order, from
`openmetadata-service/src/main/resources/json/data/tags/piiTagsWithRecognizers.json`:

- B: `1.11.0-release`, commit `8e3c37314e19ccbde4bdc06b6e21c25b19069194`.
- C: `1.12.3-release`, commit `6dc3f39fff21d1fca4abe792dde839c5dfa2b969`.

They live outside `json/data/tags/` so initialization cannot treat them as active seeds.
The v1132 cleanup shipped in the available 2.0 releases changes neither pair.
Date-only 1.10 rows are intentionally outside this pair transition. Normal v1110
migration installs the pair; an anomalous Date-only row is preserved for inspection.

Policy equality expands only omitted `enabled=true`, `confidenceThreshold=0.6`,
`target=content`, and predefined `supportedLanguage=en`, `context=[]`. Explicit
nulls are ambiguous and are preserved. Ownership must explicitly be true. All other
policy and presentation fields, array order and unknown fields participate in equality.

UUID, version, updatedAt, updatedBy and exceptionList are excluded from policy equality
and copied exactly. The schema supplies recognizer version 0.1 and empty exceptions
on typed materialization. Seeds omit these fields and IDs; v1110's direct JSON list
write can preserve absent IDs. Conversion neither requires nor synthesizes IDs for
present entries and preserves absent/null metadata and complete feedback objects.
