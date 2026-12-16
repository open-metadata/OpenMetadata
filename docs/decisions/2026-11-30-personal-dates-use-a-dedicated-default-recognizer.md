# Personal dates use a dedicated default recognizer

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (record the dedicated personal-date recognizer)
- **Deciders:** Auto-classification maintainers and issue owner
- **Guard:** `PersonalDateRecognizerMigrationTest`, `PersonalDateRecognizerMigrationIT`, `test_personal_date_recognizer.py`, `test_tag_processor_integration.py`
- **Related:** [Issue #33503](https://github.com/open-metadata/OpenMetadata/issues/33503), [PR #33678](https://github.com/open-metadata/OpenMetadata/pull/33678), ADR:2026-11-11-a-data-migration-carries-its-own-logic

## Context

An operational timestamp is a real date but does not establish personal information.
Filtering dates in the generic analyzer would also change deliberately generic custom
rules. Existing installations store editable recognizer configurations on their tags.

## Decision

`PersonalDateRecognizer` owns personal-date policy. The shipped `PII.NonSensitive`
date rule selects this implementation through `recognizerConfig.name` and displays
“Personal Date Recognizer.” Its stored rule name stays `DateRecognizer`, which lets
ordinary seed reconciliation identify the existing slot and retain administrator
settings. The same separation between a rule name and its predefined implementation
already supports the language-specific credit card rules.

Remove `DATE_TIME` from this tag's seeded spaCy entity list, retaining `NRP` and
`LOCATION`. The generic analyzer orchestrates the configured recognizers. Generic
`DateRecognizer` remains available for configured generic date rules, and custom
spaCy rules retain their configured entity lists.

A candidate must be an actual validated date. Personal meaning comes from normalized
whole-token column names, this recognizer's own configured personal terms, or a personal
label beside that particular date in its own clause or key-value pair. Context from
another date, row, sibling field or recognizer cannot qualify it. Bare `start_date` and
generic date/time wording do not qualify. Name normalization and personal-date policy
belong to this recognizer.

Native mappings use the existing preprocessing, which analyzes their values. A key
such as `dob` by itself supplies no personal context. Serialized JSON remains text,
so `{"dob":"1990-04-12"}` supplies an adjacent label while
`{"dob":null,"created_at":"2025-01-01"}` does not. Original sample text, spans and
recognizer identity are preserved. Supported Python runtimes retain the bounded ISO
date contract.

A native 2.2.0 data migration updates the saved `PII.NonSensitive` defaults on MySQL
and PostgreSQL. It replaces the stock date implementation in place and independently
removes `DATE_TIME` from the stock spaCy entity list. It retains rule UUIDs, feedback,
thresholds, enabled flags, custom presentation, unrelated fields and ordering.
Custom detector configurations and ambiguous duplicate slots are preserved. The
migration uses the tag's indexed FQN hash and the standard run-once migration step.
Ordinary startup seed reconciliation continues to restore missing system rules.

Use a matching ingestion package that supports the new predefined recognizer.
An older worker can skip a whole tag when its model cannot read the new enum value.
Search documents use the existing upgrade reindex procedure.

## Consequences

Operational dates lose date-derived PII evidence while personal dates remain
NonSensitive. Existing applied labels retain their assignments. Installations with
custom detector configurations retain those choices. Parser/model availability
continues to bound localized and relative date recall.
