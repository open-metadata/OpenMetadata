# The system writer needs no user to write a context memory

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Vamsi-klu
- **Guard:** `ContextMemoryRepositoryTest`
- **Related:** #39725,
  ADR:2026-11-03-extracted-memories-can-await-review-and-keep-conflicting-values

## Context
Extraction, and the copies made when a document is restricted, deleted or restored, write memories
as `admin` (`Entity.ADMIN_USER_NAME`). On create, the repository looks that name up to make it the
owner. An install whose `adminPrincipals` are SSO accounts has no user of that name, so every create
failed and the document ended `Failed` with "user instance for admin not found".

Creating an `admin` user is no workaround: some checks trust that name alone, so whoever signs in
under it would gain its rights.

## Decision
- `admin` names the system as a writer, whether or not a user has the name. When a user has it,
  that user owns the memory, as before. When none does, the memory starts without an owner.
- No other owner is guessed. The document's owner is not one: owning the memory would keep it
  readable after the document changes hands, which the related record rules out.
- Any other writer must be a user, and an unknown one is still refused.
- The system reads the memories its writes refer to only while no user has its name. Once one does,
  that user's own rights decide, so an account named `admin` that is not an admin reads nothing
  extra. A soft-deleted account does not count as a user here: it cannot sign in, so the write is
  the system's.

## Consequences
Extraction works without an `admin` account, and installs that have one see no change. An ownerless
extracted memory keeps `Entity` visibility, so whoever may read the document may read it once
approved; an admin, or the document's owner from the document, approves it, and only an admin edits
or deletes it. A policy condition on `noOwner()` matches it. A conflict review whose memories and
documents all lack owners opens with no assignee, and an admin resolves it. Revisit if the server
gets a system account of its own that always exists.
