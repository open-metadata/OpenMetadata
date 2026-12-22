# The system writer needs no user to write a context memory

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Vamsi-klu
- **Guard:** `ContextMemoryRepositoryTest`,
  `ContextMemoryExtractionIT#extractionSavesAMemoryWithoutOwnerWhenNoAdminUserExists`
- **Related:** #39725,
  ADR:2026-11-03-extracted-memories-can-await-review-and-keep-conflicting-values,
  ADR:2026-10-13-a-memory-conflict-opens-a-review-task-and-approving-it-supersedes-the-disputed-memory

## Context
Extraction, and the copies made when a document that shares a memory is restricted, deleted or
restored, write memories as `admin` (`Entity.ADMIN_USER_NAME`). On create, the repository looks that
name up to make it the owner. An install whose `adminPrincipals` are SSO accounts has no user of
that name, so every create failed and the document ended `Failed` with "user instance for admin not
found".

Creating an `admin` user is no workaround: other checks trust that name alone, so whoever signs in
under it would gain some of its rights.

## Decision
- `admin` names the system as a writer, whether or not a user has the name. When a user has it,
  that user owns the memory, as before. When none does, the memory starts without an owner.
- No other owner is guessed. The document's owner is not one: owning the memory would keep it
  readable after the document changes hands, which the 2026-11-03 record rules out.
- Any other writer must be a user, and an unknown one is still refused.
- In `disputes` and `supersededBy` the system may name any memory while no user has its name. Once
  a user has it, that user's admin flag decides. Nothing in this repository writes those fields as
  `admin`; the rule is for a reconciler outside it, which the 2026-10-13 record has writing them as
  an admin.
- A soft-deleted account does not count as a user in either rule, unlike in
  `EntityRepository.answersForWrite`. It has no rights until it is restored, and counting it would
  fail extraction again on an install that deleted its `admin` user.

`ContextMemoryWriteAccess.isPrivilegedWriter` is unchanged. It still trusts the name alone for every
other reference, for owners and for provenance.

## Consequences
Extraction works without an `admin` account, and installs that have one see no change. An ownerless
extracted memory keeps `Entity` visibility, so Context Center listings show it to the document's
readers once it is approved. A search over several indexes finds it for a non-admin only when it
pins the document, as before. An admin approves it, or the document's owner does from the document.
Under the seeded policies, changing its content or deleting it takes an admin or a bot, while
readers keep their description and tag edits. A policy condition on `noOwner()` matches it. A
conflict review whose memories and documents all lack owners opens with no assignee, and an admin
resolves it. Revisit if the server gets a system account of its own that always exists.
