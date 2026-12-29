# Adding or deleting a custom property holds the type's row lock

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `TypeResourceIT.test_addingAPropertyDoesNotRestoreOneDeletedMeanwhile` for the PUT,
  `test_seedingAStoredTypeKeepsItsIdAndCustomProperties` for what seeding keeps; reviewer for the
  locks of the PATCH and the seeding
- **Related:** ADR:2026-12-18-its-follow-the-golden-rules

## Context

Adding a custom property (`PUT /v1/metadata/types/{id}`) reads the type's whole list, adds one
property and stores the difference from a second read of the list. A PATCH that deleted a property
between the two reads made the PUT store the deleted property again. The PUT held an in-memory lock,
which the PATCH did not take and another server cannot see.

## Decision

`TypeRepository` locks the type's row with `SELECT ... FOR UPDATE`. A PUT, and a starting server
that seeds the types and carries their properties forward (`seed()`), take the lock before they read
the properties and hold it until they commit. A PATCH that adds or deletes a property takes it as
the first statement of its write (`locksBeforeFlush`). The in-memory lock is gone.

A PATCH does not lock before it reads: it names a property by its index in the list, and waiting for
the lock between the client's read and the server's made that index stale often enough to fail
requests.

## Consequences

Adds and deletes on one type run one after the other, on every server. A waiting request holds a
database connection, which is acceptable for a rare administrative edit. New code that adds or
deletes a type's custom properties must take the same lock.

A PATCH that only edits an existing property takes no lock, as before. It can still restore a
property that another PATCH deletes at the same moment.
