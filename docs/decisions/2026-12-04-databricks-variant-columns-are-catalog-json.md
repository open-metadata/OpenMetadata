# Catalog Databricks VARIANT columns as JSON with a `variant` display

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Issue #39860 owner and implementers
- **Guard:** `test_variant_discovery_is_queryable_json_with_physical_display`, `test_variant_mapping_keeps_public_json_type`, `test_variant_sampling_preserves_driver_cells`
- **Related:** https://github.com/open-metadata/OpenMetadata/issues/39860, https://github.com/open-metadata/OpenMetadata/pull/39874

## Context

Databricks and Unity Catalog discover columns before a later sampling workflow reads their types from the catalog. Generic SQLAlchemy JSON processing expects a deserializer that the Databricks dialect lacks. Direct Databricks discovery also historically cataloged unrecognized VARIANT columns as `NULL` while preserving the physical type display.

## Decision

Databricks and Unity Catalog record physical VARIANT columns as `dataType: JSON` and `dataTypeDisplay: variant`. For those services, the ORM applies native `DatabricksVariant` result handling when the display equals `variant` after trimming whitespace and ignoring case. It accepts catalog `JSON`, `NULL`, `UNKNOWN`, and `VARIANT` for that display so existing entries can be sampled before rediscovery. Other JSON displays keep the common mapping.

## Consequences

The public SQLAlchemy type remains JSON for profiler metric selection. Both direct discovery and catalog-backed queries use the Databricks dialect's native implementation, preserving the driver's sample cells and the distinction between text `null` and SQL NULL. Future changes to discovery or display normalization must account for the stored types the sampler may still read.
