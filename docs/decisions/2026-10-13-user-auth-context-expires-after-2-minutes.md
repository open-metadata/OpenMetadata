# A cached user authorization context expires after 2 minutes instead of 15

- **Status:** Accepted
- **Revisions:** v1 2026-10-13 (initial, 2 minutes only without Redis) · v2 2026-11-06 (a domain
  delete drops user contexts too) · v3 2026-12-01 (peers are told once, after commit) · v4
  2026-12-02 (2 minutes on every pod, Redis or not)
- **Deciders:** Sonika Shah
- **Guard:** `SubjectCacheTest.testUserContextExpiresAfterTwoMinutesEvenWhenThisPodsRedisIsUp`,
  `DomainIsolationIT.test_domainDeleteAndRecreate_formerMemberDenied`,
  `DomainAuthContextTwoProcessIT`
- **Related:** #35033, #35228, #35229, #35213

## Context

`SubjectCache` kept each user's authorization context (domains, `isAdmin`, roles, teams) for 15
minutes. A write evicts it only on the pod that served the write; peers hear of it through Redis
pub/sub. Without Redis, or when Redis was unreachable at start-up so pub/sub never started, nothing
evicts a peer's copy: on a 2-pod deployment a domain added to a user stayed denied on the other pod
for 15.2 minutes. Choosing the TTL from the pod's own Redis state (v1) did not close it: when only
the writing pod's Redis fails, a healthy peer keeps 15 minutes and is never told. Polling the
database for peer writes was tried and dropped: it adds a background thread and a fixed query load
for changes that are rare admin actions.

## Decision

- User contexts expire after **2 minutes** on every pod, the TTL compiled policies already use.
  Redis pub/sub still evicts peers within seconds when it works; the TTL bounds every case where it
  does not, including a writer whose Redis failed while the reader's works.
- A domain rename or delete drops every user context on the serving pod at once. After commit it
  drops them again and publishes `CacheInvalidationPubSub.TYPE_USER_CONTEXTS` once, so peers do not
  reload the old rows. Cached domains are matched by FQN, so after a delete a same-named new domain
  would otherwise match a former member's cached context.

## Consequences

A pod serves a stale authorization context for at most 2 minutes, with no background work. Each
active user's context is reloaded every 2 minutes on each pod instead of every 15. Measured on
MySQL for a user in 3 groups under a 3-level team hierarchy: a user-context reload runs 63
statements (median 29 ms), the policy reload already on this cycle 92 (median 42 ms), so
authorization reloads per active user per pod rise from about 0.84 to 1.29 statements a second.
Revisit if that load shows up in database metrics, or if a sub-minute bound is needed (then Redis
must be mandatory and healthy everywhere, or polling).
