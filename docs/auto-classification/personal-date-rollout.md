# Personal-date default rollout and rollback

`PersonalDateRecognizer` is an OpenMetadata predefined builtin. It admits actual dates
only with personal-date context. Generic `DateRecognizer` and custom spaCy DATE_TIME
rules keep their generic behavior. No existing asset labels are changed.

Fresh `PII.NonSensitive` uses PersonalDateRecognizer and spaCy NRP/LOCATION. On upgrade,
only the exact released B/C Date/spaCy pair with explicit system ownership is converted.
The pair's UUIDs, absent IDs, feedback exceptions and audits survive. The spaCy context
is retained exactly, including its absence in B. Edited/disabled rules, missing slots,
markerless rules, duplicates and naming collisions are preserved and diagnosed. Tag
classification flags and priority are preserved, including disabled tags. Missing affected
slots stay absent on later startups. Other tags retain their existing seed healing.

## Rollout

1. Back up raw stored tag JSON and the old/new package versions. Retain each affected
   before pair, tag ID/FQN, IDs or their absence, array positions and the committed after
   pair. Treat feedback as sensitive metadata; keep backups in approved storage.
2. Install a compatible worker package/image that can deserialize the new enum and run
   the builtin. Old workers can fail parsing the **whole tag**, even if its new rule is
   disabled. Confirm server/worker major/minor compatibility through the supported
   deployment procedure; enum support alone does not establish package compatibility.
3. Enter server maintenance and stop **all old-version server replicas before activating
   the first new server**. Do not run old/new server replicas together across seed
   activation. An old server can reinsert the old DateRecognizer by name.
4. Start the new server. Inspect converted/skipped reason logs; compare raw stored
   defaults, GET `/v1/tags/{id}?fields=recognizers`, and tag search `_source`. Compare IDs,
   full feedback lists, configs, order and own classification flags. Test synthetic
   operational timestamps, DOB values and numeric IDs through the supported classifier.
5. Inspect the durable search retry queue and warnings. Seed conversion commits before
   search refresh; search failure does not revert the database. Existing retry processing
   rereads current data. A later no-op startup does not guarantee repair. Use the supported
   search reindex operation for the affected tag type or the existing locator-based
   `SearchRepository.updateEntity(EntityReference)` maintenance path, then verify GET and
   `_source` converge. An unavailable search repository or failed retry enqueue is explicit
   outstanding work; do not declare rollout healthy from DB state alone.

If logs report `mixed_version_default_collision`, stop the old server replicas and
inspect the two date entries against backups and current administrator changes. The
server preserves both rules and does not automatically delete either. Repair only after
identifying the unintended entry and preserving its current exceptions and metadata.

Personal column/path context follows normalized whole-token field names: `dob_updated_at`
and a real mapping `{dob: {updated_at: value}}` retain protective DOB context. A sibling
`{dob: null, created_at: value}` does not. Free text requires a personal label adjacent to
the particular date in its own clause or key-value pair. Serialized nested JSON carries
only adjacent text labels, not parsed ancestry: `{"dob":{"updated_at":"2024-01-01"}}`
does not inherit the real mapping's DOB path. Relative and localized date recall remains
limited by the underlying supported date parsers/models.

## Guarded rollback

Rollback is an operator-reviewed affected-entry restoration under maintenance. It is
not a whole-tag reset and never removes existing labels or feedback.

1. Quiesce administrator, feedback and classification writers. Keep compatible workers
   until the final all-tag scan succeeds. Back up **current** raw JSON, including disabled
   and soft-deleted tags. Use the forward backup to identify B versus C; never infer a
   before template from the current release's seed.
2. Locate each converted pair by tag identity and preserved recognizer UUIDs. Where IDs
   were absent/null, require that absence to remain exact and require unique unambiguous
   entry names, positions and the recorded pair. Missing, reordered/ambiguous or deleted
   entries require manual review; never recreate them automatically.
3. Require both current detection policies, presentation and explicit system ownership
   to equal their recorded after policies, normalizing only the documented schema
   defaults in `json/recognizer-upgrades/README.md`. Ignore exceptionList and runtime audit
   fields in this equality, but preserve their **current** values. A changed threshold,
   language, entities, context, target, presentation, enabled/ownership flag, collision or
   missing entry blocks automatic restoration. Tag disabled/classification flags are
   not grounds for resetting them and remain current.
4. Work from a deep copy of the latest raw row. Restore only the date entry's name,
   displayName, description and config name from its before entry. Restore only the
   spaCy supportedEntities list from that same before entry. Keep current exceptionList,
   UUID/absence, version, updatedAt, updatedBy and every other field, including unrelated
   edits/deletions/rules/order and all tag flags. Do not replace whole recognizer objects
   from an old backup. B's missing context must stay missing; C retains its original
   context. Obtain an operator review of this exact delta.
5. Apply through a controlled transaction with a latest locking read and full-content
   CAS, using the exact raw snapshot as the predicate. A conflict requires re-reading and
   repeating the guards; no version-only check or unguarded fallback. Invalidate entity
   caches and refresh search after commit using current entity locators. Verify API and
   search convergence, including feedback added after upgrade.
6. **Immediately before downgrade, with writes still quiesced, scan every stored tag
   configuration for `recognizerConfig.name == PersonalDateRecognizer`.** Include every
   classification, custom/renamed/edited/disabled rule and soft-deleted tag. Default-pair
   restoration alone is insufficient. Any remaining new enum blocks downgrade until
   explicitly resolved with its owner. Save the scan result and reviewed resolution.
7. Only after a clean scan and search verification may the operator downgrade servers
   and workers through the supported compatible-version procedure and resume writes.

This runbook does not authorize production changes. Validate it first against owned
synthetic data on the designated development/test instance. Build, persisted-upgrade,
search-outage and product-flow evidence must be recorded separately from pure transforms.
