# A test-case write is authorized as a create or as an update of the stored test case

- **Status:** Accepted
- **Revisions:** v1 2026-10-30 (initial); v2 2026-12-09 (an update is checked with the owner and tag operations it performs, against the stored test case, on PATCH, PUT, CSV and ODCS)
- **Deciders:** data quality backend
- **Guard:** `TestCaseCreateOrUpdateAuthorizationIT`
- **Related:** #36581, #36590, #39573, #39595, ADR:2026-10-24-any-authorization-honours-an-explicit-deny

## Context

`PUT /v1/dataQuality/testCases` checked one request set whether it created or updated: EditTests on
the table, or Create or EditAll on a context that loads the test case by name. Once `ANY` evaluated
every request (ADR:2026-10-24-any-authorization-honours-an-explicit-deny), that lookup ran for a test
case that did not exist yet and a non-admin PUT of a new test case answered 404. The same sets were
also copied into the ODCS contract import, and had drifted from PUT once.

## Decision

- **Creating** a test case (POST, a PUT of an FQN that does not exist, an ODCS import) needs
  CreateTests on the table OR Create on the test case, checked against the request.
- **Updating** an existing test case needs EditTests on the table OR Create or EditAll on the stored
  test case, looked up by its stored FQN.
- PUT decides which by looking the FQN up first. PUT and `ODCSTestCaseWriteGuard` build both sets
  from `TestCaseWriteAuthRequests`, so they cannot differ.

### v2

- **Updating** is checked with EditAll plus the owner and tag operations the update performs
  (EditOwners, EditTags, EditGlossaryTerms), on PATCH, PUT, CSV import and ODCS import. A Deny rule
  on one of those operations refuses the update.
- Those requests are evaluated against the **stored test case**, not the parent table, so
  conditional rules (`isOwner()`, `matchAnyTag(...)`, `hasDomain()`) read the test case.
- The write uses the version that was authorized. PATCH checks that version before applying the
  patch, and PUT and CSV carry it through the repository update. A conflicting version fails with
  412 before a CSV row can rewrite tags. Restoring and updating a soft-deleted case commit together.
- ODCS retains existing links when a planned update conflicts or the parent has a deletion lock.
  A successful import with skipped rules returns their count in `X-OpenMetadata-Skipped-Quality-Rules`.
- A CSV row keeps the stored direct owners (the format has no owner column) and authorizes tag
  removals, because a row replaces the direct tags.
- The owner operation follows what the repository writes: a bot PUT onto a test case that already
  has direct owners keeps them and discards the owners it sent (`EntityUpdater.updateOwners`), so it
  needs no EditOwners for them. An actual owner reassignment still needs EditOwners.
- Test-case PUT and mixed-field PATCH enforce a Deny on EditOwners, while the generic
  `EntityResource` PUT still checks only EditAll and `JsonPatchUtils` still folds EditOwners into
  EditAll for every other entity. Test cases are deliberately stricter; aligning them with
  `EntityResource` would undo this.

## Consequences

- A role whose only grant is EditTests on tables can no longer create a test case through PUT; it
  needs CreateTests, as it already did for POST.
- A permission change to test-case writes is made once, in `TestCaseWriteAuthRequests`.
