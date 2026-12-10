---
description: Painless scripts sent to Elasticsearch/OpenSearch — values in params, no blank source, null-safe, every propagation type × operation covered and engine-tested
paths: "**/search/**/*.java,**/searchIndex/*BulkSink.java,**/jdbi3/*Repository.java,**/util/LineageUtil.java,openmetadata-integration-tests/src/test/java/org/openmetadata/it/tests/*Propagation*IT.java"
---

# Search scripts (Painless)

A script that fails to compile is never cached, and every attempt still spends a token of the
node's compile-rate limit. OpenSearch keeps that limit per script context (75 per 5 minutes;
`update` covers single-document, bulk and by-query updates). Elasticsearch, by default, keeps one
limit for every context (150 per 5 minutes), search-time scripts included. Once it is spent, every
script not already cached is refused until tokens refill. Failed compiles do not show in the
`compilations` stat; watch `compilation_limit_triggered`.

An update-by-query compiles its script only at the first matching document. With
`wait_for_completion=false` the submit always succeeds and a compile error appears only in the
task result; with no matching documents a broken script never compiles and the task reports success.

## Every script

- **Values in `params`.** Build the source from constants, field paths and closed-set values (an
  enum name, a boolean). Ids, FQNs, names, timestamps and anything a user typed go in `params`: an
  inlined value makes every call a new compilation. Keep the number of distinct sources small.
- **Two read paths carry a source the server did not write:** the `script` of a search-settings
  aggregation and the `script` of a `bucket_selector` in an aggregation query. Do not add a third,
  and never on a write.
- **Never send a blank source.** Check with `isBlank()`; `nullOrEmpty(" ")` is false and `" "` does
  not compile. Check before sending: a compile error in an update-by-query with more than one
  slice can leave the task `completed: false` indefinitely on both engines (intermittent; observed
  on OpenSearch 3.10.1 and Elasticsearch 9.3.0; `_cancel` does not end it), so the task result
  cannot be relied on to report it.
- **Null-check what the script dereferences**, in the script itself, even when the query filters on
  that field (`MissingFieldGuardScriptTest`). A script error on one document stops that
  update-by-query (or that slice) even with `conflicts=proceed`; documents already written stay
  written.
- **Log the script source, never its `params`.**

## Scripts joined from fragments (inherited-field propagation)

- **Check the joined source before every submit.** Each fragment adds a separator, so a change
  whose fragments produced nothing leaves `" "`. Skip it with `isBlank()` at the submit site
  (`SearchRepository.hasScript`), never with `nullOrEmpty`.
- **Every `PropagationType` answers all three operations** (add, update, delete). A new type, or a
  new arm, adds all three; prefer a `switch` expression with no `default` arm so the compiler
  enforces it (java.md: enum → `switch` expression). Only `EXTERNAL_HANDLER`, and an
  `ENTITY_REFERENCE` delete with no old value, yield nothing (so the joined source can be blank).
- **An arm reads only the value its operation guarantees:** add the new value, update both, delete
  the old one, null-safe. A cleared field is recorded as a delete, so add and update always carry
  a new value.
- **A fragment may be joined with itself:** declare `def` variables inside the fragment's
  conditional block (`if (ctx._source.x != null) { def ... }`), never at the top level, where a
  second copy fails with "variable [...] is already defined". Painless rejects a bare `{ }` block
  and a constant condition such as `if (true)`.

## Tests

- Unit tests pin the source each type × operation produces. The service module has no Painless
  engine, so they prove nothing about compilation.
- A change to a fragment adds or extends an `*IT` in `openmetadata-integration-tests` that runs it
  against the engine, with a parent that has a matching child in each child index. A parent without
  children never compiles the script, and the task reports success.

## Background writes and failures

- A synchronous update-by-query goes through `UpdateByQueryReconciler` with its replay-safety flag
  (ADR:2026-10-09-synchronous-update-by-query-retries-version-conflicts).
- A `wait_for_completion=false` write either keeps its task id and has its outcome read, as
  `SearchRepository.propagateToEntityChildren` does through `InheritedFieldPropagationCheck`, or
  says at the call site why best effort is acceptable. Which writes are checked is recorded in
  ADR:2026-11-03-a-failed-background-propagation-is-replayed; changing that set revises it.
- Classify a failure by error type across the task error's `causedBy` chain (a finished sliced task
  reports the first failing slice there, the rest under `suppressed`), never by message text and
  not by HTTP status alone. A refused compile is `circuit_breaking_exception`
  (HTTP 429) on top on OpenSearch, but `general_script_exception` (HTTP 400) caused by
  `circuit_breaking_exception` on Elasticsearch, and HTTP 400 for a single-document `_update` on
  both: a status-only check treats it as permanent.
- A finished task whose chain holds `script_exception` without `circuit_breaking_exception` is
  logged and not replayed; a refused compile is replayed.

## Refactors

- Before replacing a script path, pin each field × operation output, decide whether each pinned
  output is correct, and run each against a real engine.
