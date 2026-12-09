# Glossary term properties design

- **Status:** v2 design for review, 2026-11-30, with the v4 changes of 2026-12-03. The branch
  implements v1 (2026-11-12). [Changes in v2](#changes-in-v2) and [Changes in v4](#changes-in-v4)
  list what changed.
- **Owner:** Sriharsha Chintalapani
- **Records:** ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values and v2 of
  ADR:2026-10-17-glossaries-do-not-own-ontology-models.
- **Revisions of the approved plan:** listed in [Changes from the approved plan](#changes-from-the-approved-plan).

## Summary

A glossary and a glossary term can declare typed properties. A glossary's properties apply to every
term in the glossary. A term's properties apply to the term and, unless the term turns inheritance
off, to every term below it. Each term stores and shows only its own values. Definitions inherit,
and values never do.

Governance teams use this to keep one property set for a glossary and add more on the terms they
track closely, for example as critical data elements. Catalogs use it to give each list of terms,
such as applications or business processes, its own property set. A property can hold text, long
markdown text, numbers, dates, choices, links, or references to users, teams and data assets, and
it can be required.

Definitions and values live in the JSON of the glossary or term. They version, diff and go through
approval with it. Custom properties and `extension` do not change. The design adds no entity, table,
relationship type or DDL. Reference values are indexed in the existing `custom_property_reference`
table.

Deleting a property removes the property, and every value stored for it, from its whole scope in
one transaction. [Deleting an inherited property at the top](#deleting-an-inherited-property-at-the-top)
walks through that case.

## Goals

- A glossary can declare up to 50 typed properties that apply to every term in it, at every depth.
- Any glossary term can declare up to 50 typed properties and set values for every property it has
  when it is created or edited.
- The declaring term decides, per property, whether the terms below it get the property.
- Each term holds its own values. A reader always sees which term a value belongs to.
- A property can be marked required, and the server refuses a term write that leaves a required
  property without a value.
- Four generic operations control who creates, edits and deletes definitions, and who sets values.
- Every change versions with its glossary or term, and a glossary approval workflow can hold it.
- Existing clients, stored terms and custom properties keep working unchanged.

## Non-goals for v1

- Searching or filtering terms by property value.
- Values on a glossary. A glossary declares definitions only.
- Term property values on data assets. Assets keep custom properties and glossary labels.
- OWL semantics. Term properties are not ontology properties, see [Native ontologies](#native-ontologies).

## Background

### Why the term holds its properties

Custom properties extend an entity type's schema. An admin defines one on `glossaryTerm`, and it
applies to every glossary term. Its values live in `entity_extension` under
`<entityType>.customProperties.<name>`. That fits a field that every entity of a type shares. It
does not fit a property that one glossary or one term declares for its own terms.

Two requests need that second kind of property.
- A governance program keeps a property set per glossary and per term, for example for the terms it
  tracks as critical data elements. A nested term gets some of its parent's properties and adds its
  own.
- A bank models applications and business processes as separate lists of terms, each with its own
  properties.

An ontology class works the same way. It declares properties, and its subclasses get them. This
design takes the shape of a native ontology DATA property and puts it on the glossary and the term,
as an optional part of `glossary` and `glossaryTerm`.

### What exists to build on

- Native ontologies define a DATA property as an `ontologyProperty` with `kind`, `range` (an XSD
  datatype IRI), `enumValues`, `unit` and `isIdentifier` (`entity/data/ontologyProperty.json`). An
  enum value is an `OntologyLiteral`, a lexical string with an optional datatype IRI
  (`type/ontologyExpression.json:34`). Native ontologies store no values. Values come from source
  columns bound to the property.
- `OntologyPropertyRules` (`ontology/OntologyPropertyRules.java`) limits `unit` to 1 to 256
  characters and an enumeration to 2 to 1,000 unique values.
- `OwlDatatypeSupport.isValidLiteral` (`ontology/OwlDatatypeSupport.java:62`) checks a lexical form
  with Jena's XSD datatypes. Its OWL 2 allow-list (`:14-44`) leaves out `xsd:date`.
- The Ontology Studio offers `string`, `integer`, `decimal`, `boolean`, `date`, `dateTime` and `enum`
  (`STUDIO_DATATYPES`, `utils/governance/ontology/OntologyStudioModel.utils.ts:92`).
- Custom properties already have `entityReference` and `entityReferenceList` types, restricted by an
  `entityTypes` list (`type/customProperty.json:13`). Their values live only in
  `custom_property_reference`, one row per referenced entity
  (`bootstrap/sql/migrations/native/2.0.0/mysql/schemaChanges.sql:647-659`,
  `CustomPropertyReferences.java`, `CustomPropertyReferenceDAO` in `CoreRelationshipDAOs.java:413`).
  A hard delete of an entity removes every row that points at it (`EntityRepository.java:6197-6202`).
- Glossary terms carried `attributes` and a computed `effectiveAttributes` until #35672 removed them
  on 2026-10-18. They held definitions only, with no values, and only the Ontology Explorer
  inspector showed them. `GlossaryModelBoundaryTest` still rejects both names, and the 2.1.0
  migration strips them from stored JSON, so the new fields take new names.

Four earlier designs for this need were dropped. They are a separate `criticalDataElement` entity, a
glossary type that switched properties on, glossary term custom properties scoped to glossaries and
terms, and native ontology DATA properties bound to terms. v2 also dropped v1's inheritance of values.
[Alternatives considered](#alternatives-considered) gives the reasons.

## Model

```mermaid
classDiagram
  class Glossary {
    +GlossaryTermProperty[] propertyDefinitions
  }
  class GlossaryTerm {
    +GlossaryTermProperty[] propertyDefinitions
    +Map propertyValues
    +EffectiveTermProperty[] effectiveProperties
  }
  class GlossaryTermProperty {
    +String name
    +String displayName
    +String description
    +TermPropertyDatatype datatype
    +String[] enumValues
    +String[] entityTypes
    +String unit
    +boolean multiValued
    +boolean inheritable
    +boolean required
  }
  class EffectiveTermProperty {
    +GlossaryTermProperty property
    +EntityReference declaredBy
    +boolean inherited
    +String[] values
    +EntityReference[] references
  }
  class TermPropertyDatatype {
    <<enumeration>>
    string
    markdown
    integer
    decimal
    boolean
    date
    dateTime
    enum
    url
    entityReference
  }
  Glossary "1" *-- "0..50" GlossaryTermProperty : declares
  Glossary "1" o-- "0..*" GlossaryTerm : contains
  GlossaryTerm "1" *-- "0..50" GlossaryTermProperty : declares
  GlossaryTerm "1" ..> "0..*" EffectiveTermProperty : computed on read
  EffectiveTermProperty --> GlossaryTermProperty
  GlossaryTermProperty --> TermPropertyDatatype
```

### Property definition

`type/glossaryTermProperty.json` defines one property. A glossary and a term use the same schema.

| Field | Rule |
|---|---|
| `name` | Required. Follows `customPropertyName`. Unique ignoring case among the declaring glossary's or term's own definitions. It never changes, because values are keyed by it. |
| `displayName` | Optional label. It can change at any time. |
| `description` | Optional markdown. |
| `datatype` | Required. `string`, `markdown`, `integer`, `decimal`, `boolean`, `date`, `dateTime`, `enum`, `url` or `entityReference`. It never changes after the property is declared. |
| `enumValues` | Required for `enum` and rejected otherwise. 2 to 1,000 unique values. |
| `entityTypes` | Required for `entityReference` and rejected otherwise. 1 to 20 unique entity types, each a type with an entity table, such as `user`, `team` or `table`. |
| `unit` | Optional display unit, 1 to 256 characters. Nothing converts between units. |
| `multiValued` | Allowed for `string`, `enum` and `entityReference` only. The default is false. |
| `inheritable` | Term definitions only. When true, every term below the declaring term gets the property. An absent flag means true. A glossary definition that carries the flag returns 400, because a glossary's properties always apply to all of its terms. |
| `required` | When true, every term in the property's scope must hold a value, see [Required properties](#required-properties). The default is false. |

The schema gives `inheritable` no default, so the server can tell a sent flag from an absent one.
`customPropertyName` (`type/basic.json:129-135`) is the rule custom property names already follow.
A name starts with an ASCII letter or digit and uses ASCII only. It cannot contain `/` or `~`, which
JSON Patch paths reserve, or `"` and `\`.

Multi-select already exists. It is an `enum` with `multiValued` set.

### Term and glossary fields

`glossaryTerm.json` gains three optional fields, and `createGlossaryTerm.json` gains the first two.
`glossary.json` and `createGlossary.json` gain `propertyDefinitions` only. A glossary stores no values.

| Field | On | Stored | Content |
|---|---|---|---|
| `propertyDefinitions` | Glossary and term | Yes | The properties this glossary or term declares, at most 50. |
| `propertyValues` | Term | Yes | A map from property name to a non-empty list of values, `Map<String, List<String>>` in Java through `existingJavaType`. A key matches a definition name exactly. |
| `effectiveProperties` | Term | No | Computed on read. One entry for each property the term has, whoever declared it. |

A GET returns these fields only when `fields` names them, the way it treats `relatedTerms` and
`childrenCount` (`GlossaryTermRepository.clearFields`, `:757`). A term list and a glossary list stay
the size they are today.

An `effectiveProperties` entry has five fields.
- `property` is the definition.
- `declaredBy` is a reference to the declaring glossary or term.
- `inherited` is true when `declaredBy` is the glossary or another term.
- `values` is the term's own list. It is empty when the term stores no value.
- `references` is present for `entityReference` properties only. It lists the resolved targets of
  `values`, in the same order, see [Entity references](#entity-references).

### Values

A value is a lexical form, like `OntologyLiteral.value`. The server checks each value with Jena's
XSD datatype for the property's `datatype`, as `OwlDatatypeSupport.isValidLiteral` does, but
without the OWL 2 allow-list, so `date` maps to `xsd:date`. It stores the value as sent.

| `datatype` | Checked as | Example value |
|---|---|---|
| `string` | `xsd:string` | `Payments team` |
| `markdown` | `xsd:string`, up to 65,536 characters | `Retained **7 years** under the records policy.` |
| `integer` | `xsd:integer` | `365` |
| `decimal` | `xsd:decimal` | `99.95` |
| `boolean` | `xsd:boolean` | `true` |
| `date` | `xsd:date` | `2026-11-12` |
| `dateTime` | `xsd:dateTime` | `2026-11-12T09:30:00Z` |
| `enum` | Membership in `enumValues` | `GDPR` |
| `url` | Absolute `http` or `https` URI with a host | `https://wiki.example.com/gdpr` |
| `entityReference` | A UUID naming a stored entity of one of `entityTypes` | `3f1c2a54-9b7e-4d2a-8c11-5e0f6b7a9d20` |

A `markdown` value holds at most 65,536 characters, and every other value at most 2,048. A
single-valued property holds one value, and a multi-valued property holds at most 100. The 256 KiB
cap on a term's serialized definitions and values still applies, so a term with several long
`markdown` values reaches that cap before the per-value one. Because every value is a string, each
JSON field always holds one type, and the generated Java, Python and TypeScript models need no
untyped `Object`.

### Value states

For each property in scope, a term either stores values or stores nothing.

```mermaid
stateDiagram-v2
  state "No value" as NoValue
  state "Own values" as Own
  [*] --> NoValue
  NoValue --> Own : set values
  Own --> Own : set other values
  Own --> NoValue : remove the key or send an empty list
```

An empty list means no value. The server removes a key whose list is empty before it stores the
term, so `[]` and removing the key have the same effect, and a stored map never holds an empty list.
A client that sends `[]` keeps working. For a required property, the move to "No value" returns 400.

### Entity references

An `entityReference` value is the target's id as a lowercase UUID string. The server finds the
target's type among `entityTypes` with one batched lookup per listed type, and returns 400 for an id
that names no stored entity of those types. A soft-deleted target is still stored and shows with
`deleted: true`.

**Storage.** The ids live in `propertyValues`, so they version, diff and go through approval with
the term. The term's write also brings its rows in `custom_property_reference` in line with
`propertyValues`, in the same transaction, through `CustomPropertyReferences.write`. Each row has
`holderType` `glossaryTerm`, `id` the term's id, `propertyName` the property name and `columnKey`
the fixed marker `#glossaryTermProperty`. `write` proves each new target exists under a shared lock,
so a concurrent hard delete of a target either waits for the term's commit or wins and the id is
dropped.

**Why the marker keeps rows apart.** A custom property on `glossaryTerm` stores its rows with an
empty `columnKey`, so the marker keeps the two kinds apart even when the names match. The code
treats a non-empty `columnKey` as a column only for table-like holders, so the marker is safe.
- Entity-level reads and deletes filter on `columnKey = ''` (`findEntityLevel`,
  `countEntityLevel`, `deleteEntityLevelProperty`). They never see term property rows, so deleting
  a `glossaryTerm` custom property leaves them alone.
- Column-level reads take holder ids of `table` or `dashboardDataModel` only (`findColumnLevel`
  through `EntityRepository.applyColumnReferences`, `findColumns` through `TableMetadataLoader`, and
  `countColumnLevel` in the 2.1.0 migration), or filter by those holder types
  (`deleteColumnLevelProperty`). `CustomPropertyReferences.COLUMN_TYPES` lists only those two.
- A column key is `FullyQualifiedName.buildHash` output, hex digits joined by dots, so it never
  equals a marker that starts with `#`.
- Two statements ignore `columnKey`, and both do the right thing for term rows. `deleteByHolders`
  removes a hard-deleted term's rows. `deleteByTargets` removes the rows that point at a
  hard-deleted target.
- After a target's hard delete, `SearchRepository.removeCustomPropertyReferences` (`:4351`) gets the
  term as a holder and runs its cleanup script on the term's search document. The document holds no
  term property values, so the script changes nothing.

On MySQL, `propertyName` compares case-insensitively. That is safe because rule 2 keeps one
spelling of a name in any scope.

**A hard-deleted target.** Its rows go with it. The id stays in the term's `propertyValues` until
the term's next write. Resolution drops every id that has no row, so readers stop seeing the target
at once. The next write of the term removes the dangling ids and records the removal in its change
description. A dangling id is removed silently, never rejected, even inside a key the write changes.
A new id that names nothing still returns 400.

**Reading.** `effectiveProperties` carries each remaining target as an `EntityReference` with `id`,
`type`, `name`, `fullyQualifiedName`, `displayName` and `deleted`. As
ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view requires, both
`effectiveProperties` and `propertyValues` leave out targets the caller may not view. The check runs
in one batch per target type, and only for types where a row-dependent rule could refuse the caller
(`RowDecisionGate`). `EntityResource.viewFilteredReferenceFields` (`:313`) handles top-level
reference lists only, so `GlossaryTermResource` applies the same rule to these values itself.

**Writing.** A PATCH or PUT that sets a reference property from a caller who was not shown every
stored target adds the hidden stored ids back to the list it sends. A caller never removes a
reference it cannot see. A required check counts the hidden ids, because they are stored values.

### Resolution

A term's effective properties are its own definitions, in declared order, then the inheritable
definitions of its ancestors, nearest ancestor first, then its glossary's definitions, in declared
order. Each property takes its values from the term's own entry only.

```mermaid
flowchart TD
  start(["Effective properties of term T"]) --> own["Take T's own definitions"]
  own --> anc["Append the inheritable definitions of T's ancestors, nearest first"]
  anc --> glo["Append the definitions of T's glossary"]
  glo --> each{"For each property, does T store an entry in propertyValues?"}
  each -- yes --> useOwn["values = T's entry"]
  each -- no --> none["values = empty"]
  useOwn --> ref{"Is the datatype entityReference?"}
  ref -- no --> done(["Entry complete"])
  ref -- yes --> res["Drop ids that have no reference row<br/>Drop targets the caller may not view<br/>references = the rest, resolved"]
  res --> done
  none --> done
```

The ancestors and the glossary come from `FullyQualifiedName.split` of the term's FQN. One
`findEntityByNames` call loads the ancestors of every term on a page, and one more loads their
glossaries. A page with reference properties adds one query for its reference rows and one batched
load per target type. Reindex never asks for `effectiveProperties`.

Two edge cases come only from concurrent edits, see [Concurrent edits](#concurrent-edits).
- If two definitions of one name end up in scope, the nearest one wins. A term's own definition
  beats an ancestor's, a nearer ancestor's beats a farther one's, and any term's beats the
  glossary's.
- A stored entry that names no effective property is ignored on read.

### Example

Glossary `Data Glossary` declares a required `dataSteward` that references a user or a team.
`Customer` declares an inheritable, multi-valued enum and an integer that only it uses. Every term
stores its own values.

```mermaid
flowchart TD
  G["Data Glossary<br/>declares dataSteward, required<br/>stores no values"]
  C["Customer<br/>declares regulatoryScope, inheritable<br/>declares retentionDays, not inheritable<br/>own values GDPR and 365"]
  E["Customer.Email<br/>has regulatoryScope<br/>no value"]
  W["Customer.Email.Work<br/>has regulatoryScope<br/>no value"]
  P["Customer.Phone<br/>own value CCPA"]
  M["Customer.Phone.Mobile<br/>own values GDPR and CCPA"]
  G --> C
  C --> E --> W
  C --> P --> M
```

Every term in the diagram also stores its own `dataSteward` value, because the property is required.

`Data Glossary` as stored:

```json
{
  "name": "Data Glossary",
  "propertyDefinitions": [
    {
      "name": "dataSteward",
      "datatype": "entityReference",
      "entityTypes": ["user", "team"],
      "required": true
    }
  ]
}
```

`Customer` as stored:

```json
{
  "name": "Customer",
  "propertyDefinitions": [
    {
      "name": "regulatoryScope",
      "datatype": "enum",
      "enumValues": ["GDPR", "CCPA"],
      "multiValued": true,
      "inheritable": true
    },
    { "name": "retentionDays", "datatype": "integer", "unit": "days", "inheritable": false }
  ],
  "propertyValues": {
    "dataSteward": ["3f1c2a54-9b7e-4d2a-8c11-5e0f6b7a9d20"],
    "regulatoryScope": ["GDPR"],
    "retentionDays": ["365"]
  }
}
```

`Customer.Email.Work` declares nothing and stores only `dataSteward`. Its `effectiveProperties` holds
two entries. `retentionDays` is absent, because it is not inheritable. `regulatoryScope` has no
value, because `Customer`'s value belongs to `Customer`.

```json
[
  {
    "property": { "name": "regulatoryScope", "datatype": "enum", "enumValues": ["GDPR", "CCPA"],
                  "multiValued": true, "inheritable": true },
    "declaredBy": { "type": "glossaryTerm", "fullyQualifiedName": "\"Data Glossary\".Customer" },
    "inherited": true,
    "values": []
  },
  {
    "property": { "name": "dataSteward", "datatype": "entityReference",
                  "entityTypes": ["user", "team"], "required": true },
    "declaredBy": { "type": "glossary", "fullyQualifiedName": "\"Data Glossary\"" },
    "inherited": true,
    "values": ["3f1c2a54-9b7e-4d2a-8c11-5e0f6b7a9d20"],
    "references": [
      { "id": "3f1c2a54-9b7e-4d2a-8c11-5e0f6b7a9d20", "type": "team", "name": "PrivacyOffice",
        "fullyQualifiedName": "PrivacyOffice", "displayName": "Privacy Office", "deleted": false }
    ]
  }
]
```

## API

Every endpoint below exists today except the two impact endpoints.

**Create a term with properties.** `POST /api/v1/glossaryTerms` accepts `propertyDefinitions` and
`propertyValues`. A new term can set values for its own properties, the inheritable properties of
its new parent and the parent's ancestors, and its glossary's properties. It must set a value for
every required one.

```json
{
  "glossary": "Data Glossary",
  "parent": "\"Data Glossary\".Customer",
  "name": "Phone",
  "description": "A phone number that reaches a customer.",
  "propertyValues": {
    "dataSteward": ["3f1c2a54-9b7e-4d2a-8c11-5e0f6b7a9d20"],
    "regulatoryScope": ["CCPA"]
  }
}
```

**Declare properties on a glossary.** `POST /api/v1/glossaries` and `PUT /api/v1/glossaries`
accept `propertyDefinitions`. A PATCH of a glossary edits them by index, as for a term below.

**Read effective properties.** `GET /api/v1/glossaryTerms/{id}?fields=effectiveProperties`
returns the list described under [Term and glossary fields](#term-and-glossary-fields). The list
endpoint takes the same `fields` value.

**Set and remove a value.** A PATCH addresses a value by property name.

```json
[{ "op": "add", "path": "/propertyValues/regulatoryScope", "value": ["CCPA"] }]
```

`{ "op": "remove", "path": "/propertyValues/regulatoryScope" }` removes it, and so does the value
`[]`. Either returns 400 for a required property. When a term has no `propertyValues` map yet, the
first patch adds the whole map, as `fast-json-patch`'s `compare` does.

**Declare, edit and delete a definition.** Definitions form an array, so a PATCH addresses one by
index, on a glossary or a term. The UI guards the index with a `test` operation on the name. If the
list moved since the UI read it, the server returns 400, and the UI rebuilds the patch from a fresh
copy, at most three times. `patchCustomPropertyByName` does the same for custom properties
(`rest/metadataTypeAPI.ts:143-175`).

```json
[
  { "op": "test", "path": "/propertyDefinitions/0/name", "value": "regulatoryScope" },
  { "op": "remove", "path": "/propertyDefinitions/0" }
]
```

**Preview the effect of a change (new).**
`GET /api/v1/glossaryTerms/{id}/propertyDefinitions/{name}/impact` and
`GET /api/v1/glossaries/{id}/propertyDefinitions/{name}/impact` count the terms in the property's
scope that store a value and the live terms in it that store none, with up to 20 of each. A
glossary's scope is every term in it. A term's scope is the term itself, which counts as one of the
affected terms because a required value or a deletion reaches its own entry too, plus its subtree
when the property is inheritable. A property that is not inheritable therefore still counts the
owner. For a name the glossary or term does not declare yet, the scope is the one an
inheritable property would have, so the UI can preview a new required property. The UI calls the
endpoint before it confirms a delete, turning inheritance off or on, a change of enumeration, entity
types or multiplicity, and saving `required: true`. It needs the permission to read the declaring
glossary or term.

```json
{
  "termsWithValues": 2,
  "termsWithValuesSample": [
    { "type": "glossaryTerm", "fullyQualifiedName": "\"Data Glossary\".Customer.Phone" },
    { "type": "glossaryTerm", "fullyQualifiedName": "\"Data Glossary\".Customer.Phone.Mobile" }
  ],
  "termsMissingValue": 2,
  "termsMissingValueSample": [
    { "type": "glossaryTerm", "fullyQualifiedName": "\"Data Glossary\".Customer.Email" },
    { "type": "glossaryTerm", "fullyQualifiedName": "\"Data Glossary\".Customer.Email.Work" }
  ]
}
```

**Errors.**

| Status | Cause |
|---|---|
| 400 | A definition breaks the definition table, a value fails its datatype, a key names no effective property, a limit is exceeded, or a required property has no value. The required message names each missing property and, for a move, up to 20 terms and the total. A `test` operation that fails also returns 400. |
| 403 | The user lacks an operation the change needs, see [Permissions](#permissions). |
| 409 | A name clashes in some term's effective properties, a shape change would break a stored value, or a move would leave values that no property covers. The message names up to 20 terms and gives the total. |
| 412 | The request sent `If-Match`, and the entity changed since that version (`EntityResource.patchInternal`, `:1346-1356`). |

## CSV properties column

The glossary CSV has a `properties` column after `extension`. Its syntax mirrors `extension`.
- A cell holds `name:value` pairs separated by `;`. Values of one property are separated by `|`. A
  reference is written `type:fqn`.
- A name or value that holds `;`, `|`, a double quote, a line break or an edge space is wrapped in
  double quotes with each quote doubled.
- Export writes the term's own values. It resolves each reference id to `type:fqn`, and leaves out
  a reference whose entity is gone or that the exporting user may not view. An admin is shown all.
- Import reads an empty cell, or a file without the column, as "keep the stored values". A non-empty
  cell sets the properties it names and keeps the others. `name:` with no value removes that
  property's value. Definitions have no column.
- Each named value is checked as a write is: the property must be effective for the term, the value
  must fit the datatype, enum, count and size limits, and a reference must name an existing entity
  of a listed type. A row that fails any check fails alone, with the reason, in a dry run and in the
  import. A new term missing a required value fails with the property name.
- A row that changes the values of an existing term needs `EditPropertyValues` on that term, on top
  of the access every row needs, so an explicit deny holds. The values of a new term need only
  `Create`, as in a single create.
- The ids of references the importer may not view stay on the term, as they do for a PUT.
- `EntityCsv` accepts a file whose header lacks the trailing optional columns and reads the missing
  cells as empty.

## Write rules

A glossary property's scope is every term in the glossary. A term property's scope is the declaring
term, plus its subtree when the property is inheritable.

1. **Definitions.** Each definition follows the definition table. Names are unique ignoring case
   among the declaring glossary's or term's own definitions. A glossary or term declares at most 50.
   A term's serialized definitions and values together take at most 256 KiB, and so do a
   glossary's serialized definitions. A violation returns 400.
2. **Unique effective names.** Within the effective properties of any term, names are unique
   ignoring case, and no definition shadows another. The check spans the glossary, the ancestor
   chain and the term. A clash returns 409. Four writes can cause one.
   - A term declares a name that its glossary declares or an ancestor makes inheritable.
   - A glossary declares a name that one of its terms declares.
   - A term makes a property inheritable, by declaring it so or by turning the flag on, while a
     term below declares that name.
   - A term moves under a parent or into a glossary whose definitions include one of the moved
     subtree's names.
3. **Values.** Each key whose values change names an effective property of the term, and each of
   its values passes the checks under [Values](#values). A violation returns 400. A key with an
   empty list is removed before the write is stored. A stored key that names no effective property,
   and a stored reference id whose row is gone, are removed on the term's next write, and that
   write's change description records the removal.
4. **Required values.** A create or update of a term that leaves a required effective property
   without a value returns 400 and names every missing property. A term that declares a required
   property sets its own value in the same write. Deleting, restoring, following and voting are
   exempt, see [Required properties](#required-properties).
5. **Shape changes.** A change to `datatype` returns 400, because a property's datatype is fixed
   when it is declared. A change to `enumValues`, `entityTypes` or `multiValued` re-checks every
   stored value in the property's scope. If one breaks, the change returns 409 and stores nothing.
6. **Removals.** Deleting a glossary definition removes every entry for it from every term in the
   glossary. Deleting a term definition removes the declaring term's own entry and, for an
   inheritable property, every entry for it below the declaring term. Turning `inheritable` off
   removes the entries below and keeps the declaring term's own. Reference rows for the removed
   entries go too. Stored values never block either change.
7. **Fresh scope.** Declaring a glossary property or an inheritable term property, or turning
   `inheritable` on, first removes any entry for that name in the new scope, the declaring term's
   own entry excepted. Rule 3 never lets such an entry in, so only a concurrent edit can leave one,
   and it must not reappear as a value of the new property.
8. **Moves.** A move to another parent or another glossary re-checks rules 2, 3 and 4 for the moved
   subtree against its new glossary and ancestors. A clash or a value left without a property
   returns 409. A missing required value returns 400. A move never removes a value.
9. **Scope work.** Checks that read a scope page through it by `fqnHash` prefix, the glossary's for
   a glossary property and the declaring term's for a term property, 1,000 terms at a time. Rules 6
   and 7 remove entries as a write of each term that holds one, 100 terms at a time, and reference
   rows with one `DELETE`, inside the write transaction.

The removals in rules 6 and 7 include soft-deleted terms, so restoring a term can never bring back
a removed value. Each term that loses a value gets a new version and a change event, see
[Deleting an inherited property at the top](#deleting-an-inherited-property-at-the-top).

## Property lifecycle

| Event | Allowed when | Declaring glossary or term | Other terms in scope | New versions |
|---|---|---|---|---|
| Declare a property | Rules 1 and 2 pass, and a declaring term sets its own value if the property is required | Gains the definition, and a declaring term an optional value | They show the property with no value. Stale entries for the name are removed first (rule 7). | Declaring entity |
| Set or remove a value | Rule 3 passes for the key, and rule 4 for the term | Any term in scope can be the one edited | Unchanged | Edited term |
| Edit `displayName`, `description` or `unit` | Rule 1 passes | Definition updated | Show the new label | Declaring entity |
| Change `datatype` | Never (400) | Delete the property and declare a new one | | |
| Change `enumValues`, `entityTypes` or `multiValued` | No stored value in scope breaks (rule 5) | Definition updated | Unchanged | Declaring entity |
| Make a property required | Always. The UI confirms with the count of terms missing a value. | Definition updated | Terms without a value cannot be written until someone fills it | Declaring entity |
| Make a property optional | Always | Definition updated | Unchanged | Declaring entity |
| Turn `inheritable` on | Rule 2 passes below | Definition updated | Show the property with no value. Stale entries removed first. | Declaring term |
| Turn `inheritable` off | Always | Keeps the definition and its own entry | Lose the property and their entries | Declaring term only |
| Delete a definition | Always | Loses the definition, and a declaring term its own entry | Lose the property and their entries | Declaring entity only |
| Rename a property | Never | Edit `displayName` instead | | |
| Rename a term | Rule 4 passes for the renamed term | Nothing stored changes | Nothing stored changes. `declaredBy` resolves to the new FQN on read. | As today |
| Move a term | Rule 8 passes | Keeps its definitions and values | Keep their values. Inherited properties now come from the new glossary and ancestors. | As today |
| Soft-delete a term | `recursive=true` when it has children | Marked deleted, values kept | Deleted with it | As today |
| Restore a term | As today | Values as stored | Restored with it | As today |
| Hard-delete a term | `recursive=true` when it has children | Removed, with its reference rows | Removed | None |
| Hard-delete a reference target | As today | Its reference rows are removed | Ids stay until each term's next write and are not shown | None |

"Always" means that stored values never block the change. The user still needs the operation the
change needs on the declaring glossary or term, see [Permissions](#permissions).

### Required properties

A definition with `required: true` makes every term in its scope hold a value. The server enforces
it on every write of the term's content. A create or update of a term whose effective properties
include a required property with no stored value returns 400 and names the missing properties.

The check runs wherever a term is written as a new version, in `GlossaryTermRepository.prepare` and
`GlossaryTermUpdater`, and in the CSV import, which writes rows without the updater. Four writes are
exempt, because they do not edit the term's content. Soft or hard deletion, restoring, following
and voting skip the check. Tagging an asset with a term writes the asset, not the term, so it is
never blocked.

Strict enforcement has consequences that the owner of a required property must accept.
- Adding a required property, or making one required, blocks every later write to every term in
  scope that lacks a value, until someone fills the value. That includes bot and ingestion PUTs,
  `GlossaryRdfImporter.persistGlossary`, `OntologyChangeOperationExecutor.upsertTerm`, CSV imports,
  moves, renames, approvals of draft terms, accepted suggestions and every PATCH.
- A CSV row is checked for required values. A new term in the scope of a required property needs the
  value in its `properties` cell, and a row for an existing term in that scope that lacks a value
  fails until its cell supplies it.
- A governed glossary's approval of a draft term that lacks a required value still approves it. The
  workflow writes the status as `governance-bot`, and a write made by a governance workflow skips the
  required-value check, and only that check. The same holds for a workflow task that sets an
  attribute, so a periodic workflow does not fail on every term in scope without a value. A person's
  edit of the term still returns 400 until the value is filled.
- A move under a parent, or into a glossary, with required properties needs the values first, on
  every term of the moved subtree.
- Hard-deleting the only target of a required `entityReference` value leaves the term without a
  value, so its next write returns 400 until someone picks a new target.

Two mitigations keep this visible before it bites.
- The impact endpoint counts the live terms in scope, the owning term included, that store no value. It serves glossaries and
  terms, and it previews a property that is not declared yet.
- The UI shows that count, and up to 20 of the terms, in a confirmation before it saves
  `required: true`, before it turns `inheritable` on for a required property, and before it declares
  a new required property.

A declaring term must set its own value in the write that declares a required property, or makes
one required. A glossary holds no values, so a glossary write is never blocked by rule 4.

### Deleting an inherited property at the top

`Customer` deletes `regulatoryScope`, which it declared as inheritable. The owner deletes the
property, so its values go with it. Values exist only because the definition does, and the
definition's owner controls their lifetime.

```mermaid
flowchart LR
  subgraph before["Before"]
    direction TB
    B1["Customer<br/>declares regulatoryScope, inheritable<br/>own value GDPR"]
    B2["Customer.Email<br/>has the property, no value"]
    B3["Customer.Phone<br/>own value CCPA"]
    B4["Customer.Phone.Mobile<br/>own values GDPR and CCPA"]
    B1 --> B2
    B1 --> B3 --> B4
  end
  subgraph after["After Customer deletes regulatoryScope"]
    direction TB
    A1["Customer<br/>definition and own entry removed<br/>new version"]
    A2["Customer.Email<br/>nothing stored changed<br/>property gone"]
    A3["Customer.Phone<br/>entry removed<br/>version unchanged"]
    A4["Customer.Phone.Mobile<br/>entry removed<br/>version unchanged"]
    A1 --> A2
    A1 --> A3 --> A4
  end
  before ==> after
```

```mermaid
sequenceDiagram
  actor Owner as Owner of Customer
  participant UI
  participant API as GlossaryTermResource
  participant Repo as GlossaryTermRepository
  participant DB as Database
  Owner->>UI: Delete regulatoryScope
  UI->>API: GET impact of regulatoryScope on Customer
  API-->>UI: 2 terms below Customer store a value
  UI->>Owner: Confirm that Customer.Phone and Customer.Phone.Mobile lose their values
  Owner->>UI: Confirm
  UI->>API: PATCH Customer with a test on the name and a remove of the definition
  API->>API: Diff definitions by name and authorize DeleteProperty on Customer
  API->>Repo: validatePatch checks rules 1 to 5 and 8
  Repo->>DB: Begin transaction
  Repo->>DB: Lock the glossary's row FOR UPDATE
  Repo->>DB: Lock and read the terms under Customer that store the entry, 100 at a time
  Repo->>DB: Store each at a new version without the entry, and keep its old version
  Repo->>DB: One DELETE removes the matching reference rows, if any
  Repo->>DB: Store Customer at a new version, without the definition and its own entry
  Repo->>DB: Commit
  Repo->>DB: Insert one change event for each term that lost a value
  Repo->>Repo: Evict those terms from the entity cache and refresh them in the graph
  API-->>UI: 200 with the new version of Customer
  Note over API,DB: One change event for Customer and one for each term that lost a value.
```

What each party sees afterwards:
- **Readers of any term in the subtree.** `effectiveProperties` no longer lists `regulatoryScope`.
  That holds from the commit on, because resolution finds no definition, whether or not a stored
  entry remains.
- **Owners of the terms below.** Their terms no longer store the entry. Each term that held a
  value is one version on. That version lists the value under `fieldsDeleted` and names the user
  who deleted the property, and the version before it still shows the value. `Customer`'s history
  records the deletion, with the definition and `Customer`'s own values as the old value.
- **Event consumers.** One change event, for `Customer`, lists the deleted definition and
  `propertyValues.regulatoryScope`. One more for each term below that held a value lists the value
  it lost. Alerts, webhooks, the activity feed and event-based workflows receive them.
- **Soft-deleted terms below `Customer`.** Lose their entries too, so a later restore brings back
  no stale value.
- **Anyone who declares `regulatoryScope` again.** Gets a new, empty property. Rule 7 removes any
  entry a concurrent edit left behind before the new definition takes effect.

The deletion is immediate, is not held for approval and cannot be undone from the property. The
confirmation names the count from the impact endpoint. Each term below that held a value gets a
new version, so its version history keeps the value it lost. An earlier design wrote no version
for those terms. Review of #37819 rejected that, because alerts, webhooks, the activity feed and
event-based workflows then never heard of a value a term lost. The cost is one version, one row
write and one change event for each term that held a value.

`GlossaryTermPropertyPurge` does the removal in the write transaction. It reads the terms that
store the entry 100 at a time with `SELECT ... FOR UPDATE`, scoped by the declaring entity's
`fqnHash` prefix and paged by `fqnHash`. For each page it stores the terms as they stood as
versions, rewrites their rows without the entry and evicts them from the entity cache. Reference
rows go with one `DELETE` on `holderType`, `propertyName` and the marker `columnKey`, for the term
ids under the same prefix. After the commit it inserts the change events and refreshes the graph,
from the rows as they are then. The transaction therefore holds no event it has not published. The
search document of a term carries none of its property fields, so the removal does not rewrite it.
A property name never reaches SQL as text. MySQL takes the JSON path as a bound parameter, and the
name can hold no `"` or `\` to escape out of its quotes. Postgres takes the path as a bound text
array.

### Deleting a glossary property

Deleting a definition from a glossary is the same removal, scoped by the glossary's `fqnHash`
prefix, so every term in the glossary loses its entry. The glossary gets a new version and a
change event, and so does each term that held a value. The UI confirms with the count from the
glossary's impact endpoint.

### Turning inheritance off

Turning `inheritable` off at `Customer` is the same removal for the terms below. `Customer` keeps
the definition and its own values, and the terms below lose the property and their entries. The
UI asks for the same confirmation.

### Changing a property's shape

A property's `datatype` never changes. The UI picks it when the property is created, and a change
returns 400. A change to `enumValues`, `entityTypes` or `multiValued` keeps every value or changes
nothing.
- Adding an enum value, adding an entity type or allowing multiple values always passes.
- Removing an enum value passes only if no term in scope stores it.
- Removing an entity type passes only if no term in scope references an entity of that type.
- Disallowing multiple values passes only if no term in scope stores more than one.

The 409 names up to 20 terms that hold a breaking value. A deletion states its intent to remove
values. A shape change does not say what should happen to a value it breaks, for example whether
`CCPA` should become `US-CA` or disappear, so the owner decides first.

### Moving a term

A move keeps every stored value. Properties from the old glossary and ancestors disappear from the
moved subtree, and the new glossary's properties and the new ancestors' inheritable properties
appear. The move fails in three cases.
- A name clashes (409). A term in the moved subtree declares a name that the new glossary declares
  or a new ancestor makes inheritable.
- A value is left without a property (409). A term in the moved subtree stores an entry for a
  property that neither its new glossary nor its new ancestors declare compatibly.
- A required value is missing (400). A term in the moved subtree stores no value for a required
  property of its new glossary or ancestors.

A stored value moves with its term when the new glossary or a new ancestor declares a property of
that name, and the value is valid for it. The checks run before `moveAsync` starts its job, so the
caller gets the error rather than a failed job.

### Renaming

A property's `name` never changes. Its `displayName` can change, and every term in scope shows the
new label at once. A term rename changes FQNs only. Values are keyed by property name, and
`declaredBy` is computed on read, so nothing stored changes.

### Deleting and restoring terms

A term with children can be deleted only with `recursive=true` (`EntityRepository.java:6019-6020`),
so a declaring term and its subtree are deleted together. No live term is left with a deleted
ancestor. Restoring a term restores its children with it (`restoreChildren`,
`EntityRepository.java:8255`). Removals under rules 6 and 7 include soft-deleted rows, so values
come back exactly as the subtree held them, without any entry a removal deleted in the meantime.
Neither path runs rule 4, so a restored term can lack a required value until its next write.

### Approval-held edits

`propertyDefinitions` and `propertyValues` become workflow trigger fields of `glossaryTerm`, and
`propertyDefinitions` of `glossary`. In a glossary whose approval workflow enforces review, a
property edit by someone other than a reviewer becomes a change request, as other term edits do.
The `validatePatch` hook runs when the request is submitted, so an invalid edit, or one that leaves
a required property empty, fails at once instead of after approval.

An approved change applies later. `ChangeApplyService` applies it only if no gated field it changes
has moved since submission, and only if the result still passes the validation a PATCH runs
(`ChangeApplyService.applicability`). If the declaring glossary or term deleted the property in
between, or made another property required, the request reports that it can no longer be applied,
with the rule's message.

### Concurrent edits

The row of a glossary is the lock on the property scope of its terms. A write that changes
property definitions, or moves a term, holds it with `FOR UPDATE`. Every other create or update of
a term holds it with `FOR SHARE`. Each takes it before the first plain read of its transaction
and checks the term's values after it. The ADR lists what the lock does not cover.
- **Different properties on one term.** Both edits apply, because a PATCH addresses a value by
  property name.
- **The same value on one term.** The last write wins. Both writes are versions of the term.
- **Definitions on one glossary or term.** The `test` operation on the name rejects a patch built
  from an older list, and the UI rebuilds it.
- **A removal at the declaring entity while a term in scope sets a value.** One waits for the
  other. If the value is written first, the removal finds it and the term gets a version without
  it. If the removal commits first, the term's check runs against the new definitions.
- **Two entities declare one name at once.** Both hold the lock exclusively, so the second runs
  its check after the first commits and returns 409.
- **A property becomes required while a term removes its value.** Both can commit. The term then
  lacks a required value, and its next write returns 400 until someone fills it.
- **A reference target is hard-deleted while a term adds it.** `CustomPropertyReferences.write`
  locks the target row. Either the delete waits and then removes the new row, or the delete wins
  and the write drops the id.

A client that sends `If-Match` gets 412 when the entity changed since it read it.

## Where the rules run

```mermaid
flowchart LR
  post["POST, or PUT of a new term"] --> prep["prepare<br/>rules 1 and 2 against the glossary and ancestors<br/>3 and 4 for every key"]
  patch["PATCH of a term"] --> hook["validatePatch hook<br/>rules 1 to 5 and 8"]
  hook --> gate{"Approval gate<br/>holds the edit?"}
  gate -- yes --> cr["Change request<br/>checked again at apply"]
  gate -- no --> upd["GlossaryTermUpdater<br/>rules 1 to 5 and 8 again<br/>then removals, rules 6 and 7<br/>then reference rows"]
  cr --> upd
  put["PUT of an existing term"] --> upd
  gwrite["POST, PUT or PATCH of a glossary"] --> gupd["GlossaryRepository and GlossaryUpdater<br/>rules 1, 2 and 5 across the glossary<br/>then removals, rules 6 and 7"]
  prep --> store["Store the entity, its version and one change event"]
  upd --> store
  gupd --> store
```

| Check point | Runs for | Rules |
|---|---|---|
| `GlossaryTermRepository.prepare` | Every create and update of a term | 1 and 2 against the glossary and ancestors. On create, 3 and 4 for every key. Sets `effectiveProperties` to null. |
| `validatePatch(original, updated, patch)` override (`EntityRepository.java:1568`, called at `:5392`) | Term PATCH, approval preview at submission (`:5303-5307`), approval check at apply (`:5311-5314`) | 2 against descendants, 3 for changed keys, 4, 5 and 8 |
| `GlossaryTermUpdater.entitySpecificUpdate` (`GlossaryTermRepository.java:2455`) | Every update of a term, PATCH or PUT, inside the write transaction | The checks of `validatePatch` again, then 6 and 7, then the reference rows |
| `GlossaryRepository.prepare`, a `validatePatch` override and `GlossaryUpdater` | Every create and update of a glossary | 1, 2 against every term in the glossary, 5, then 6 and 7 |
| `validateMoveOperation` (`:3079`) | `moveAsync`, before the job starts | 8 |
| `EntityCsv.createEntity` after `findMatchForImport` (`EntityCsv.java:1192`) | Every CSV row, dry runs included | 4, and 8 for a row that changes a term's parent |

The updater repeats the checks of the hook for two reasons. A PUT never calls the hook, and an
approved change applies against state that may have moved since the hook ran. For a value edit,
the repeat costs one ancestor query.

Setting `effectiveProperties` to null in `prepare` means a PUT that sends back a GET response
stores nothing computed and puts nothing computed in the change event.

The rules live in four pure classes. `GlossaryTermPropertyRules` checks definitions, clashes and
required values. `GlossaryTermPropertyResolver` computes effective properties.
`GlossaryTermPropertyValues` checks lexical forms. `GlossaryTermPropertyPermissions` diffs old and
new definitions into the operations a write needs. `GlossaryTermRepository` and `GlossaryRepository`
load data, call them, run the removals and write the reference rows.

The read path costs a fixed number of queries per page, whatever the page size.

```mermaid
sequenceDiagram
  participant UI
  participant API as GlossaryTermResource
  participant Repo as GlossaryTermRepository
  participant DB as Database
  UI->>API: GET glossaryTerms?parent=Customer&fields=effectiveProperties
  API->>Repo: List a page of terms
  Repo->>DB: Read the page
  Repo->>DB: One findEntityByNames for every ancestor of every term on the page
  Repo->>DB: One findEntityByNames for their glossaries
  Repo->>DB: One read of the page's reference rows, if any property is an entityReference
  Repo->>DB: One batched load per target type
  Repo->>Repo: GlossaryTermPropertyResolver resolves each term
  Repo-->>API: Terms with effectiveProperties
  API->>API: Leave out targets the caller may not view, one batch per target type
  API-->>UI: 200
```

## Write paths that must keep the fields

A new field can get lost in several known ways. Each item closes one.
- Both stored term fields join `getFieldsKeptByPut` (`GlossaryTermRepository.java:1162`), and the
  glossary's `propertyDefinitions` joins the glossary's (`GlossaryRepository.java:180`). They follow
  the PUT rule of `extension` and `style` (`EntityRepository.updateExtension`, `updateStyle`). A PUT
  that omits a field keeps the stored value. A PUT that sends a value replaces it, so `[]` or `{}`
  clears it and runs the same removals and checks as a PATCH. A PUT from a bot never removes stored
  definitions or values. The schemas give `propertyDefinitions`, `effectiveProperties`,
  `enumValues` and `entityTypes` `"default": null`, as `entityReferenceList.json` does for owners,
  so an omitted field stays null in Java instead of becoming an empty list. Ingestion, the SDK,
  `GlossaryRdfImporter.persistGlossary` and `OntologyChangeOperationExecutor.upsertTerm` send such
  PUTs. The removed `attributes` was not in this set, so those PUTs cleared it.
- The term fields join `UPDATE_FIELDS` and `PATCH_FIELDS` (`GlossaryTermRepository.java:161-164`),
  and the glossary field joins the glossary's (`GlossaryRepository.java:96-97`), so PUT and PATCH
  load them before they apply a change.
- `clearFields` (`:757`) returns the fields only when `fields` names them, on both entities.
- A field fetcher (`:197`) serves `effectiveProperties` to list endpoints, and `setFields` calls it
  with a one-item list.
- `GlossaryCsv.createEntity` copies both stored fields from the stored term and sets on top the values
  the `properties` cell names. A CSV update writes whole rows without the updater
  (`updateManyEntitiesForImport`), so the fields would otherwise be lost. Definitions have no column.
- The term fields join the `glossaryTerm` entry of `workflowTriggerFields.json` (`:297-307`), and
  the glossary field joins its `glossary` entry (`:294`).
- `GlossaryTermIndex.getExcludedFields` (`:29`), `GlossaryIndex` and `RdfPropertyMapper` leave out
  every new field. The RDF mapper would otherwise store them as JSON literals
  (`RdfPropertyMapper.java:512`). Glossary RDF stays SKOS only.

## Permissions

Four new `MetadataOperation` values control term properties. They are generic, so a later entity
can declare properties under the same operations.

| Operation | Needed for | Evaluated on |
|---|---|---|
| `CreateProperty` | A definition whose name the stored definitions do not have | The glossary or term that declares it |
| `EditProperty` | A stored definition whose fields change, `inheritable` and `required` included | The glossary or term that declares it |
| `DeleteProperty` | A stored definition that the write leaves out | The glossary or term that declares it |
| `EditPropertyValues` | A key of `propertyValues` whose values change | The term whose values change |

Definitions live on the entity that declares them, so the three definition operations are always
evaluated on the entity being written. Values live on the term, so `EditPropertyValues` is evaluated
on that term, as any field edit is, and its owner and domain conditions apply.

**How a write is authorized.** `GlossaryTermResource` and `GlossaryResource` apply the patch to a
copy, diff the old and new definitions by name, and authorize every operation the diff needs.
`propertyValues` maps to `EditPropertyValues` with `ResourceRegistry.mapEntityFieldOperation`, as
`TaskResource` does for its fields, so `JsonPatchUtils.operationByDeclaredField` resolves a patch of
it. `propertyDefinitions` has no fixed mapping, because one index patch can add, change or remove a
definition.
- A PATCH needs the operations of its diff.
- A PUT of an existing entity needs `EditAll`, as every PUT does (`EntityUtil.createOrUpdateOperation`,
  `:895-899`), and also the operations of its diff, so an explicit deny of one of them still refuses
  it. A bot's PUT never removes stored definitions, so it never needs `DeleteProperty`.
- A create needs `Create`, and also `CreateProperty` when it declares definitions, evaluated as
  `Create` is. Values in a create need only `Create`, because a required property can force the
  creator to set them.

**`EditAll` and `All`.** Both imply the four operations. `EditAll` implies an operation today only
when its value starts with `Edit` (`OperationContext.isEditOperation`, `OperationContext.java:51-52`,
used by `CompiledRule.matchesBySubsumption` at `CompiledRule.java:308`, and the same prefix test in
`PolicyEvaluator.java:251-265`). `EditProperty` and `EditPropertyValues` pass that test, and
`CreateProperty` and `DeleteProperty` do not. `isEditOperation` therefore also returns true for those
two, and `PolicyEvaluator` calls it instead of repeating the prefix test. A deny rule that names one
of the four beats an allow from `EditAll` or `All`, as a deny of any operation does today.

**Default roles.** No default role or policy gains `CreateProperty`, `EditProperty` or
`DeleteProperty`. Admins grant them through policy rules. The Data Steward policy gains
`EditPropertyValues` on `glossaryTerm` in its own rule, `DataStewardPolicy-EditPropertyValuesRule`
(v4). The Data Consumer policy gains nothing. The 2.2.0 `postDataMigrationSQLScript.sql` appends
the rule to a stored policy on MySQL and Postgres, once, because the seed file does not rewrite a
stored policy.
- The default organization policy gives an owner every operation on what they own
  (`OrganizationPolicy.json:11-16`). A glossary owner can declare glossary properties, and a term
  owner can declare term properties and set the term's values.
- A steward sets the values of a term and cannot create, edit or delete a property. A deny of
  `EditPropertyValues` still holds for a steward.

**Removals in scope.** A removal below the declaring term, or across a glossary, needs only the
operation of the change on the declaring entity. That is `DeleteProperty` for a deleted definition,
and `EditProperty` for turning `inheritable` off. It holds even where the user cannot edit the terms
that lose a value. The definition's owner controls the lifetime of its values, as a custom
property's owner does when deleting it removes every entity's value.

**Replaced operation.** v1's `EditGlossaryTermProperties` never shipped. v2 removes it from the enum,
and no stored policy needs a migration.

**Reading.** Reading `effectiveProperties` needs only the permission to read the term. A glossary
property, an inheritable property and their definitions are visible to everyone who can read a term
in scope. Values are visible to everyone who can read the term that holds them. Reference values
name only targets the caller may view, see [Entity references](#entity-references).

The UI never calls these operations "custom fields", so they are not confused with custom
properties and the existing `EditCustomFields` operation.

## Backward compatibility

### API and clients

The API change is additive against the last release. `glossaryTerm` gains two request fields and
three response fields, `glossary` gains one of each, and there are new `fields` values, two impact
endpoints and four operations. No field is removed, renamed or given a new default, and a glossary
or term without properties reads and writes exactly as before. v1's `valuesFrom` and
`EditGlossaryTermProperties` never shipped.

| Client | Effect |
|---|---|
| Java SDK, `openmetadata-sdk` | Its HTTP client ignores unknown response fields (`OpenMetadataHttpClient.java:42`). A PUT from it omits the new fields, and the server keeps them. An SDK from an earlier release keeps working, except where a required property makes its PUT return 400. |
| Python SDK and ingestion | `validate_versions` refuses a client whose major and minor version differ from the server's (`ingestion/src/metadata/ingestion/ometa/mixins/server_mixin.py:141-153`). Only a client generated from the new schema talks to a server that has it. |
| UI | Ships with the server. |

For the Python rule, the schema change ships in a minor release, never in a patch release.

### Stored data and upgrade

- No DDL. Reference values use the existing `custom_property_reference` table.
- One data migration: the 2.2.0 script appends `DataStewardPolicy-EditPropertyValuesRule` to the
  stored Data Steward policy, see [Permissions](#permissions).
- Stored glossaries and terms have none of the new keys and resolve to no properties.
- No search mapping change and no reindex, because the search indexes exclude every new field.
- Version rows gain the new keys only for versions written after an entity gains properties.

### Downgrade

The server parses entity rows strictly. `EntityDAO.jsonToEntity` calls `JsonUtils.readValue`
(`EntityDAO.java:1212`), and that mapper fails on unknown properties. Only `OBJECT_MAPPER_LENIENT`
turns the check off (`JsonUtils.java:147-149`). A server from an earlier release therefore cannot
load a glossary or term that stores a new field, and a list page that holds one fails. Version rows
in `entity_extension` fail the same way. A stored policy that names one of the four operations fails
the same way, because the earlier enum lacks them.

This design adds no down-migration. Before an earlier server runs against an upgraded database, an
operator must strip the keys, which deletes every term property, delete the marker rows, and remove
the four operations from every stored policy rule. The 2.1.0 migration removed the retired term
fields the same way (`bootstrap/sql/migrations/native/2.1.0/mysql/schemaChanges.sql:1194-1196`
and `postgres/schemaChanges.sql:900-902`).

MySQL:

```sql
UPDATE glossary_term_entity
SET json = JSON_REMOVE(json, '$.propertyDefinitions', '$.propertyValues')
WHERE JSON_CONTAINS_PATH(json, 'one', '$.propertyDefinitions', '$.propertyValues');

UPDATE glossary_entity
SET json = JSON_REMOVE(json, '$.propertyDefinitions')
WHERE JSON_CONTAINS_PATH(json, 'one', '$.propertyDefinitions');

UPDATE entity_extension
SET json = JSON_REMOVE(json, '$.propertyDefinitions', '$.propertyValues')
WHERE jsonSchema IN ('glossaryTerm', 'glossary')
  AND JSON_CONTAINS_PATH(json, 'one', '$.propertyDefinitions', '$.propertyValues');

DELETE FROM custom_property_reference WHERE columnKey = '#glossaryTermProperty';
```

Postgres:

```sql
UPDATE glossary_term_entity
SET json = json - ARRAY['propertyDefinitions', 'propertyValues']
WHERE jsonb_exists_any(json, ARRAY['propertyDefinitions', 'propertyValues']);

UPDATE glossary_entity
SET json = json - 'propertyDefinitions'
WHERE json ? 'propertyDefinitions';

UPDATE entity_extension
SET json = json - ARRAY['propertyDefinitions', 'propertyValues']
WHERE jsonSchema IN ('glossaryTerm', 'glossary')
  AND jsonb_exists_any(json, ARRAY['propertyDefinitions', 'propertyValues']);

DELETE FROM custom_property_reference WHERE columnKey = '#glossaryTermProperty';
```

### Neighbouring features

- **Custom properties.** Unchanged. A glossary and a glossary term keep `extension` and the
  type-level custom properties defined on them. The two kinds never share a field or a tab, so a
  term property may have the same name as a custom property. Reference values share
  `custom_property_reference`, and the marker `columnKey` keeps them apart, see
  [Entity references](#entity-references).
- **Retired fields.** The new fields use new names. `GlossaryModelBoundaryTest` stays unchanged,
  and the 2.1.0 strip matches only the retired keys.
- **Search and RDF.** Both leave the new fields out.
- **CSV.** The glossary CSV has a `properties` column after `extension`, see
  [CSV properties column](#csv-properties-column). A file without it imports as before and keeps
  the stored values.
- **Change events.** A write to the declaring glossary or term records `propertyDefinitions`
  changes matched by name. A term write records each changed value as `propertyValues.<name>`.
  Removals in scope publish nothing for the terms that lose a value.
- **Approval workflows.** A workflow trigger with no include list starts holding property edits,
  because the fields join the trigger fields. A trigger with an include list holds them only if it
  names them. It can name one property as `propertyValues.<name>`, because
  `WorkflowTriggerFilters.matchesField` also matches a field path below a trigger field.

## Performance and limits

| Limit | Value | Reason |
|---|---|---|
| Definitions per glossary or term | 50 | Enough for a governed term's template. The UI lists them without paging. |
| Enum values per definition | 2 to 1,000, unique | The rule `OntologyPropertyRules` applies to native enumerations. |
| Entity types per definition | 1 to 20, unique | Covers users, teams and the asset types a property links to. |
| Unit | 1 to 256 characters | The same ontology rule. |
| `markdown` value | 65,536 characters | Fits a long note or a short policy text. |
| Any other value | 2,048 characters | Fits a URL or a short note. |
| Values per multi-valued property | 100 | Fits any realistic multi-select or list of owners. |
| Serialized definitions and values per term | 256 KiB | Bounds the row, and a page of 50 terms that asks for both fields to 12.5 MiB. |
| Serialized definitions per glossary | 256 KiB | Bounds the glossary row the same way. |
| Terms named in a 409, a required 400 or an impact sample | 20, plus the total | Keeps error and preview bodies small. |
| Scope page | 1,000 terms | Bounds memory for the scope checks. |

| Operation | Extra database work |
|---|---|
| Read without the new fields | None. |
| Read with `propertyDefinitions` or `propertyValues` | None. They are in the row. Reference values add the view check, one batch per target type. |
| Read with `effectiveProperties` | One query per page for the ancestors, one for the glossaries, and with reference properties one for the reference rows and one per target type. |
| Any term write | One query for the term's ancestors and glossary, at most twice, for rules 2 to 4. |
| Set or remove a reference value | Also one lookup per listed entity type and the reference row write. |
| Declare or edit a term property that is not inheritable | One query for the term's ancestors and glossary. |
| Declare, edit, turn on or turn off an inheritable term property | The ancestor query, plus a subtree scan in pages of 1,000. |
| Declare or edit a glossary property | A scan of the glossary's terms in pages of 1,000. |
| Delete a definition | The declaring entity's write plus one `UPDATE` and one `DELETE` for the scope. |
| Impact endpoint | Two counting queries and two sample queries over the scope's `fqnHash` prefix. |
| Move a term | A scan of the moved subtree in pages of 1,000. |

The scope work happens only when a definition that reaches beyond one term changes, or when a term
moves. A value edit never reads the subtree.

## Security

- **Bounded input.** Every list and string has a cap, and the 256 KiB caps bound the rest, as
  ADR:2026-11-03-input-parsing-is-bounded requires.
- **Names in paths and SQL.** `customPropertyName` excludes `/` and `~`, so a name is safe inside a
  JSON Patch path. The removal binds the JSON path as a parameter, see
  [Deleting an inherited property at the top](#deleting-an-inherited-property-at-the-top).
- **Rendering.** The UI renders `string`, `enum` and `url` values as plain text, and `markdown`
  values and definition descriptions through the same markdown viewer as term descriptions.
- **References.** A reference value names only targets the caller may view, and a write keeps the
  targets the caller was not shown, as
  ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view requires. An id the server
  cannot find returns 400 without saying which entity types it searched.
- **Visibility.** A glossary property, or an inheritable term property, is visible to every reader
  of a term in its scope, see [Permissions](#permissions).
- **No new secret, network call or file access.**

## UI

The UI uses core components with `tw:` classes, i18n keys in `en-us.json` synced with `yarn i18n`,
file names from `DEVELOPER_HANDBOOK.md`, and flags for `CreateProperty`, `EditProperty`,
`DeleteProperty` and `EditPropertyValues` derived in `useEntityPermissions`.

**Term page.** Properties sit in a section of the Overview tab, above Synonyms. There is no
separate tab. A summary line reads "N defined here · M from parent terms · K from the glossary". The
Source column says where the definition comes from. It reads "Defined here", "↳ <term>" or "From
glossary". The value is always the term's own. A required property shows an asterisk, and a
required property with no value reads "Missing".

```text
Properties          1 defined here · 1 from parent terms · 1 from the glossary

Property           Type        Value             Source
Data steward *     Reference   Privacy Office    From glossary            Edit
Regulatory scope   Enum        CCPA              ↳ Customer               Edit
Retention          Number      365               Defined here             Edit  Delete
```

- Edit opens "Edit property" for the term's own definitions, with `EditProperty`, and "Edit value"
  for the others, with `EditPropertyValues`. Delete shows only for the term's own definitions, with
  `DeleteProperty`.
- Before a delete, or turning inheritance off, the UI calls the impact endpoint, and the
  confirmation names how many terms lose a value.
- With no properties, the section reads "No properties yet. Add one here, and child terms will get
  it."
- A 409 or a required 400 shows the server's message, which names the properties and terms
  involved.

**Glossary page.** A Properties section lists the glossary's definitions, with Add, Edit and Delete
behind the three definition operations. It notes "These properties apply to every term in this
glossary."

**Property modal.** One modal has three modes.
- "Add property" asks for a name, a type, the allowed values for Enum (comma-separated), the entity
  types for Reference, a value for this term, a Required switch and an optional description. On a
  term it also shows an "Apply to child terms" switch, on by default. It notes "You can't change the
  type once the property is created."
- Edit changes the label, description, allowed values, entity types and the switches, and locks the
  type.
- "Edit value" locks the definition and asks for this term's value.

Turning Required on, or adding a required property, first calls the impact endpoint. The
confirmation reads "N terms have no value for this property. Until someone fills it, any change to
those terms will be refused." and lists up to 20 of them.

The types map to datatypes as Text to `string`, Long text to `markdown`, Number to `decimal`, Date to
`date`, Boolean to `boolean` (shown as True and False), Enum to `enum`, URL to `url` and Reference to
`entityReference`. Long text uses the markdown editor of term descriptions. Reference uses the entity
picker of custom property references, limited to the property's entity types. The `name` key comes
from the first label, sanitized to `customPropertyName`. Later edits change `displayName` only.

**Header.** An Add menu offers "Child term" ("Gets this term's properties") and "Property"
("Define a new property on this term").

**Create form.** `AddGlossaryTermForm` gains a Properties section. `GlossaryTermDrawer`, which
builds the form (`useGlossaryTermIntakeForm`, `:73`), also fetches the parent's
`effectiveProperties` and the glossary's definitions, and lists them as "↳ <term>" or "From
glossary" with an empty value field. Required ones must be filled before the form submits.
Add-property rows declare new properties with a name, type, enum options or entity types, and
value. The section notes "Pick each property's type now; you can't change it after the term is
created."

**Terms table.** The glossary's terms table gains a Properties column with "N set" and "N missing",
where missing counts required properties with no value.

## Native ontologies

ADR:2026-10-17-glossaries-do-not-own-ontology-models removed OWL modeling from glossaries. Its v2
amendment allows term properties, because they are governance metadata, not ontology definitions.
That still holds when a glossary declares them. They have no IRIs, the RDF projection leaves them
out, and they do not bring back `attributes` or `effectiveAttributes`. Native ontologies stay the
only place to author OWL properties and axioms. Term properties and native DATA properties share
datatypes, enumerations and units, so a later change could promote one to the other.

## Separate lists of terms

A glossary declares the properties of its list. Glossary `Applications` declares `slaTier` (`enum`
Gold, Silver or Bronze) and makes it required. Every term in the glossary, at any depth, shows
`slaTier` and must set its own value. Glossary `Business Processes` declares its own set. Related
terms link applications, processes and data terms, and glossary labels link terms to data assets,
as they do today. A term can still add properties for its own subtree.

Custom properties on the glossary entity itself already work in the API (`glossary.json:120`). The
UI lacks a Glossary entry under Settings > Custom Properties (`GlobalSettingsClassBase.ts:901` lists
only Glossary Term) and a Custom Properties tab on the glossary page. Delivery step 7 adds both. They
hold values about the glossary itself, which term properties never do.

## Alternatives considered

| Option | Why it lost |
|---|---|
| A `criticalDataElement` entity with asset mappings it owns | It duplicated the glossary hierarchy, approval, labels and the Assets tab. |
| A glossary type that switches on term-declared properties | The type added nothing the properties need. |
| Glossary term custom properties, scoped to glossaries and terms | A custom property extends a type's schema. Scoping it per instance would make every reader of `extension` resolve names per term, and it confuses custom properties with instance data. |
| Native ontology DATA properties bound to terms | Native ontologies store no values, authoring them needs the Ontology Studio, and ADR:2026-10-17-glossaries-do-not-own-ontology-models keeps glossaries out of OWL modeling. |
| Inherited values (v1) | A value is a fact about one term. An inherited value hid which term owned it, and it needed an empty list as an explicit absence, a `valuesFrom` field, and override and reset actions in the API and UI. Customer feedback on the prototype found that confusing. |
| Properties declared only on terms (v1) | A glossary-wide property set needed a root term that every term sat under. Declaring on the glossary removes that workaround. |

For deleting a property, or turning its inheritance off, while terms in scope hold values:

| Option | Why it lost or won |
|---|---|
| Refuse with 409 until no term in scope holds a value | The owner cannot delete their own property until other owners clear every value, one term at a time. |
| Delete only the definition and leave the stored values | Resolution would ignore them, but declaring the name again would bring them back, and every term would carry dead keys. |
| Remove the values in scope in the same transaction | Chosen. The result is immediate and final, and it matches how deleting a custom property or a glossary term treats dependent values. |

For enforcing a required property:

| Option | Why it lost or won |
|---|---|
| Warn only, in the UI | Nothing stops an API client, a bot or an import from leaving the value empty, so the property is required in name only. |
| Check only when a term is created | Existing terms never get the value, and a term created before the property became required stays empty. |
| Check on every write of the term's content | Chosen. It is strict and can block writes, see [Required properties](#required-properties). The impact count and the confirmation make the cost visible first. |

For storing reference values:

| Option | Why it lost or won |
|---|---|
| Rows in `custom_property_reference` only, as custom properties do | The values would leave the term's JSON, so they would not version, diff or go through approval with the term. |
| Ids in `propertyValues` and no index | Nothing would remove an id when its target is hard-deleted, and finding the terms that reference an entity would need a scan of every term. |
| Ids in `propertyValues`, indexed in `custom_property_reference` under a marker `columnKey` | Chosen. The term's JSON stays the source of truth, and the existing table handles target deletion. |
| A separate `holderType` value instead of the marker | `holderType` names the holder's entity type everywhere else, and a fake type would break that. |

Values are lexical strings, not typed JSON values. Typed values would let one key hold a number on
one term and a string on another, and the generated models would type them as `Object`. Values are
keyed by property name, not by a generated id. Names are readable in the API, and the price is that
a property cannot be renamed.

## Not in v1

- Search on property values, RDF projection and MCP tools for term properties.
- Renaming a property.
- A move that drops values no property covers under the new parent.
- A `createMany` batch in which a child sets a value for a property that its new parent declares in
  the same batch. Each term is checked against stored entities only.
- Property tiers scoped to a business unit or domain. Properties come from the glossary and the
  term chain only.
- A "Set by" column that shows who set each value. The term's version history holds it.
- Setting up properties under Settings > Custom Properties, as term types. It would re-open the
  rejected "glossary term custom properties scoped to glossaries and terms" alternative.

## Testing

**Unit tests.** Table-driven tests for the four pure classes. `GlossaryTermPropertyValues` covers
each datatype's valid and invalid lexical forms, including `date`, the `markdown` cap and UUID forms.
`GlossaryTermPropertyResolver` covers own-only values, ordering of own, ancestor and glossary
definitions, and the race edge cases. `GlossaryTermPropertyRules` covers every 400 and 409 rule and
the required check with its exemptions. `GlossaryTermPropertyPermissions` covers the diff, for
added, changed and removed definitions.

**`GlossaryTermPropertiesIT`.** The fixture is glossary `Data Glossary`, which declares `dataSteward`
(`entityReference` to `user` or `team`, not required at first). Term `Customer` declares
`regulatoryScope` (`enum` GDPR or CCPA, multi-valued, inheritable) with values `["GDPR"]`, and
`retentionDays` (`integer`, unit `days`, not inheritable) with `["365"]`. `Customer.Email` and
`Customer.Email.Work` store nothing. `Customer.Phone` stores `["CCPA"]`, and `Customer.Phone.Mobile`
stores `["GDPR", "CCPA"]`.
- `Customer.Email.Work` returns `regulatoryScope`, with `inherited: true`, `declaredBy` `Customer`
  and `values: []`, then `dataSteward`, with `declaredBy` `Data Glossary`. `retentionDays` is
  absent.
- `Customer.Phone` returns `["CCPA"]` for `regulatoryScope`, and `Customer.Email` returns `[]`,
  although `Customer` stores `["GDPR"]`.
- A PATCH that sets `[]` leaves no key in the stored `propertyValues`.
- `Customer.Email` setting `retentionDays` gets 400. On `Customer`, `retentionDays` set to `["abc"]`
  gets 400, `regulatoryScope` set to `["HIPAA"]` gets 400, and two values for `retentionDays` get
  400. A property named `a/b` gets 400. A `markdown` value of 65,537 characters gets 400. A
  `dataSteward` id of a table gets 400, and an unknown id gets 400.
- A glossary definition that carries `inheritable` gets 400.
- `Customer.Email` declaring `RegulatoryScope` gets 409 that names `Customer`. `Customer.Phone`
  declaring `DataSteward` gets 409 that names `Data Glossary`. `Data Glossary` declaring
  `retentiondays` gets 409 that names `Customer`.
- `Customer` changing `enumValues` to `[GDPR, HIPAA]` gets 409 that names `Customer.Phone`. Setting
  `multiValued` to false while a term stores two values gets 409. Removing `team` from
  `dataSteward`'s `entityTypes` while a term references a team gets 409.
- The impact endpoint for `regulatoryScope` on `Customer` returns 3 terms with values,
  `Customer`, `Customer.Phone` and `Customer.Phone.Mobile`, and 2 missing, `Customer.Email` and
  `Customer.Email.Work`. The glossary's impact endpoint for `dataSteward` counts every term.
- `Data Glossary` making `dataSteward` required succeeds. A PATCH of `description` on a term with no
  `dataSteward` then gets 400 that names `dataSteward`. A PUT from the ingestion bot gets the same
  400. A soft delete, a restore, a follow and a vote succeed. Setting the value succeeds, and the
  description PATCH then succeeds. Creating a child without a `dataSteward` value gets 400. Moving a
  term from another glossary into `Data Glossary` without the value gets 400 by PATCH and by
  `moveAsync` before the job starts.
- A CSV import that creates a term in `Data Glossary` while `dataSteward` is required fails for
  that row, dry run included, and names `dataSteward`. A row that carries the value in its
  `properties` cell succeeds.
- Hard-deleting the team that `Customer.Phone` references removes its reference row. The next GET
  shows no reference, and the next write of `Customer.Phone` removes the id from `propertyValues`.
- A caller who may not view the referenced team does not see it in `effectiveProperties` or
  `propertyValues`. A PATCH from that caller that sets `dataSteward` to a user keeps the team id.
- A `glossaryTerm` custom property named `dataSteward` of type `entityReference`, set on the same
  term and then deleted, leaves the term property's reference rows in place.
- `Customer` deleting `regulatoryScope` returns 200. `Customer` gets a new version whose change
  description lists the deleted definition and `propertyValues.regulatoryScope`. `Customer.Phone`
  and `Customer.Phone.Mobile` no longer store the key. Each of them that held a value is one
  version on, with the value under `fieldsDeleted`, and has a change event of its own. The impact
  endpoint then returns 0.
- `Data Glossary` deleting `dataSteward` removes the key and the reference rows from every term in
  the glossary, with a change event for the glossary and one for each term that held a value.
- A soft-deleted term below `Customer` that stored a value no longer stores it after the deletion
  and a restore.
- Turning `inheritable` off on `Customer` keeps `Customer`'s values and removes the entries below.
- An entry written directly to the row of `Customer.Email` for a name nobody declares disappears when
  `Customer` declares that name as inheritable, or when `Data Glossary` declares it.
- Moving `Customer.Phone` under a root term in a glossary that declares nothing gets 409, by PATCH
  and by `moveAsync` before the job starts. Moving it under a root term that declares a compatible
  inheritable `regulatoryScope` succeeds and keeps `["CCPA"]`.
- A PATCH that changes only `propertyValues` bumps the version, and an approval workflow that
  enforces review holds it. A PUT without the stored fields keeps them. A CSV export and re-import
  keeps them. A GET then PUT of `Customer.Phone` leaves its stored fields unchanged.
- A held value edit, whose property `Customer` deletes before approval, reports that it can no
  longer be applied.
- Permissions. A user granted only `CreateProperty` on `Customer` can add a definition and gets 403
  on changing or removing one. A user granted only `EditPropertyValues` can PATCH values and gets
  403 on `propertyDefinitions` and on `description`. A user granted `EditAll` can do all four. A
  deny of `DeleteProperty` beats `EditAll`, by PATCH and by PUT.
- Listing 5 terms and listing 50 terms with `fields=effectiveProperties` run the same number of SQL
  statements. Deleting a property that 2 terms below hold and one that 200 hold also run the same
  number. The test counts statements with a JDBI `SqlLogger`, as
  `OntologyReleaseReviewListTest.java:350-362` does.
- Glossary `Applications` declares `slaTier` as a required `enum` of Gold, Silver and Bronze. A term
  at depth 3 shows `slaTier`, and creating it without a value gets 400.

**End to end.** Playwright `playwright/e2e/Pages/GlossaryTermProperties.spec.ts` declares a property
on a glossary and on a parent term, creates a child and fills its required value, checks the
"From glossary" and "↳ <term>" sources, checks that the child shows no value for a property its
parent has a value for, makes a property required through the confirmation with its count, and
deletes a property through the confirmation dialog.

`GlossaryModelBoundaryTest` stays unchanged and passing.

## Delivery

Each step ends in a check before the next starts.
1. This design, its record and the 2026-10-17 amendment.
2. Backend model and term-level rules. The glossary and term schemas and regenerated models, the
   new datatypes, own-only values, the required check, rules 1 to 4, resolution, the field fetcher
   and the write paths. Part 1 of `GlossaryTermPropertiesIT`, and unit tests for the pure classes.
3. Backend scope rules. Rules 2 and 5 to 9 across glossaries and subtrees, both impact endpoints,
   `validateMoveOperation` and the CSV checks. Part 2 of `GlossaryTermPropertiesIT`.
4. Permissions. The four operations, the `isEditOperation` change, the diff authorization and the
   removal of `EditGlossaryTermProperties`. The default-policy migration that grants Data
   Steward `EditPropertyValues`.
5. Entity references. The reference rows under the marker, resolution, the view filter and the
   write-back rule. Part 3 of `GlossaryTermPropertiesIT`.
6. UI. The term and glossary sections, the property modal, the required confirmation, the
   create-form section, the delete confirmation and the shared enum and reference editors, with
   Jest, Playwright and the `ui-pr-recording` video.
7. Glossary custom properties in the UI. This step does not depend on steps 2 to 6.

Every step runs `make java_affected_run` in the MySQL lane (`-Pmysql-elasticsearch`),
`mvn spotless:apply`, `python3 scripts/check_generated_models.py --check` and `make harness-check`.
UI steps also run the `ui-checkstyle` skill. No step adds DDL. `.github/java-tests/impact-map.json`
gains a pattern for the new IT.

## Changes in v2

Customer feedback on the prototype changed these points of v1 on 2026-11-30.
1. A glossary declares properties in `propertyDefinitions`, and they apply to every term in it.
   `declaredBy` can name a glossary. Name uniqueness and the no-shadowing rule span the glossary,
   the ancestor chain and the term.
2. Values are not inherited. In v1 a term without an entry showed the nearest entry above it, an
   empty list was an explicit absence that the terms below inherited, `valuesFrom` named the source
   term, and the UI offered Override, Clear and Reset with "Overridden here" badges. v2 removes all
   of that. An empty list is normalized away.
3. `EditGlossaryTermProperties` is replaced by `CreateProperty`, `EditProperty`, `DeleteProperty`
   and `EditPropertyValues`.
4. New datatypes `markdown` and `entityReference`, and a new definition field `entityTypes`.
5. A definition can be `required`, enforced on every write of a term's content.
6. The impact endpoint serves glossaries and counts terms missing a value.
7. The UI exposes `inheritable` on term properties as "Apply to child terms".

## Changes from the approved plan

Working out the lifecycle changed these points of the plan approved on 2026-11-12. They still hold
in v2.
1. Deleting an inheritable property, or turning `inheritable` off, removes the values below
   instead of returning 409.
2. Declaring an inheritable property, or turning `inheritable` on, first removes stale entries for
   the name below (rule 7).
3. The server removes the declaring term's own entry when its definition is deleted. The client no
   longer has to send that removal.
4. A new read endpoint, `impact`, feeds the confirmation dialog.
5. Property names follow `customPropertyName` instead of `entityName`, because `entityName` allows
   `/` and `~`, which break JSON Patch paths.
6. The new fields are returned only when `fields` names them.
7. A 256 KiB cap applies to a term's serialized definitions and values.
8. The checks also run in the `validatePatch` hook, so an approval request fails at submission
   rather than after approval.

## Changes in v4

Review on 2026-12-03 decided these points.
1. The Data Steward policy gains `EditPropertyValues` on `glossaryTerm`, and a 2.2.0 migration
   appends the rule to a stored policy.
2. The glossary CSV gains a `properties` column, and a CSV import enforces required properties from
   it, see [CSV properties column](#csv-properties-column).
3. Vote, follower, delete and restore responses show the term as a read shows it. A reference the
   caller may not view is left out of the values and of their changes.
4. A term with nothing in scope reads with no `effectiveProperties`, not an empty list.

Known limits, not fixed.
- The scope lock does not cover a bulk create or update of terms, and a removal from a very large
  subtree holds it long enough for other writes to time out. The ADR lists these limits.
- Reference validation tells a caller whether an id names an entity.
- A CSV import records no property change in the term's version.

## Open questions

- Should `EditPropertyValues` be evaluated on the declaring glossary or term instead of the term
  whose values change? This design evaluates it on the edited term, so owner and domain conditions
  of that term apply.
- Should a move be able to drop the values that no property covers under the new parent, after a
  confirmation, instead of returning 409?
