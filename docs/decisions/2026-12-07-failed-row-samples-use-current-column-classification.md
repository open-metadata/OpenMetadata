# Failed-row samples use current column classification

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Accepted issue #37485 implementation plan
- **Guard:** FailedRowsSamplePolicyTest, TestCaseResourceIT and
  SystemResourceIT#test_failedRowsPiiCertification
- **Related:** #37485

## Context

Failed-row samples contain output column names and rows of values. The saved values can outlive a
source column. An unmatched name provides no classification evidence after a sensitive column is
removed. Some producers also emit computed fields and diagnostic markers that have no source
column. TableDiff values can come from either comparison table.

## Decision

For restricted readers, show a value only when its output name resolves to one current, plain
column. Mask a sensitive, ambiguous or missing column, including saved values from a removed plain
column. Load classification from tag usages stored on the current table and its columns,
including glossary-derived tags and certification labels hidden by presentation settings. A
sensitive table masks every value. Sensitivity inherited from the schema, database or service is
outside this policy.

Restricted reads use one repeatable-read catalog snapshot for the saved sample, test settings,
source tables and their classification tag usages. Glossary derivation uses the existing cached
propagation preference, which is read outside that snapshot. Reads inside an existing
repeatable-read or serializable transaction join it. A weaker enclosing transaction masks every
sampled value because it cannot provide that snapshot. Authorized API readers receive the saved
values. Alerts use the restricted
view. If the test-definition relationship is absent or its reference cannot be resolved, the
shared restricted reader masks every saved value, including diagnostic markers. Alert event
creation retains its separate metadata hydration requirements.

Apply the same current-name rule to Custom SQL results. An unmatched alias, aggregate or constant
is masked. An alias that matches a plain column remains readable, even when the query selected a
different sensitive source. Existing uploads cannot establish arbitrary SQL provenance.

For the built-in system TableDiff, load both current tables and show data only when both possible
sources are plain. Use the existing `table2` setting. When a nonempty alternate comparison key list
is configured, classify all possible keys together because the producer does not preserve a
reliable positional mapping. Missing source metadata, uncertain mappings, conflicting parameters
and source overrides mask the affected data. Normal matching keys use individual column checks.

Preserve only the exact strings `+` and `-` in a unique first `diffType` field when both tables
resolve and are plain at table level, neither has a colliding source column, and every marker is
valid. The signs drive row coloring in the UI.
The ordinary current-name rule applies when the definition is not the built-in system TableDiff.

Judge existing samples by current names and comparison settings. If a sensitive column or table
is replaced by a plain one under the same name, or a TableDiff comparison is changed, an old value
can become readable under its new match. These are accepted limits of the current-name rule.
Ordinary test relinks also reinterpret saved values using the current source, without execution
provenance. Sample replacement and clearing follow the existing lifecycle.

Store and read samples as `TableData` with output column names and rows. Validate the saved shape
when reading it. Sample classification applies at read time.

## Consequences

Fresh plain samples remain useful. Unknown computed outputs are masked, while the bounded TableDiff
markers remain available for row colors. Current-name checks provide no history or execution
provenance. Test Library's existing conservative capture guard continues to limit sampled output.
The public API, authorization model and producer contract carry no new fields or permission.
