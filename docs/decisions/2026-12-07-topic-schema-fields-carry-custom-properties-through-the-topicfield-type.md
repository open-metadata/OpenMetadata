# Topic schema fields carry custom properties through the topicField type

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Vansh0310
- **Guard:** `TopicFieldCustomPropertiesIT` (`…_isServedByEveryRead`, `…_referenceIsServedByEveryChildRead`, `…_secondValue_keepsTheReferenceOnTheField`, `…_putWithoutFieldValues_keepsStoredValues`, `…_removedField_dropsItsValues`, `…_reference_hardDeletedTargetIsRemoved`)
- **Related:** #38226, #39940, ADR:2026-11-24-free-form-config-objects-stay-out-of-the-search-mapping

## Context
Table columns have custom properties; topic schema fields had none (#38226). Columns already have
a working design: a child type (`tableColumn`) that defines the properties, values stored per field
in `entity_extension`, reference values held in `custom_property_reference`, and
`PUT /v1/columns/name/{fqn}` as the validated write path. Topic schema fields use the shared
`type/schema.json#/definitions/field`, which API endpoint request and response schemas use too.

## Decision
- Custom properties for topic schema fields are defined on a child type, `topicField`, the topic
  counterpart of `tableColumn`. Settings → Custom Properties → Schema Fields maps to it.
- The shared `field` definition gains `extension`. Topic field values are stored and served the way
  column values are: per field, keyed by the field's FQN. Reference values live only in reference
  rows and are returned only when the read asks for `extension`; without it a read returns the
  inline values minus references. A topic PUT that omits field values keeps the stored ones.
- Topic search documents index the values as `messageSchema.schemaFields.customPropertiesTyped`.
  Hard-deleting a referenced entity removes its references there as it does for columns.
- Two gaps are deliberate:
  - API endpoint fields share `field`, so they accept `extension`, but no custom-property type
    governs it there: the value is stored inline, not validated, and not indexed (`"enabled": false`
    in the API endpoint mappings).
  - Values sent inline on topic create/PUT/PATCH are not validated against `topicField`; only the
    column API validates. Table columns have the same gap.

## Consequences
Topic fields reuse the column machinery (`ExtensibleFieldInterface`, the column extension loader and
updater, the column API, the search reference cleanup) with no topic-specific storage. Ingestion,
the SDKs and the Collate mirror see `extension` on every `Field`, including API endpoint fields
where it has no meaning yet. Custom properties on API endpoint fields need their own child type,
validation and mapping, and must not build on today's unvalidated inline value. Closing the
inline-validation gap should be done for columns and topic fields together.
