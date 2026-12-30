# A failed patch does not answer with the entity

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `JsonUtilsTest#aFailedPatchOperationNamesTheOperationAndNeverQuotesTheDocument`, `JsonUtilsTest#aFailedTestAndAMalformedOperationKeepTheirWording`, `JsonPatchUtilsTest#aTagEditAsksForTheSameOperationsWhetherItsTestMatchesOrNot`, `JsonPatchUtilsTest#aTagEditThatDoesNotApplyAsksForEveryLabelEditInsteadOfFailing`, `McpServerResourceIT#testAFailedPatchAnswersWithoutTheStoredConnection`
- **Related:** ADR:2026-10-20-mcp-responses-mask-stored-credentials, ADR:2026-12-03-custom-property-values-need-view-custom-fields

## Context

A JSON Patch operation that does not apply fails inside the JSON-P library, and its message can
quote the document it failed on: a path through a missing member names the whole object it
searched. The patch is applied to the stored entity, so the 400 carried values every read masks,
such as an MCP server's connection.

The patch is also applied once before permissions are decided, to tell which label operations a
tag edit needs. A failure there answered first, so a caller who may only view the entity could add
a tag edit and read the stored entity from the error, or send a `test` and learn from a 400 or a 403
whether a guessed value matched.

## Decision

- `JsonUtils.applyPatch` reports a failure that depends on the document by the operation's index,
  `op`, `from` and `path` only, "JSON Patch operation 1 ('copy' from '/a' at '/b') does not apply
  to the current version of the entity", followed by why when the operation's own pointers tell
  it, from the document's shape and never its values: ": no member 'y' at '/a/x'", ": index 7 is
  out of range at '/tags'" or ": '/name' holds no members". A failed `test` gets no reason, as
  the next point says. The library's message and its cause
  are dropped, so no value reaches the log either; the exception's type is logged at debug.
- A failed `test` keeps the library's wording without the value, "The JSON Patch operation 'test'
  failed for path '/version'": clients detect a stale version by it (Collate's ontology Studio).
  A malformed operation, an unknown `op`, a missing `value`, a missing or non-string `from`, or an
  element that is not an object, is refused before the document is read, with a message built from
  the operation alone. No library message is passed
  on: op names are matched as JSON-P matches them, ignoring case, so a spelling the library runs
  (such as `teſt` with a long s) is checked as the operation it runs.
- The permission step applies the patch without its `test` operations, which change no label, and a
  patch that still does not apply asks for every label edit (`EditTags`, `EditTier`,
  `EditCertification`, `EditGlossaryTerms`) instead of failing. The apply after authorization
  reports the failure. `EditAll` stays out of that set, so the roles that edit labels without it get
  the stale-patch error rather than a 403.

## Consequences

Callers no longer see the library's wording for a failure that depends on the document, such as
"An array item index is out of range"; the UI's refresh hint matches the new text.

No stored value reaches a caller through a patch's answer. Whether a path exists still can, before
permissions are decided: a patch that applies asks for fewer label operations than one that does
not, and a refusal lists the operations it lacks; inputs the server cannot represent, such as a very
deep copy chain, can also still fail there. That was so before this decision too, and a caller who
can view the entity sees its structure in a read.

A caller whose tag patch does not apply needs all of `EditTags`, `EditTier`, `EditCertification`
and `EditGlossaryTerms` to reach the stale-patch 400, since every listed operation must be allowed.
A role that grants only some of them, such as one that edits tags alone, gets a 403 where it used
to get a 400; the default Data Consumer and Data Steward grant all four.
