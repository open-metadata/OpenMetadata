# Webhooks for assets added to or removed from data products

- **Status:** Proposed
- **Revisions:** v1 2026-12-07 (initial)
- **Guard:** `DataProductMembershipChangesTest`, `EventSubscriptionResourceIT.test_dataProductMembershipWebhooks`

## Context

A marketplace that builds access packages from a data product’s asset list needs to refresh when
an asset is added to or removed from the product. These writes are recorded as changes to the asset's `dataProducts` field,
not changes to the data product itself.

## Decision

Use the standard Notifications pipeline and the **All** resource. Under **Filters**, choose
**Asset Added or Removed (All Data Products)** or **Asset Added or Removed (Selected Data Products)**.
Then choose an existing destination such as Webhook. Selected products are stored by ID,
so renaming a product does not break the filter.

The filters match changes to the product IDs recorded on an asset update, including additions,
removals, and replacements. They do not match changes to the reference's name or order. The
filters do not query the current asset or product, so a later write cannot change which
earlier events match.

The delivery remains the original asset `ChangeEvent`, including its change description. A
selected-products filter decides whether to deliver the event; it does not strip unrelated
product references or split the event into one delivery per product.

## Limits

Product creation, metadata edits, and product deletion use the existing **Data Product** source
and can be sent to the same webhook. These filters do not create extra events for asset creation or deletion, or for changes that
never emit an asset update. Receivers that manage access should treat delivery as a refresh
signal: fetch the product’s current asset list and reconcile periodically rather than granting
or revoking access directly from the webhook.
