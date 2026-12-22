# Admins confirm an existing account before granting admin access

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** dhkim1920
- **Guard:** `AddAdmin.test.tsx`, `MembersPanel.test.tsx`, `ProfileMembers.browser.test.tsx`, `UserListActions.browser.test.tsx`, `ProfileUser.spec.ts`
- **Related:** [#41396](https://github.com/open-metadata/OpenMetadata/issues/41396), [#41401](https://github.com/open-metadata/OpenMetadata/pull/41401)

## Context

Classic Settings and AI Mode both offer Add Admin. A user with permission to create users
may lack permission to grant administrator access. Search may also return an outdated
account after an email change, deletion or grant by another administrator.

## Decision

Both Admins views require the signed-in user to be an administrator to create an admin or
promote an existing user. User creation permission alone is insufficient. The server remains
responsible for authorizing every write.

Exclude admins, bots, deleted users and the signed-in account from promotion. After explicit
confirmation, read the user by ID again. Check eligibility and match both the ID and the
identifier shown in the confirmation before sending a single JSON Patch operation on
`/isAdmin`. If the account is already an admin, refresh the list without writing.

## Consequences

The extra read can catch stale search results before a privileged write. It cannot make the
read and write atomic. Patching just the flag avoids overwriting concurrent edits to roles,
teams or other profile fields.
