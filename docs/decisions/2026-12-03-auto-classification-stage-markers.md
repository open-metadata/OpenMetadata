# Auto-classification stage markers carry only fixed labels and timing metadata

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** COL-9207 implementation owner
- **Guard:** `ingestion/tests/unit/utils/test_auto_classification_logging.py` (strict format and exception privacy); `ingestion/tests/unit/sampler/sqlalchemy/test_sample_budget.py` (SQL and sample privacy)
- **Related:** Collate #9207; OpenMetadata #39594

## Context

Auto-classification runs need paired DEBUG markers to locate slow stages, including
runs interrupted before completion. The outer ingestion log timestamp has only
seconds precision, so each marker needs its own millisecond timestamp.

## Decision

Each marker contains its phase (`start` or `end`), a fixed stage name, a UTC
millisecond timestamp, and an opaque operation ID shared by the pair. Only the end
contains `elapsed_ms`, measured with a monotonic clock after emitting its own start
and before formatting or emitting its own end. Enclosing stages include nested
marker costs. Payloads contain no entity names, SQL, configuration, sample values,
or exceptions. An interrupted process can leave an unmatched start.

Generated SQLAlchemy `Query.all()` remains one query-and-fetch stage. Custom SQL
retains separate execute and fetch stages; both paths use `sample_prepare` for
Python row processing. These durations measure client calls, which can include driver and connection
overhead.

## Consequences

Scripts can pair markers without depending on the outer log formatter or exposing
private workflow data. These workflow-specific markers are a short-term measure;
the intent is to replace them with structured stage logging shared across ingestion
workflows.
