# A domain rename or delete drops every cached user authorization context

- **Status:** Accepted
- **Revisions:** v1 2026-10-13 (initial, rename) · v2 2026-11-06 (a delete drops user contexts too)
  · v3 2026-12-01 (peers are told once, after commit) · v4 2026-12-02 (the user-context TTL is
  left at 15 minutes; this record covers the domain rename and delete only) · v5 2026-12-04 (a
  peer that misses the signal recovers when it subscribes again; a context reload walks the team
  hierarchy once)
- **Deciders:** Sonika Shah
- **Guard:** `DomainIsolationIT.test_domainRename_keepsMemberAccess`,
  `DomainIsolationIT.test_domainDeleteAndRecreate_formerMemberDenied`,
  `DomainAuthContextTwoProcessIT`,
  `SubjectCacheTest.testUserContextsSignalReloadsUsersInEveryShardAndKeepsPoliciesWarm`,
  `CacheInvalidationPubSubTest`, `TeamHierarchyResolverTest.walkingOnceSharesOneWalkAcrossTheLookupsOfALoad`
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
  so peers on Redis drop theirs, and a peer cannot reload the old rows mid-transaction. A
  rolled-back rename publishes nothing; a delete drops and publishes when it ends, even if it
  failed, which costs one reload per active user and nothing else.
- `TYPE_USER_CONTEXTS` is a non-entity signal (`CacheInvalidationPubSub.isSignal`): it evicts no
  entity cache.
- Pub/sub delivery is fire-and-forget, so a peer whose subscriber disconnected may have missed the
  signal (or any other authorization message). When its subscription is confirmed again it drops
  every policy and user context (`SubjectCache.invalidateAll`): revocation is bounded by the
  reconnect, not by the 15-minute TTL. Dropping only after the subscribe is confirmed matters; a
  message published before it is lost, but every reload after it reads the committed rows.
- A user-context load walks the team hierarchy once and reads inherited roles and inherited
  domains from that walk (`TeamHierarchyResolver.walkingOnce`), and resolves inherited personas in
  one query, so dropping every context costs less per user.

## Consequences

Renames and deletes are rare admin actions, so dropping all contexts costs one context reload per
active user after one: 40 statements, about 18 ms on MySQL (65 and 29 ms before the shared walk).
A Redis reconnect costs the same once per pod. Without Redis, peers pick up the change when their
cached context expires (15 minutes); shortening that TTL reloads every active user on every pod,
single-pod installs included, and was left out. Deployments that need changes on every pod within
seconds run Redis. Revisit if renames or deletes become frequent enough that dropping every context
shows up in database load.
