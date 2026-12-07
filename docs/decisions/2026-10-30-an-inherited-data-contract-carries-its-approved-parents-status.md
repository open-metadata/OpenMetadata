# An inherited data contract carries its approved parent's status

- **Status:** Accepted
- **Revisions:** v1 2026-10-30 (initial)
- **Deciders:** Governance (OpenMetadata)
- **Guard:** `DataContractResourceIT.testTableInheritsApprovedSchemaContract`, `DataContractResourceIT.testTableKeepsSchemaContractStatusAfterValidationGivesItAnEmptyContract`, `DataContractResourceIT.testTableKeepsRejectedStatusOfItsEmptyContractOverSchemaContract`, `DataContractValidationAppIT.assetsInheritTheApprovedStatusOfTheDataProductContract`, `DataContractValidationAppIT.tablesInheritingASchemaContractAreValidatedIntoOneStoredContract`, `DataContractValidationAppIT.laterRunsStillApplyTheInheritedRules`, `DataContractResourceIT.testRunNowOnASchemaContractValidatesEveryTableItGoverns`, `ContractTab.test.tsx`, `ContractDetail.test.tsx`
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
- A contract lookup by entity id is indexed (`idx_data_contract_entity_entity_id`, 2.1.2), so the
  per-table work above does not grow with the number of stored contracts.
- System jobs read a Data Product's assets from search with a system scope
  (`SystemReason.INHERITED_FIELD_SEARCH`), as an asset query with no caller always meant;
  ADR:2026-12-01-search-and-rdf-reads-enforce-explicit-access-scope made a missing caller fail, which
  left the app validating no Data Product asset while reporting success.

## Consequences
An approved schema or Data Product contract shows as Approved, and as inherited, on every asset it
governs, before and after validation, and every such asset is validated on each app run and by
Run now on the parent. Each
governed table gets one stored contract to hold its results; when the parent contract stops being
Approved, those stay behind as the tables' own Draft contracts. The view and the stored contract
can differ in status and description, so
any client that patches a contract must read the stored one. `RuleEngine` applies a contract's
semantics when the effective status is Approved; no write path enables that enforcement today. If
one does, an approved parent contract is enforced on every asset that inherits it, which is the
intent of approving it.
