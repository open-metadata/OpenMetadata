# OKF markdown surfaces low-cardinality values, inferred FK cardinality, and JSON sample keys

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial), v2 2026-12-23 (category value permissions)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `AIContextMarkdownTest`, `TableCardinalityProfileIT`
- **Related:** #40934

## Context

MCP clients and LLM agents consume `/context?format=markdown` (rendered by `AIContextMarkdown`) to
write SQL without exploratory round-trips. Three gaps repeatedly caused SQL generation errors:
agents guessed enum casing/values when low-cardinality distributions were hidden, guessed join
multiplicity when foreign keys lacked a declared `relationshipType`, and guessed JSON/JSONB object
keys when sample rows were truncated at 120 characters. Because these rules define the markdown
output contract and rely on judgment-call caps, they need a durable record in the tree.

## Decision

1. **Low-cardinality Data Profile `Values` column:**
   - Category labels are observed data values and require `ViewSampleData` on the profiled table.
     Profile responses retain the distribution counts and percentages when labels are withheld,
     so profile readers can access aggregate statistics without access to sample values.
   - The `Data Profile` table adds a `Values` column only when at least one profiled column has
     `0 < distinctCount <= 15` and a non-empty `cardinalityDistribution.categories` list.
   - At most `15` values are emitted, joined within a `160`-character budget at whole-value
     boundaries (appending `, …` — or `…` if even the first value exceeds the budget — outside code
     spans so a value is never cut mid-backtick).
   - A synthetic `"Others"` bucket is omitted when `categories.size()` disagrees with an integral
     `distinctCount`; when `categories.size() == distinctCount` (as produced by the profiler's
     exact-domain threshold for `<= 20` distinct values), a real `"Others"` category is preserved.
   - Observed strings are formatted with CommonMark multi-backtick code spans so literal backticks
     and surrounding spaces are preserved verbatim, with `\r`/`\n` escaped for single-line table
     safety.

2. **Foreign-key cardinality inference:**
   - A declared `ForeignKey.relationshipType` always wins and renders as ` (<type>)`.
   - Undeclared foreign keys render as:
     - `[1:1]` when the FK columns equal the table's primary key or a single column carries a
       `PRIMARY_KEY`, `UNIQUE`, or `NOT_NULL_UNIQUE` constraint.
     - `[1:1 observed in profile]` when the FK is a single column, `Observability` has no sample
       configured (`profileSample == null` and `profileSampleType == null`), and the column profile
       reports `uniqueProportion == 1.0`. The label is intentionally hedged because `TableProfile`
       does not carry `profileQuery` or partition-filter flags, so empirical profile uniqueness is
       never presented as a schema-enforced constraint.
     - `[N:1]` otherwise (the default when no uniqueness evidence is available).

3. **Observed JSON sample keys:**
   - Under `Sample Data`, columns typed as JSON (`dataTypeEnum == JSON` or `dataType` containing
     `json`, case-insensitive) emit an `**Observed JSON keys (non-exhaustive):**` list extracted
     from stored sample rows (JSON objects, strings starting with `{`, or maps).
   - Extraction walks nested objects to depth `2`, capped at `25` keys and `300` rendered
     characters per column at whole-key boundaries, formatted with CommonMark code spans.

4. **Exact-first column resolution:**
   - Lookups across constraints, primary keys, column profiles, and sample-data headers match exact
     column names first and fall back to case-insensitive matching only when the lowercase name is
     unambiguous across the table's columns, so case-distinct quoted columns (e.g. `id` vs `ID`)
     never share uniqueness or sample-key evidence.

## Consequences

Agents receive bounded, parse-safe enum literals, join hints, and JSON paths directly in OKF
markdown without overflowing context windows. Changing any label (`[1:1]`, `[1:1 observed in
profile]`, `[N:1]`), cap (`15`, `160`, `25`, `300`, depth `2`), or the `profileSample == null`
criterion is a contract change and requires amending this record.
