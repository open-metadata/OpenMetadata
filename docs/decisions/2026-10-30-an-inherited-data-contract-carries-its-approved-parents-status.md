# An inherited data contract carries its approved parent's status

- **Status:** Accepted
- **Revisions:** v1 2026-10-30 (initial); v2 2026-12-08 (results re-checked only on change, removed with their parent, keyset paging, one Run now job per schema contract, rules re-evaluated in memory, long names)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `DataContractInheritanceIT.aTableInheritsOnlyAnApprovedSchemaContract`, `DataContractResourceIT.testTableKeepsSchemaContractStatusAfterValidationGivesItAnEmptyContract`, `DataContractResourceIT.testTableKeepsRejectedStatusOfItsEmptyContractOverSchemaContract`, `DataContractValidationAppIT.assetsInheritTheApprovedStatusOfTheDataProductContract`, `DataContractValidationAppIT.tablesInheritingASchemaContractAreValidatedIntoOneStoredContract`, `DataContractValidationAppIT.laterRunsStillApplyTheInheritedRules`, `DataContractValidationIT.testRunNowOnASchemaContractValidatesEveryTableItGoverns`, `DataContractValidationIT.testRunNowOnASchemaContractSkipsTablesThatDidNotChange`, `DataContractValidationAppIT.aTableEditedBackWithinOneSessionIsStillReChecked`, `DataContractValidationAppIT.aTableWithAVeryLongNameGetsAContractForItsResults`, `DataContractResultsContractNameTest`, `DataContractValidationAppIT.aLaterRunLeavesAnUnchangedTablesResultAloneAndReRunsAChangedOne`, `DataContractValidationAppIT.deletingTheSchemaContractRemovesTheResultsContractsOfItsTables`, `DataContractValidationAppIT.movingTheSchemaContractOutOfApprovedRemovesTheResultsContractsOfItsTables`, `DataContractValidationAppIT.aResultsContractGivenRulesOfItsOwnIsKeptWhenTheSchemaContractGoes`, `DataContractValidationAppIT.anAssetRemovedFromItsDataProductLosesItsResultsContractOnTheNextRun`, `ResultsContractFreshnessTest`, `ContractTab.test.tsx`, `ContractDetail.test.tsx`
- **Related:** #36658, supersedes ADR:2026-10-19-a-table-inherits-its-schemas-approved-data-contract

## Context
ADR:2026-10-19-a-table-inherits-its-schemas-approved-data-contract gave an entity with only an
inherited contract a `Draft` copy, so the contract's rules would not be enforced on it. Only an
approved parent is ever inherited, so every table under an approved schema showed its contract as
Draft: unreviewed and not in force. Stewards and consumers read that as the contract not applying.
Running validation on such a table stores an empty Draft contract to hold its results, and the
table then showed Draft again, without the parent's description.

## Decision
`DataContractRepository.getEffectiveDataContract` resolves the parent contract as before: the
entity's single Data Product's contract when it is **Approved**, otherwise, for a table, its
database schema's contract when it is **Approved**. The two are never merged with each other.

- An entity with only an inherited contract gets a copy with the **parent's status** (Approved).
  When the parent stops being Approved, the entity inherits nothing.
- The entity's own contract is merged over the parent: own fields win, rules are unioned, and
  inherited parts are flagged `inherited`. An own contract with **no rules or terms** of its own
  and status **Draft** or **Unprocessed** (the empty contract validation stores) reads with the
  parent's status. A status someone set on it, such as Rejected or In Review, is kept. Without a
  description of its own it reads with the parent's.
- `GET /v1/dataContracts/entity` is a read-only view. Writes diff against the stored contract
  (`GET /v1/dataContracts/{id}`): the UI's edit form and merge import load it first.
- The header shows the inherited icon only on the parent's copy (`inherited`). An own contract that
  only holds results shows the icon on each inherited part (terms, SLA, security, each rule), not
  in the header: the view cannot tell it from an own contract the user created without rules.
- A schema contract governs the tables it is inherited by, and is validated on them: the Data
  Contract Validation app validates every such table on each run, and Run now on an approved
  schema contract validates them in the background after the schema itself. A table with no
  contract of its own gets one to hold its results, as validating a Data Product asset already
  did. Tables are read 100 at a time per schema; a table in a Data Product with an approved
  contract is left to that contract.
- The app, and Run now on a schema contract, re-check a contract that only holds an asset's
  results when something it depends on changed after its latest result: the asset, the parent contract, or (for a table) its schema,
  whose owners and tags the table inherits. A parent with an SLA is re-checked every run, since
  freshness depends on time, and every result is re-checked once it is older than 7 days, which
  also catches changes those timestamps cannot see (a changed owner team, a changed column
  profile). Timestamps can lag the entity: edits one user makes within a session are merged
  into one version, and when they cancel out the entity keeps its old `updatedAt` although a
  result was recorded in between. So a result the timestamps call current is also checked
  against the parent's rules as they evaluate now, in memory, and re-run only when the failing
  rules differ. An unchanged catalog writes no new results. Run now on a single table always
  validates it. While a Run now job for a schema contract is queued or running, another click on
  that contract does not queue a second one (per server).
- A contract that only holds an asset's results (unreviewed status, no rules or terms of its own)
  is deleted when its asset stops inheriting a contract: in the background when the parent
  contract is deleted or leaves Approved, and on the app's next run when the asset leaves the
  Data Product or schema. One a user gave rules, terms, a status, a description, a display
  name, owners or reviewers is kept.
- The app and the cleanup page contracts and tables by keyset without a total; a count on every
  page grows with the square of the catalog (10k tables in one schema: 110 counts over 1.1M rows
  per run).
- A results contract is named `<parent contract> - <asset>`, cut to the 256-character name column
  with a short hash of the full name when longer, so an asset with a long name still gets one.
- A contract lookup by entity id is indexed (`idx_data_contract_entity_entity_id`, 2.1.2), so the
  per-table work above does not grow with the number of stored contracts.
- System jobs read a Data Product's assets from search with a system scope
  (`SystemReason.INHERITED_FIELD_SEARCH`), as an asset query with no caller always meant;
  ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope made a missing caller fail, which
  left the app validating no Data Product asset while reporting success.

## Consequences
An approved schema or Data Product contract shows as Approved, and as inherited, on every asset it
governs, before and after validation, and every such asset is checked on each app run and by
Run now on the parent. Each
governed table gets one stored contract to hold its results, and loses it when it stops inheriting
a contract. A run costs a few indexed reads per governed asset and writes results only for the
assets that changed, so it grows linearly with the catalog; the first run after a schema contract
is approved validates every table once. The view and the stored contract
can differ in status and description, so
any client that patches a contract must read the stored one. `RuleEngine` applies a contract's
semantics when the effective status is Approved; no write path enables that enforcement today. If
one does, an approved parent contract is enforced on every asset that inherits it, which is the
intent of approving it.
