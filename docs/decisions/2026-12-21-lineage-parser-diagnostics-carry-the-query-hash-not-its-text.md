# Lineage parser diagnostics carry the query hash, not the query's text

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Omni connector contributors, ingestion reviewers
- **Guard:** `ingestion/tests/unit/lineage/test_lineage_parser_logging.py`
- **Related:** #38500, ADR:2026-12-07-omni-sql-tile-tables-link-only-when-every-eligible-prefix-agrees

## Context
`LineageParser` parses SQL that users wrote: view definitions, query logs, dashboard tiles. Its debug line
before parsing printed the raw query, since the masked copy only exists after parsing. Its failure paths
logged parser exception messages and tracebacks, which quote the offending SQL. Comparison and identifier
debug lines on the join path printed tokens that can be literals, and the masker's own failure paths did the
same. Masking before handing SQL to the parser is not an answer: it changes table references (a BigQuery
project like `my-project-123`) and has to know every dialect's literal syntax.

## Decision
- `LineageParser` and the query masker never log query text, comparison or identifier tokens, or exception
  messages. They log the query hash and may log table, column and alias names.
- An exception is logged as its type and stack frames (`exception_frames`), never its message.
- `query_parsing_failure_reason` names the parser that failed and the exception type only, so callers can
  log or raise it as is.

## Consequences
Debugging a parse failure starts from the query hash: find the query in its source system rather than in the
ingestion log. A new log line in the parser or masker must follow the same rule; revisit only with a
redaction step that is proven not to leak literals.
