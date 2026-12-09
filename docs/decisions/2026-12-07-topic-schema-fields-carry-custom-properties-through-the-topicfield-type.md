# Topic schema fields carry custom properties through the topicField type

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial); v2 2026-12-09 (a removed field or column takes its nested values with it)
- **Deciders:** Vansh0310
- **Guard:** `TopicFieldCustomPropertiesIT` (`…_isServedByEveryRead`, `…_referenceIsServedByEveryChildRead`, `…_secondValue_keepsTheReferenceOnTheField`, `…_putWithoutFieldValues_keepsStoredValues`, `…_removedField_dropsItsOwnAndNestedValues`, `…_reference_hardDeletedTargetIsRemoved`, `…_referenceOnlyField_replacesItsReference`, `…_referenceOnlyField_clearsItsReference`, `…_valueWrite_needsEditCustomFields`); `JsonPatchUtilsTest.aTopicSchemaFieldValuePatchNeedsEditCustomFields`; `ColumnCustomPropertiesIT.test_tableColumn_removedStructColumnDropsNestedValues`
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
- An update that removes a field or a column removes its stored values and reference rows, and
  those of every field nested under it, so a field re-added under the same FQN starts empty.
- Topic search documents index top-level field values as
  `messageSchema.schemaFields.customPropertiesTyped`. Hard-deleting a referenced entity removes its
  references there as it does for columns.
- Writing a field value through the column API needs `EditCustomFields` on the topic: the patch
  path ends in the `extension` that `field` now declares.
- These gaps are deliberate:
  - API endpoint fields share `field`, so they accept `extension`, but no custom-property type
    governs it there: the value is stored inline, not validated, and not indexed (`"enabled": false`
    in the API endpoint mappings).
  - Values sent inline on topic create/PUT/PATCH are not validated against `topicField`; only the
    column API validates. Table columns have the same gap.
  - Values on nested fields are not searchable. Their `customPropertiesTyped` is built, but
    `children` is `"enabled": false` in every topic mapping (en, jp, ko, ru, zh), so it stays in
    `_source`. Nested table columns have the same limit; it matters more here because Avro and
    Protobuf fields usually sit under one root record.
  - A re-ingestion that changes a field's data type drops the field's values and those of its
    nested fields.
    `EntityUtil.schemaFieldMatch` matches on name and data type, so the retyped field is a delete
    plus an add under the same FQN: the delete removes the stored values and the add stores only
    what the connector sent. Tables do the same in `EntityRepository.updateColumns`.

## Consequences
Topic fields reuse the column machinery (`ExtensibleFieldInterface`, the column extension loader and
updater, the column API, the search reference cleanup) with no topic-specific storage. Ingestion,
the SDKs and the Collate mirror see `extension` on every `Field`, including API endpoint fields
where it has no meaning yet. Custom properties on API endpoint fields need their own child type,
validation and mapping, and must not build on today's unvalidated inline value. Closing the
inline-validation and retyped-field gaps should be done for columns and topic fields together:
carry the stored values forward for a same-name re-add, as table column tags and descriptions
already are.
