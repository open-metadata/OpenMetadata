# Lineage is stored as edge facts beside the relationship row

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `LineageArchitectureTest`, `LineageTablesCopyMigrationIT`, `LineageFactsIT`, `FactDifferenceTest`, `SourceCodesTest`, and `openmetadata-ops.sh check-lineage` on a running installation
- **Related:** ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order, ADR:2026-11-11-a-data-migration-carries-its-own-logic, ADR:2026-12-24-a-lineage-batch-states-what-it-replaces

## Context

Lineage is one `entity_relationship` row for each pair of assets, with everything about the edge in
one JSON value. Two pipelines that feed the same pair overwrite each other, column mappings can only
be searched by reading every edge, and names go stale when a container moves.

## Decision

1. **An edge is stored as facts.** A fact is what one source said, last, about one pair through one
   pipeline: `lineage_edge` is unique on from, to, pipeline and source. Column mappings are rows of
   `lineage_column_edge`, and a column is named by its path inside its asset.
2. **In 2.2 the relationship row stays the truth, and the tables are what is read**
   (ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables). Writes compare with the row, and
   `lineage.readTables=false` goes back to reading it and search. Every write to a lineage row
   states the same change to `LineageWriter` in the same transaction. They agree when:
   - a pair with no row has no fact;
   - a pair with a row has a fact with the row's source and pipeline that says what the row says.
     Other facts of the pair are what the row could not hold.
   `ChildAssets` rows count other edges and are not facts.
3. **What a write replaces** is decided in `FactDifference` and nowhere else:
   - a report replaces what the same source said about the pair before;
   - a connector also replaces a fact stored as Manual by a bot, or with no source;
   - an edit changes the fact the person was shown, and a mapping it removes leaves every fact. A
     `PATCH` is an edit. So is a `PUT` by a person that keeps the source the edge was shown with,
     because the UI saves an edit by sending the whole edge.
4. **Who drew a Manual edge is stored** (`UNATTRIBUTED` or `MANUAL`), from the authenticated caller
   and not from the `updatedBy` a client can send. Facts of one pair rank: a person's, then the
   connector seen last.
5. **The numbers of `LineageSource` are the stored format.** They are never reused or changed.
6. **`lineage_change` names the assets whose neighbours changed**, not the edge: an edge that is
   gone cannot say what it joined. It is written before anything reads it, so that during a later
   rolling upgrade an older server's writes are already in it. It keeps one hour.
7. **A column or table is added in the release that keeps it correct.** `lineage_node` holds an
   asset's name and deleted flag, which a rename, a delete and a restore keep up to date. Its service
   is the first part of its name. Its domains are not here: a count reads them where they are stored.

The 2.2.0 migration fills the tables. Copying, repairing and checking are one operation
(`LineageRowCopier`): make the tables say what the rows say, and report what differed.
It reads the rows in pages of at most 500 rows and 8 MB of JSON. The limit on size is the one that
matters: an edge between two tables of 5,000 columns is close to 1 MB, and takes tens of times that
in memory while it is compared.

## Consequences

- A changed edge costs about 1 to 2 ms more to write, and an unchanged one up to 1 ms.
- The upgrade copies about 1,500 small edges a second on MySQL and 2,500 on PostgreSQL. With wide
  tables the column mappings decide: about 12,000 a second. 26,000 edges with 3 million mappings took
  three to four minutes and fit a 512 MB heap.
- Deleting is slower in proportion to the edges that go: removing a table with 10,000 consumers took
  19 seconds instead of 3.
- An older server that still writes during a rolling upgrade, or `lineage.writeTables: false`, leaves
  the tables behind. Run `check-lineage --repair` afterwards.
- Code that writes or deletes an `UPSTREAM` row itself must call `LineageStores.writeTables`.
- Revisit point 2 in the release that removes the old rows: the tables are then the truth.
  `LineageArchitectureTest` lists the classes that still read or write them, and fails when a new
  one starts to. The rows can go when the list is empty.
