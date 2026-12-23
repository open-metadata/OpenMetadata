# Pandas data quality regex tests use RE2 with a bounded pattern length

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata contributors
- **Guard:** `ingestion/tests/unit/observability/data_quality/validations/test_pandas_regex.py`
- **Related:** #41605

## Context

Data quality test authors control the regex used to search dataframe values. A backtracking
engine can spend exponential time on a single non-matching value. Compilation also needs a
resource bound because the pattern itself is untrusted.

## Decision

Use the RE2 engine for pandas regex counts, dimensional validation and failed-row sampling.
RE2 bounds compilation memory and performs searches in linear time in the input length.
Limit expressions to 4096 characters to keep compilation inputs small while allowing complex
data quality patterns. Invalid, unsupported and oversized expressions abort validation.

## Consequences

Pandas regex tests follow RE2 syntax, including its character-class and anchor semantics.
Expressions using backreferences or lookaround assertions need to be rewritten in RE2 syntax.
