# Glossaries and glossary terms declare properties, and each term holds its own values

- **Status:** Accepted
- **Revisions:** v1 2026-11-12 (initial) · v2 2026-11-30 (glossaries declare properties, values are not inherited, generic property operations, `markdown` and `entityReference` datatypes, required properties) · v3 2026-12-03 (a PATCH is authorized by the change it makes and applied to the term as its author was shown it, in the repository; change descriptions and versions name only viewable references) · v4 2026-12-03 (Data Steward grant, CSV `properties` column, vote and delete responses show only viewable references) · v5 2026-12-03 (an absent property container is patched as empty, so a first write appends) · v6 2026-12-08 (a restoring PUT that changes property content is checked in full; governance workflows skip the required-value check; held changes that no longer fit are refused at approval; a term that loses a value to a definition change gets a version and a change event, the glossary's row orders definition changes and term writes, and a change event records the stored change and is filtered for each reader) · v7 2026-12-11 (required values are checked on the writes that set properties, and a write that changes no property content of a term without values reads no scope)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `reviewer`
- **Related:** `docs/plans/2026-11-12-glossary-term-properties.md`, #37819,
  ADR:2026-10-17-glossaries-do-not-own-ontology-models, ADR:2026-11-03-input-parsing-is-bounded,
  ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view,
  ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order

## Context

Governance teams keep a property set per glossary and per glossary term. A nested term gets some of
its parent's properties and adds its own. Each list of terms, such as applications and business
processes, needs its own property set. Custom properties cannot hold this. A custom property extends
an entity type's schema, applies to every entity of that type, and keeps its values in
`entity_extension`. A glossary or term needs properties of its own instance, the way an ontology
class has properties that its subclasses get.

Four designs were dropped.
- A separate `criticalDataElement` entity with its own asset mappings. It duplicated the glossary
  hierarchy, approval, labels and the Assets tab.
- A glossary type that switched term properties on. It added nothing the properties need.
- Glossary term custom properties scoped to glossaries and terms. It made a type-level schema
  extension behave per instance.
- Native ontology DATA properties bound to terms. Native ontologies store no values, and glossaries
  stay out of OWL modeling.

v1 also let values inherit down the term tree. Customer feedback on the prototype dropped that. A
value is a fact about one term. An inherited value hid which term owned the fact, and it needed an
empty list as an explicit absence, a `valuesFrom` field, and override and reset actions in the API
and UI. The same feedback asked for glossary-wide properties without a root term, long text,
references to users, teams and assets, required properties, and permissions in the platform's
generic shape.

## Decision

- A glossary declares at most 50 properties in `propertyDefinitions` and stores no values. A term
  declares at most 50 and stores values in `propertyValues`, a map from property name to a
  non-empty list of lexical strings. Both live in the entity's JSON. Custom properties and
  `extension` do not change.
- A definition (`type/glossaryTermProperty.json`) has a `name` that follows `customPropertyName` and
  never changes, and a `datatype` of `string`, `markdown`, `integer`, `decimal`, `boolean`, `date`,
  `dateTime`, `enum`, `url` or `entityReference`, which never changes. `entityTypes` is required for
  `entityReference`. `displayName`, `description`, `enumValues`, `unit`, `multiValued`,
  `inheritable` and `required` are optional. `required` defaults to false.
- `inheritable` applies to term definitions, and an absent flag means true. A glossary definition
  that carries the flag returns 400, because a glossary's properties always apply to all its terms.
- `effectiveProperties` is computed on read and never stored. It lists the term's own definitions,
  then the inheritable definitions of its ancestors, nearest first, then its glossary's.
  `declaredBy` names a glossary or a term. Definitions inherit and values do not. A term shows only
  the values it stores. An empty list is no value, and the server removes the key before storing.
- Within any term's effective properties, names are unique ignoring case and nothing is shadowed,
  across the glossary, the ancestor chain and the term. A clash returns 409. A move to another
  parent or glossary re-checks the rules against the new glossary and ancestors.
- Values are checked with Jena's XSD datatypes, `enum` values against `enumValues`, and
  `entityReference` values as ids of stored entities of a listed type. A `markdown` value holds at
  most 65,536 characters and any other value 2,048. A property holds at most 100 values, an
  enumeration 2 to 1,000 values, and a term at most 256 KiB of serialized definitions and values.
- Reference ids live in `propertyValues` and are indexed in `custom_property_reference`, written in
  the term's transaction, with `holderType` `glossaryTerm` and `columnKey` `#glossaryTermProperty`.
  The marker keeps them apart from custom-property rows, which use an empty `columnKey`. A hard
  delete of a target removes its rows. Resolution drops ids that have no row, and the term's next
  write removes them. `effectiveProperties` carries the resolved references. Both fields name only
  targets the caller may view, and so do the changes of values in a term's change descriptions and
  in its stored versions. A write adds back the stored ids the caller was not shown, each where it
  is stored, except that a value the caller sets for a single-valued property replaces a hidden
  one, because hiding protects reading the target, not the slot.
- A PATCH is applied to the term as its author was shown it: without the ids the author may not
  view, the change descriptions and `effectiveProperties`. An index, a `test`, a `copy` and the
  error of a patch that cannot be applied then mean what the author saw. The repository stores the
  difference between the stored term and the result, so the write names only what changed. An
  admin, and any author shown every value the term names, has the patch applied as sent.
- A glossary or term stores no empty property container, and a PATCH treats an absent
  `propertyDefinitions` or `propertyValues` as empty when it writes inside it. The UI therefore
  appends a definition with `/propertyDefinitions/-` and sets a value at `/propertyValues/<name>`,
  never by writing the whole list or map. Two editors who both read a term without properties then
  both keep what they save, where a whole-container `add` from the second would replace the first.
- A create of a term, or an update that changes its definitions, values or placement, returns 400
  naming the missing properties when its effective properties include a required property with no
  value. An update that changes none of them, such as a description edit, a rename, a delete, a
  restore, a follow or a vote, is not checked for required values (v7). A write made by a
  governance workflow, as `governance-bot` or impersonating it, such as the approval's status change
  or a Set Entity Attribute task, skips this check and only this one. Type, declaration and
  permission checks still run.
- Deleting a definition removes the values stored for it in its scope in the same transaction. For
  a glossary that is every term in it. For a term it is the term's own entry and, if inheritable,
  every entry below. Turning `inheritable` off removes the entries below. Soft-deleted terms are
  included. Declaring a glossary property or an inheritable term property, or turning `inheritable`
  on, first removes stale entries for that name in the new scope.
- The removal is immediate and is not held for approval. It is recorded as a write of each term
  that held a value. That term gets a new version whose change lists the value it lost under
  `fieldsDeleted`, and a change event. Both name the user who changed the definition. A term that
  held no value is not written. `GlossaryTermPropertyPurge` writes the versions and the rows in the
  transaction of the definition change, 100 terms at a time, on rows it locks as it reads them.
  After the commit it records the events and refreshes the graph, from the rows as they are then.
  The search document of a term carries none of its property fields, so it is not rewritten. Its
  `version` and `updatedAt` follow at the next write of the term or the next reindex.
- The change event of a removal starts no workflow run. An event-based trigger skips a term
  change that only takes away values of properties the term no longer has; the definition change
  is what a workflow reviews.
- The row of a glossary is the lock on the property scope of every term in it
  (`GlossaryPropertyScopeLock`). A write that changes property definitions, on the glossary or on
  a term, or that moves a term to another parent or glossary, holds the row with `SELECT ... FOR
  UPDATE`. Every other create or update of a term holds it with `FOR SHARE`. The lock is decided
  before the transaction opens and is taken before the transaction's first plain read, the rule
  that ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order set for its guard
  rows. A write that also moves domains takes that record's lock first. The values of a term are
  checked inside the transaction, for an update and for a create, so a check never runs beside a
  change of the definitions it reads.
- A change event records what the write stored. The response of the write still shows its caller
  only the references the caller may view. Each reader of an event is filtered when it reads, as a
  read of the term is. That covers a stored version, the events API for a bot, and the audit log
  for a reader who reached its entries through view access to an entity or a service. An admin, a
  holder of the `AuditLogs` operation, the audit export and the destination of an alert read the
  event as recorded. The activity feed shows a change of property values as an update of the term
  and carries no values.
- A change event records the reference lists and custom property values of an entity as the
  response of its write showed them to the writer, as before. The readers of events filter only
  glossary property values, so recording the stored lists would show them to those readers.
- A change to `datatype` returns 400. A change to `enumValues`, `entityTypes` or `multiValued` that
  would break a stored value returns 409, and so does a move that would leave a value without a
  property. Neither removes a value.
- A refused move names, for each term it lists, the property that stops it and the fix: a value
  no property at the new place accepts or a name clash returns 409, a missing required value 400.
  `POST /v1/glossaryTerms/{id}/moveCheck` runs the same check without moving, under the move's
  permission, and the Move dialog and the drag-and-drop confirmation call it before they offer the
  move.
- `CreateProperty`, `EditProperty` and `DeleteProperty` are checked on the glossary or term that
  declares the definition. The server diffs old and new definitions by name, and each added,
  changed or removed definition needs its operation. `EditPropertyValues` is checked on the term
  whose values change. `EditAll` and `All` imply all four, so `OperationContext.isEditOperation`
  also returns true for `CreateProperty` and `DeleteProperty`. An explicit deny beats `EditAll`. No
  default role gains a definition operation. v1's `EditGlossaryTermProperties` never shipped and is
  removed.
- A PATCH needs these operations for the difference between the stored entity and the patched
  one, not for the locations it names. A location in `propertyDefinitions` or `propertyValues`
  carries no operation (`ResourceRegistry.authorizeFieldByChange`), and every other location keeps
  its own, so a patch that also edits another field needs both. The repository makes the check
  before the patch is stored or held for approval, so REST, MCP and bulk edits share it. A patch
  that leaves the properties as stored needs none of the four, and one that cannot be applied
  fails with its own error, a 400 on REST, and writes nothing.
- A PUT follows the rule of `extension`. An omitted field keeps the stored value, a sent value
  replaces it, and a bot's PUT never removes stored definitions or values.
- The UI edits a definition by its index and guards it with a JSON Patch `test` on the name. On a
  400 it rebuilds the patch from a fresh copy, at most 3 times, and stops early when the fresh
  definitions match the ones it patched, because then the 400 is a validation failure.
- The impact endpoint serves glossaries and terms. It counts the terms in scope that store a value
  and the live terms that store none, so the UI confirms a delete or `required: true` with the
  count.
- In v1, search and RDF leave the fields out, and a GET returns them only when `fields` names
  them. The glossary CSV has a `properties` column (v4).

## Consequences

- Properties version, diff and go through approval with their glossary or term. No entity, table,
  relationship type or DDL is added.
- A reader always sees which term a value belongs to. A team that wants one value on a whole subtree
  sets it on each term.
- Deleting a property is immediate and final. The declaring entity's version records it, with the
  value a declaring term loses. Each other term that loses a value gets a version and a change
  event of its own, so alerts, webhooks, the audit log and the activity feed hear of it. The event
  starts no workflow run.
  The cost is one version, one row write and one event for each term that held a value. The
  version before it still shows the value.
- A definition change holds the lock of its glossary until it commits, so other writes of terms in
  that glossary wait for it. A change that removes values from many terms holds the lock for as
  long as it writes them.
- An alert or a webhook can now carry a reference the acting user may not view, because its
  destination receives the event as recorded. An admin configures those destinations.
- A caller who is not an admin sees an id a term no longer holds, in a change description or a
  stored version, only while a definition of its key says what it names, in that version or in
  effect now, and the caller may view the entity. Otherwise the id is left out, and a change whose
  two sides then read the same is not listed.
- The repository checks skip a system write. REST and MCP record every write by the account named
  `admin` as one, so they still check that account when it exists and is not an admin.
- A required property is enforced on the writes that set properties. Adding one, or making one
  required, leaves the terms in scope that lack a value editable: a description, owner or rename
  edit, a bot or ingestion PUT that leaves the properties as stored, and a CSV row that leaves the
  stored values as they are all succeed. The first write that changes the term's definitions or values, or moves it,
  needs the value, whether a person, an integration or a CSV import makes it. A
  workflow's write is the exception: approving a draft term whose scope gained a required property
  after it was written still approves it, and a periodic workflow that sets an attribute does not
  fail on every term without a value. A move under a
  glossary or parent with required properties needs the values first. Hard-deleting the only target
  of a required reference leaves the term without a value. The impact count and the UI confirmation
  show the cost before `required: true` is saved.
- A CSV row is held to the same rule. A new term whose `properties` cell leaves out a required value
  fails its row with the property name, in a dry run and in the import, and a cell that supplies
  the value creates it. A row of an existing term that leaves its stored values as they are and
  does not move it is not checked for required values, so re-importing an unedited export succeeds.
- The Data Steward policy allows `EditPropertyValues` on `glossaryTerm` by default, in the rule
  `DataStewardPolicy-EditPropertyValuesRule`. Stewards set values and still cannot define, edit or
  delete a property. The 2.2.0 migration appends the rule to a stored policy once. The Data Consumer
  policy grants nothing new.
- The glossary CSV has a `properties` column after `extension`. A cell holds `name:value` pairs
  separated by `;`, values of one property separated by `|`, and references as `type:fqn`. A name or
  value that holds a separator, a quote or a line break is quoted. Export writes the term's own
  values and leaves out a reference whose entity is gone or that the exporter may not view. An empty
  cell or a file without the column keeps the stored values, and a non-empty cell sets only the
  properties it names, where `name:` with no value removes that property's value. Definitions stay
  out of the CSV. A row is checked as a write is: datatype, enum, limits, an effective property of
  that name, and a reference that exists and has a listed type. A row that changes the values of an
  existing term needs `EditPropertyValues` on it, so a deny holds; a new term's values need only
  `Create`. The ids the importer may not view stay on the term, as they do for a PUT.
- A server from an earlier release cannot load a glossary or term that stores the fields, or a
  policy that names the new operations, so a rollback strips the fields, deletes the marker rows and
  removes the operations first. The 2.2.0 migration adds `EditPropertyValues` to the Data Steward
  policy on every install, so a 2.1 server cannot read that policy after it runs. A rolling
  upgrade must move every server to 2.2 before the migration runs.
- The v2 amendment of ADR:2026-10-17-glossaries-do-not-own-ontology-models still holds. These
  properties are governance metadata, not OWL, whether a glossary or a term declares them.
- Revisit keeping these on the glossary and term, instead of a separate entity, if a governed term
  needs what a glossary term cannot carry, such as control points or a quality rollup. Revisit the
  scope if properties must come from a business unit or domain.

## Amendment

v2, 2026-11-30. After customer feedback on the prototype, glossaries declare properties too,
values are no longer inherited, four generic operations replace `EditGlossaryTermProperties`, the
`markdown` and `entityReference` datatypes and the `required` flag are added, and the impact
endpoint serves glossaries and counts missing values. v1 resolved a term's value from the nearest
entry up to the declaring term, treated an empty list as an absence the terms below inherited, and
named the source in `valuesFrom`. The body above states the v2 rules.

v3, 2026-12-03. A PATCH was authorized by the locations it names, with the definition difference
added by each resource, and a caller's patch was rewritten operation by operation to keep the ids
the caller was not shown. Both now follow the change: the repository applies the patch to the
term as its author was shown it, stores the difference from the stored term, and requires the
property operations of that difference, for REST, MCP and bulk edits alike. Change descriptions
and stored versions now name only the references the caller may view, and a term that deletes its
own property records the value it loses.

v4, 2026-12-03. Stewards get `EditPropertyValues` by default, and the CSV gets a `properties`
column, which lets an import create a term in the scope of a required property. Vote, follower,
delete and restore responses carry the term, or a change event that carries it, and now show it as
a read does: a reference the caller may not view is left out of the values and of their changes.
A term without definitions, values or properties in scope now reads with no `effectiveProperties`
instead of an empty list.

v5, 2026-12-03. The UI wrote the first definition or value of a term as the whole
`propertyDefinitions` list or `propertyValues` map, because the term had neither. JSON Patch `add`
replaces an existing member, so a second editor working from the same empty copy erased the first
editor's definition or value, and no `test` caught it. The server now patches an absent container
as empty, and the UI always appends or sets one key.

v6, 2026-12-08. A PUT can restore a soft-deleted term or glossary and change its content in the
same write, and the exemption of a restore let that content skip every rule. The exemption now
holds only while the definitions, values and placement equal the stored ones; a restoring PUT that
changes any of them runs the checks and the reference index writes of an edit of a live term.

v6, 2026-12-08. The required-value check made the governance bot's status write fail with 400 when
a property became required while a draft term waited for approval. The approval task was then
resolved, the workflow instance failed with a `BpmnError`, and the error showed only in the
execution history. Periodic workflows that set an attribute would have failed on every term in
scope that lacked a value, on every run. Writes made as `governance-bot`, or impersonating it
(`EntityStatusWorkflows.isWorkflowChange`), now skip the required-value check and no other. Held
changes are decided against the term as it is when a reviewer approves, so a held value change
whose property was deleted in the meantime, or whose term now lacks a value for a property that
became required, is refused with 409 "can no longer be applied", the request stays open and names
the reason, and its requester submits an updated change. A definition change on a glossary that a
workflow gates is held like one on a term, and so are a PUT and a CSV row that change values.

v6, 2026-12-08. Review of #37819 changed what a write records, in two ways. First, a definition
change removed the values below with one update across the subtree. The terms that lost a value
got no version and no event, so alerts, webhooks, the activity feed and event-based workflows
never heard of it, and nothing ordered that update against a write of a term below. Each such
term now gets a version and an event, and the row of the glossary orders the two writes. Locking
only the rows the removal rewrites would not order it against a term that holds no entry yet and
gains one. Locking every ancestor of a term would add a statement and a lock order for each level.
One row for each glossary is coarser and needs neither. Second, a change event was built from the
response of the write, so it carried the view of the user who acted and could miss a reference
that is still stored. Governance teams read alerts, webhooks and the audit log as the record of
what changed. The event now records the stored change, and each reader is filtered when it reads.
The removal records its events after its commit and not inside it. A consumer of events waits 30
seconds for an event that is not yet committed and then skips it, so an event inserted early in a
long transaction could be lost. The event of a removal starts no workflow run: a term whose change
only takes away values of properties it no longer has was not edited, and the definition change
is what a workflow reviews. A run would otherwise send each approved term back into review, and
rejecting it would restore a value with no property.

v7, 2026-12-11. Review of #37819 found that every write of a term loaded its glossary and ancestor
terms, up to three times for one PATCH and also in glossaries that never used properties: the
patch check, `prepare` and the updater each read the scope, and each edit also read the term's
reference rows. On a write that changes no property content, only the required-value check needed
that scope. A property that became required therefore blocked unrelated edits of every term in
scope without a value, and a description fix needed the value first. The check now runs only on
creates and on writes that change definitions, values or placement, and `prepare` no longer reads
the scope for an update, which the updater checks. An edit that changes no property content of a
term without values reads nothing. A term that holds values is still read once by the patch check
and once by the updater: a definition removed since the caller read the term leaves a value in its
copy, and that check drops the value instead of writing it back. A create still reads the scope
before its transaction, which is the only check of a bulk create and a CSV dry run, and again under
the glossary lock. A term that lacks a required value now stays that way until a write sets its
properties. The impact count and the UI confirmation still show how many terms miss a value when
`required: true` is saved.

Known limits, not fixed in v6.
- A bulk create or update of terms, which a CSV import and the bulk API use, stores rows outside
  the flush of a single write and takes no scope lock. Its values are checked before it stores.
- On MySQL a write that runs inside a transaction that has already read keeps the snapshot of that
  transaction. Its check can then miss a definition change that committed while it waited.
- A definition change that removes values from a very large subtree holds its lock long enough
  for other writes in that glossary to reach the lock wait timeout of the database.
- An approved change request locks the row of its term before the scope, and a removal locks them
  in the other order. The database ends one of the two as a deadlock, and it is retried.
- The events of a removal are recorded after its commit, 100 terms at a time. A server that
  stops between the two leaves the versions without the events, as it does for any write. A page
  of events that fails to record is logged, and the other pages are still recorded.
- Two writes of one term are not ordered. A write built from a copy read before a removal can
  store after it and replace the version the removal wrote. Its own check then drops the entry
  again, and its change lists the value as deleted. The event of that write reports the loss, and
  the removal records none for a row it finds replaced.
- Reference validation tells a caller whether an id names an entity: a write with an id that does
  not exist gets 400, and one with an id that exists succeeds, whether or not the caller may view
  that entity.
- A CSV import writes the changed values without a change description, as it does for every other
  field, so the term's version records no property change.
