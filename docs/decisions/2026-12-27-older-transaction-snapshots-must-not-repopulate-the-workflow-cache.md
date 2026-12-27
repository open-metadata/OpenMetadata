# Older transaction snapshots must not repopulate the workflow cache

- **Status:** Accepted
- **Revisions:** v1 2026-12-27 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `EntityStatusWorkflowsTest#aTransactionThatPredatesDeploymentCannotCacheTheOldWorkflowsForLaterRequests` and `EntityStatusWorkflowsTest#aLoadStillRunningWhenTheWorkflowsChangeIsNeverServedAfterIt`
- **Related:** #41778, #41747

## Context

A MySQL transaction can take a repeatable-read snapshot before another connection commits
a workflow deployment. If the transaction first loads the active workflows after cache
invalidation, it still sees the old list. Caching that list under the new generation hides
the deployed workflow and its lifecycle transitions from later requests. A generation
check at the start of the load alone misses this ordering.

## Decision

Install `SettingsSnapshotTransactionHandler` on every server Jdbi instance that can read
snapshot-sensitive shared caches. Both `JdbiUtils.createAndSetupJDBI` paths must install it.
The handler opens a `TransactionSnapshot` before the outermost transaction begins. Nested
scopes on the same thread keep the outer start generation until the outer scope closes.

Shared caches using this protocol must obtain invalidation generations from
`TransactionSnapshot.nextGeneration()` so the transaction start and the cache generation
are comparable. For active workflows, defer invalidation until commit, advance the
generation monotonically even when invalidations race, then clear the entries.

Read the cache generation once. If `TransactionSnapshot.predates(generation)` is true,
load directly from the transaction and never publish that result to the shared cache.
Otherwise use that same generation as the cache key. A concurrent invalidation then
leaves an in-flight load under a key that later readers no longer use.

## Consequences

An older transaction may still see its original workflows and pay for an extra database
read. Its snapshot cannot hide a deployment from subsequent requests. The generation
clock is local to one server. Other servers still rely on cache expiry for freshness.
