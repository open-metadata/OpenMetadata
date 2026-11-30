# Personal dates use a dedicated default recognizer

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (record the accepted personal-date implementation and rollout contract)
- **Deciders:** Auto-classification maintainers and issue owner
- **Guard:** `TagPersonalDateUpgradeTest`, `TagPersonalDateUpgradeIT`, `test_personal_date_recognizer.py`, `test_tag_processor_integration.py`; `reviewer` for deployment and rollback procedure
- **Related:** [Issue #33503](https://github.com/open-metadata/OpenMetadata/issues/33503), [PR #33678](https://github.com/open-metadata/OpenMetadata/pull/33678), [rollout and rollback](../auto-classification/personal-date-rollout.md)

## Context

An operational timestamp is a real date but does not establish personal information.
Filtering dates in the generic analyzer would also change deliberately generic custom
rules. Existing installations may have edited or removed the shipped recognizers, and
older workers cannot deserialize the new predefined recognizer name.

## Decision

`PersonalDateRecognizer` owns personal-date policy. Replace only the system date rule
on fresh `PII.NonSensitive`, and remove only `DATE_TIME` from that tag's system spaCy
rule. Retain the NonSensitive tag and sensitivity mapping, generic `DateRecognizer`,
custom spaCy DATE_TIME behavior and existing applied labels. The generic analyzer transports sample
metadata and orchestrates recognizers without imposing personal-date policy.

A candidate must be an actual validated date. Personal meaning comes from normalized
whole-token column names, the leaf's own mapping-key ancestry, this recognizer's own
configured personal terms, or a personal label beside that particular date in its own
clause or key-value pair. Context from another date, row, sibling key or recognizer
cannot qualify it. Bare `start_date` and generic date/time wording do not qualify.
Protective DOB ancestry remains meaningful in a real mapping such as
`{dob: {updated_at: value}}`; serialized JSON text receives adjacent-label treatment,
without inferred parsed ancestry. Original sample text, spans and recognizer identity
are preserved. Supported Python runtimes must retain the bounded ISO date contract.

For persisted NonSensitive tags, atomically convert only the exact released B/C
Date/spaCy pair with explicit system ownership and no new-name collision. Preserve
UUIDs or their absence, current feedback exceptions, audits, unrelated data, spaCy
context and tag flags. Edited, disabled, removed, duplicated, markerless or ambiguous
rules remain untouched. Missing affected slots stay absent across future startups;
NonSensitive is never automatically re-enabled. Other tags retain their seed healing.
The transition rereads the locked raw row and uses full-content compare-and-swap,
invalidates caches after a successful write and refreshes search after commit.
Search failure remains visible and repairable without repeating an unguarded DB write.

Install compatible workers before activating the new seed, verifying supported
server/worker version compatibility. Stop every old server replica before starting
the first new server; old replicas can reinsert the broad DateRecognizer by name.
Follow the linked rollout procedure and verify database, API and search agreement.

Rollback requires maintenance, quiesced writers and operator review. Restore only
recorded affected-entry policy fields after checking the current pair against the
recorded post-upgrade policy, preserving current feedback, identity, audits and all
unrelated data. Apply the guarded change against the latest locked full raw snapshot,
then invalidate caches and refresh search. Immediately before downgrade, scan every
stored tag configuration, including custom, disabled and soft-deleted entries, for
remaining `PersonalDateRecognizer` values. Any remaining value blocks downgrade until
resolved explicitly; default-pair restoration alone is insufficient.

## Consequences

Operational dates lose date-derived PII evidence while personal dates remain
NonSensitive. Custom generic rules keep their configured behavior. Conservative
upgrade handling preserves administrator intent at the cost of leaving ambiguous
installations for review. Rollout requires coordinated compatible workers and server
maintenance, and rollback requires recorded before/after pairs and a complete enum
scan. Parser/model availability still bounds localized and relative date recall.
