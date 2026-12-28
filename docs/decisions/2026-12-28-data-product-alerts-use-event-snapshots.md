# Data Product asset alerts use the recorded event, not current asset state

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Author of #41897
- **Guard:** `DataProductMembershipChangesTest` and `AlertDeliveryIT.marketplaceLifecycleAndMetadataNotifications`
- **Related:** #40025, #40027, #41896

## Context

A downstream catalog or marketplace needs to know when the availability or metadata of assets in a
Data Product changes. Membership edits already carry the product IDs in the asset's change
description. Direct creation, soft deletion, hard deletion and restoration instead carry the
membership in the recorded entity snapshot. A consumer may process the event after the asset is
deleted or assigned to a different product.

## Decision

The existing all- and selected-product membership conditions match membership deltas on
`entityUpdated` and the snapshot's product IDs on direct asset lifecycle events. Asset updates are a
separate opt-in pair of conditions, scoped to product IDs on the live asset's recorded update
snapshot. Conditions must not re-read current membership from the database or search index, and
must not synthesize a new event type or modify the event envelope. A membership edit may also be
an asset update; consumers watching both can deduplicate by change event ID.

## Consequences

Existing saved membership alerts also receive the corresponding direct lifecycle events. Ordinary
asset edits do not enter the membership filter; consumers explicitly opt into the additional
update filters. The matching conditions require no new relationship query or migration. They do
not invent child events for a recursive operation, guarantee delivery replay or replace
reconciliation after a missed event.
