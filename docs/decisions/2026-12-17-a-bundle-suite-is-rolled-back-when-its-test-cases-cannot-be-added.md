# A bundle suite is rolled back when its test cases cannot be added

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Vansh0310
- **Guard:** the `when adding the test cases fails after the suite was created` tests in
  `BundleSuiteFormDrawer.test.tsx`; `a failed test case add leaves no suite behind, so Create works
  again with the same name` in `TestSuitesList.browser.test.tsx`
- **Related:** #40745, #40865

## Context

The Add Bundle Suite drawer sends two requests: one creates the suite, the next adds its test cases.
When the second failed, the empty suite stayed, and Create answered "Entity already exists" from then
on.

The drawer cannot tell an add that was rejected from one that timed out at a gateway while the server
is still working. Keeping the suite in the unclear cases would leave the same empty suite behind
whenever the add had in fact failed.

## Decision

- When the add fails for any reason, timeouts included, the drawer hard-deletes the suite that the
  same submit created, and shows the error from the add.
- If that delete fails too, the drawer says the suite exists without its test cases and remembers it
  until the drawer is opened again. A later submit still tries to create the suite first. Only when
  that answers 409 for the same name are the test cases added to the remembered suite.
- The drawer never deletes a remembered suite, because someone may have added test cases to it since.

## Consequences

Create works again with the same name after a failed add. No test case is lost: hard-deleting a bundle
suite removes only its links to them.

A very large "Select all" that outlasts a gateway timeout is rolled back even if the server was about
to finish it, and the user has to submit again. The size at which that happens has not been measured.
The server does not re-check the suite before it commits the add, so an add still running when the
delete lands can leave links to the deleted suite.

Closing the drawer after a failed delete leaves the empty suite, which the message has named.

Revisit this if the server gains one request that creates a suite with its test cases in a single
transaction. That would replace the rollback.
