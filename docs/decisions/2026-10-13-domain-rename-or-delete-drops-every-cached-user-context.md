# A domain rename or delete drops every cached user authorization context

- **Status:** Accepted
- **Revisions:** v1 2026-10-13 (initial, rename) · v2 2026-11-06 (a delete drops user contexts too)
  · v3 2026-12-01 (peers are told once, after commit) · v4 2026-12-02 (the user-context TTL is
  left at 15 minutes; this record covers the domain rename and delete only)
- **Deciders:** Sonika Shah
- **Guard:** `DomainIsolationIT.test_domainRename_keepsMemberAccess`,
  `DomainIsolationIT.test_domainDeleteAndRecreate_formerMemberDenied`,
  `DomainAuthContextTwoProcessIT`, `SubjectCacheTest.testUserContextsSignalReloadsUsersInEveryShardAndKeepsPoliciesWarm`
- **Related:** #35228, #35229, #35213, #35033

## Context

`SubjectCache` keeps each user's authorization context (domains, `defaultDomain`, `isAdmin`, roles,
teams) for 15 minutes, and `hasDomain()` matches domains by FQN. A domain rename or delete writes no
user row, so nothing evicted those contexts: after a rename, members were denied the renamed
domain's assets; after a delete, a domain created later under the same name matched a former
member's cached FQN. Finding the affected users (direct members, team-inherited members, users
defaulting to the subtree) costs a query fan-out inside the transaction.

## Decision

- A domain rename or delete drops every user context on the serving pod at once.
- After commit it drops them again and publishes `CacheInvalidationPubSub.TYPE_USER_CONTEXTS` once,
  so peers on Redis drop theirs; a rolled-back change publishes nothing, and a peer cannot reload
  the old rows mid-transaction.
- `TYPE_USER_CONTEXTS` is a non-entity signal (`CacheInvalidationPubSub.isSignal`): it evicts no
  entity cache.

## Consequences

Renames and deletes are rare admin actions, so dropping all contexts costs one context reload per
active user after one. Without Redis, peers pick up the change when their cached context expires
(15 minutes); shortening that TTL was measured (63 statements, about 30 ms per reload on MySQL, +54%
authorization reloads at 2 minutes on every pod) and left out. Revisit if renames or deletes become
frequent enough that dropping every context shows up in database load.
