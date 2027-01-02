# Webhooks for assets added to or removed from data products

- **Status:** Superseded by ADR:2026-12-28-data-product-alerts-use-event-snapshots
- **Revisions:** v1 2026-12-07 (initial); v2 2026-12-16 (domain-driven removals)
- **Guard:** `DataProductMembershipChangesTest`, `EventSubscriptionResourceIT.test_dataProductMembershipWebhooks`,
  `AlertDeliveryIT.domainMoveNotifiesOnlyTheProductThatLostTheSharedAsset`,
  `AlertDeliveryIT.impersonatedDomainDeleteNotifiesWithStandardRedactionAndBothActors`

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

When domain reconciliation detaches an asset from one or more data products after a
product moves domains or a domain is deleted, it records one asset `entityUpdated` event
listing the removed product references in the `dataProducts` entry in `fieldsDeleted`. The event records
the actor of the domain write, the impersonating bot when present, and the asset's
post-detachment domain for the activity feed. Its entity is a redacted JSON string, just as
for a direct asset update.
It does not change the asset's stored change description or create an asset version:
`previousVersion` and `currentVersion` are equal. The event, not the version endpoint, carries
the detachment delta.

## Limits

Product creation, metadata edits, and product deletion use the existing **Data Product** source
and can be sent to the same webhook. The filters themselves do not create events. Asset
creation or deletion does not match these filters. Receivers that manage access should treat delivery as a refresh
signal: fetch the product’s current asset list and reconcile periodically rather than granting
or revoking access directly from the webhook.
