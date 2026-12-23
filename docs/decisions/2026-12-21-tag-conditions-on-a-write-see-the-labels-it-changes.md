# A label edit is authorized again with the labels it changes, for matchAnyClassification

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `TagEditAuthorizationIT`; `AssetsTabAuthorizationIT`; `PolicyResourceIT`
  (`matchAnyClassification` cases); `RuleEvaluatorTest`; `JsonPatchUtilsTest`; `PolicyPushdownTest`
- **Related:** #33192, ADR:2026-10-21-domain-moves-are-authorized-in-the-write-pipeline,
  ADR:2026-10-30-deleted-policy-condition-references-become-false

## Context
`EditTags` covers every tag, and the tag conditions (`matchAnyTag`, `matchAllTags`) read the tags
the entity already carries. So a deny meant to keep users off one classification fails both ways:
adding that classification's tag to an untagged asset passes (nothing to match yet), and adding any
other tag to an asset that carries it is refused. The labels a PATCH changes were already computed
to pick its operations, then dropped. A PUT, a bulk PUT and a CSV row ask only for `EditAll`, which
a deny on `EditTags` never matches, so they were not checked for labels at all.

## Decision
- `matchAnyClassification('<classification>', ...)` is true when the write adds or removes a label of a
  named classification, at any depth (`C.Tag`, `C.Tag.Child`), including tags created after the
  policy. Classification names compare as FQN parts, so a needlessly quoted spelling matches. It reads `ResourceContextInterface.getChangedTags()`, empty for a read and for a write
  authorized before its entity is built, so it is false there. It is named like its siblings
  (`matchAnyTag`, `matchAnyCertification`), as #33192 asks, but unlike them it reads the labels
  the write changes, not the labels the entity carries.
- `EntityRepository` authorizes the label operations of the labels a write changes
  (`JsonPatchUtils.mapTagToOperation`) once more, against `ChangedTagsResourceContext`: the stored
  resource plus those labels. It runs where the domain move is checked: `admit` (PATCH, PUT, CSV
  rows, Assets tab, task resolution), the patch preview, the bulk PUT loop, and the CSV batch, which
  takes a refused row out of the batch and its per-row fallback and fails it, with the column rows
  queued with it; a row whose entity was deleted meanwhile is refused the same way. A dry run makes
  the batch's check too, a gated row's included. `PUT /tables/{id}/dataModel` writes
  labels outside the pipeline and makes the same check on the labels it merges. System writes are
  not checked, except a write recorded for the account named `admin` when that account has no
  admin rights (`answersForWrite`, as for other repository checks).
- Changed labels are matched by tag and source at the object that carries them, as the updater
  stores them (`JsonPatchUtils.changedLabels`). A column or field is that object by its exact
  name, so reordering columns changes no label, while moving a label to another column (or a
  case-only rename) does. One whose type changes is dropped and re-added: with the labels the write
  sends it, or, for a column or search index field sent with none, its old ones, which those
  updaters carry forward (a topic or API schema field's are dropped). A field the updater keeps
  when a write leaves it out is compared as kept (`keptByUpdater`; a table's data model). DERIVED labels (inherited
  from a parent, implied by a glossary term) are never stored and are not counted. A PUT keeps
  stored labels it does not send, so it is checked for the labels it adds; an override PUT also for
  those it replaces within the classifications it sends; a CSV row imported as a PUT for those it
  replaces on the entity itself; a PATCH and the CSV batch for every label they add or remove.
- The changed labels are known only once the write's entity is built, so `matchAnyClassification` belongs
  in a Deny rule on the operation those labels map to (`EditTags`; `EditTier` for Tier). An Allow
  rule with it grants nothing, and a Deny on `!matchAnyClassification(...)` refuses every label edit.
- `matchAnyClassification` names classifications only. A classification's rename and hard delete rewrite
  it (`PolicyConditionUpdater.CLASSIFICATION_FUNCTIONS`); a glossary's do not, so a glossary that
  shares the name cannot rewrite the deny to `false`. List filtering translates it to `false`.

## Consequences
- A tag a user applies through a glossary term is not checked: the term's DERIVED tags are not the
  write's labels. Guarding those needs a deny on `EditGlossaryTerms` for the term.
- Because the second pass asks for the label operations, a PUT, bulk PUT or CSV row that changes
  labels now also meets existing denies on `EditTags`, `EditTier` or `EditGlossaryTerms`, as the
  same change made by PATCH already did.
- Certification is stored apart from `tags` (`certification.tagLabel`), so it is not one of a
  write's labels: `matchAnyClassification` never matches it. Guard it with a deny on `EditCertification`.
- A create is authorized by the `Create` operation alone, as before, so the labels a new entity
  starts with are not checked: `matchAnyClassification` guards edits of existing entities.
- A PUT or import that drops a column drops that column's labels with it, and they count as
  removed labels.
- Bots are checked like users. A deny that should not reach ingestion or auto-classification (which
  writes classification tags) needs a role or `!isBotUser()` exemption in its condition.
- A governance workflow that sets a label for a user (`SetEntityAttribute`, a task's field action)
  writes as that user impersonated by `governance-bot`, which is not a system write, so the user's
  denies apply to it, as they already do to the domain it sets.
- A new write path is covered when it goes through the repository's write pipeline; one that stores
  labels around it must call the same check.
- Cost: every user write to a taggable entity diffs the labels of its stored and updated entity
  (two JSON walks); one that changes labels adds a policy evaluation. The CSV batch also loads the
  stored entities of its update rows with the PUT fields once more, and a dry run loads each row's.
