# Auto-classification records safe loading warnings

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Ralph Myers (issue author)
- **Guard:** `test_catalog_skip_logging_on_each_page`, `test_skip_history_is_bounded_and_cleared`, `test_real_sdk_parsing_classifies_acct_num_beside_malformed_spi`
- **Related:** [OpenMetadata #34824](https://github.com/open-metadata/OpenMetadata/issues/34824)

## Context

The catalog SDK can skip invalid entities and continue through later pages.
Its default diagnostics can include raw inputs, including recognizer patterns.
Auto-classification operators need to see that part of the catalog could not be loaded.

## Decision

SDK skip logging stays enabled by default on every page. Auto-classification
opts out for its classification and tag listings. It emits entity-level
warnings and records them on the processor status, which saves the warning
count. A warning alone allows the run to finish successfully.

Each classification manager keeps the 256 most recently seen identifiable
skips. This covers repeats across pages and lookups while bounding memory for
managers reused across selections. A skip is reported again after eviction or
an explicit cache clear. Rows with no stable identity each produce a warning.

## Consequences

The run summary shows the count, and captured raw logs show which definitions
to review. Warning text contains a bounded catalog identity and a fixed
message. The count can include repeated skips once their identities leave
the history.
