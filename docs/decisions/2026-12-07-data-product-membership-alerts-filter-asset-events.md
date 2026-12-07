# Data product membership alerts filter asset events

- **Status:** Proposed
- **Revisions:** v1 2026-12-07 (initial)
- **Guard:** `DataProductMembershipChangesTest`, `EventSubscriptionResourceIT.test_dataProductMembershipWebhooks`

## Context

A marketplace that builds access packages from data product membership needs to refresh when an
asset joins or leaves. These writes are recorded as changes to the asset's `dataProducts` field,
not changes to the data product itself.

## Decision

Use the standard Notifications pipeline and the **All** resource. Under **Filters**, choose
**Data Product Membership Changed (All Data Products)** or **Data Product Membership Changed
(Selected Data Products)**, then use an existing destination such as Webhook. Selected products
are stored by ID so renaming a product does not break the filter.

The filters match membership deltas recorded on an asset update, including additions, removals,
and changes that replace one set of product IDs with another. They do not match changes to the
reference's name or order. They do not query the live asset or product while evaluating the
event; a later write cannot change what an earlier event matches.

The delivery remains the original asset `ChangeEvent`, including its change description. A
selected-products filter decides whether to deliver the event; it does not strip unrelated
product references or split the event into one delivery per product.

## Limits

Product creation, metadata edits, and product deletion use the existing **Data Product** source
and can be sent to the same webhook. The membership filter does not synthesize deltas for asset
creation or deletion, or for relationship changes that never emit an asset update. Consumers
that manage access should treat delivery as a refresh signal, fetch current membership, and
reconcile periodically rather than applying a grant or revoke directly from the webhook.
