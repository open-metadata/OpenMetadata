# Database auto-classification prefetches one sample and batches NLP within a column

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** User-approved implementation plan
- **Guard:** `test_classification_workflow.py`, `test_tag_scoring.py`
- **Related:** #39687

## Context

Database sampling and per-value NLP parsing run sequentially. Bounded prefetch and batched inference reduce waiting without adding model copies.

## Decision

Database auto-classification uses one sampling thread and keeps at most one next table in flight while the current table is classified and written. Discovery, classification and writing remain on the main thread in source order. The sampler uses a separate catalog client. Pending sampling stops before that client closes. Storage, messaging and workflows with classification disabled retain sequential execution.

Tag analysis processes sample values in chunks of at most 50, parsing distinct uncached values with Presidio `process_batch` in the same process. This includes single values and column names. The per-column memo retains its first 500 language/value pairs. Original sample order, duplicate evidence, language selection and recognizer filtering are preserved.

## Consequences

Sampling can overlap classification without sharing a catalog session or adding model copies. One next sample and at most 50 temporary NLP artifacts bound additional retained work. The chunk size limits inference memory while amortizing spaCy pipeline overhead. Fatal discovery errors propagate immediately and can leave the current sample unwritten. Shutdown waits for an active sampling query to finish because a Python thread cannot interrupt a running connector call.
