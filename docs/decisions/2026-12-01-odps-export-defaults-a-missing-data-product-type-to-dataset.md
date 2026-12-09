# ODPS export defaults a missing data product type to DATASET

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `ODPSConverterTest`, `DataProductResourceIT`
- **Related:** [#38733](https://github.com/open-metadata/OpenMetadata/issues/38733)

## Context

ODPS 4.1 and 4.2 require `product.details.<lang>.type`. OpenMetadata's `dataProductType` is
optional and has no schema default, so most data products have none. The export wrote a null type,
which the serializer omits, and every untyped product exported a document that fails ODPS schema
validation.

The other required ODPS fields already have values: `visibility` has the schema default `PRIVATE`
and `status` comes from `lifecycleStage`, whose schema default is `DEVELOPMENT`. Rejecting the
export instead would make every untyped product unexportable.

## Decision

When `dataProductType` is missing, the ODPS export (JSON and YAML, by id and by name) writes
`type: dataset`, the broadest ODPS type. An explicit `dataProductType` is always exported as is.
The default lives only in the export: it is not a schema default, it is not stored, and the API and
search index still show no type.

ODPS import is unchanged. It takes the type from the document, and a document without one leaves
the product untyped.

## Consequences

Every data product exports a document with a type. `dataset` on an untyped product is a fallback,
not a classification its owner chose. Importing an exported document stores the type it carries,
so an untyped product that is exported and imported again becomes `DATASET`. Revisit if
`dataProductType` gains a schema default or becomes required on create.
