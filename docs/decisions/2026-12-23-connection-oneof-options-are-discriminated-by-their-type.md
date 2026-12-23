# Connection oneOf options are discriminated by their single-valued type

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** @sweta1308
- **Guard:** `JSONSchemaFormUtils.test.ts` (`withTypeDiscriminators`), `EmbeddedConnectionConfigForm.test.tsx` and `ServiceForm.browser.test.tsx` › Superset: each connection type and provider reaches test connection as picked
- **Related:** #41566, open-metadata/openmetadata-collate#9144

## Context

RJSF 6 chooses a `oneOf` option for `omitExtraData` by which option the data validates against
after relaxing `additionalProperties`. When the data validates against no option strictly, a loose
option can be the only one that passes. For a Superset service with a Mysql connection, the Superset
API option won, `omitExtraData` stripped the Mysql fields (`hostPort`), and test connection
failed validation. RJSF 5 matched strictly and fell back to scoring, so it picked Mysql.

## Decision

`ConnectionConfigForm` and `EmbeddedConnectionConfigForm` pass their schema through
`withTypeDiscriminators`, which sets
`discriminator: { propertyName: 'type' }` on every `oneOf` where at least two options declare a
single `type` value (`const`, or an `enum` of one). RJSF then selects the option whose `type`
equals the data's. Data with no `type` falls back to RJSF's normal matching, so an option that
declares no `type` (the Superset API connection) is still selected for its own data. Ajv runs with
`discriminator: false`, so the keyword does not change validation.

## Consequences

A connection option that the UI must tell apart from its siblings keeps a one-value `type`
`enum` or `const`. Two options declaring the same `type` value cannot be told apart this way;
the first wins. Revisit if RJSF's option matching stops preferring relaxed validity, or if Ajv's
`discriminator` option is turned on, which requires every option to declare the property.
