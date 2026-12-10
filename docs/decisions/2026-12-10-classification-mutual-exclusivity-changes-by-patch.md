# Classification mutual exclusivity changes by PATCH, and only switches on without conflicts

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `ClassificationResourceIT#patch_classificationMutuallyExclusive_200_OK`,
  `#put_classificationMutuallyExclusive_keepsStoredValue`,
  `#patch_classificationMutuallyExclusive_withConflictingAsset_400`,
  `#patch_classificationMutuallyExclusive_glossaryTermConflict_400`,
  `#patch_classificationDescription_afterSwitchingExclusivityOff_200`,
  `#patch_systemClassificationMutuallyExclusive_400`; `TagsForm.test.tsx`
- **Related:** #40212, #40213 (the alternative: keep it create-only and disable the edit toggle)

## Context

`ClassificationUpdater` reset `mutuallyExclusive` to its stored value on every update, so the
setting was fixed at creation. The classification edit form still offered the toggle, and saving
it reported success while changing nothing (#40212).

Three things made a plain "allow the update" unsafe:

- `CreateClassification.mutuallyExclusive` defaults to `false`. Ingestion re-sends the
  classifications of the source tags it reads with a PUT built without the field
  (`ingestion/src/metadata/utils/tag_utils.py`), so an exclusive classification would be switched
  off on the next run.
- Every write to an asset checks mutual exclusivity on its whole tag list, including the tags its
  glossary terms imply, and a PUT merges the stored tags in before the check. Once a classification
  is exclusive, an asset that already carries two of its tags fails every later PUT or tag PATCH,
  including ingestion re-runs, until a tag is removed by hand.
- System classifications are relied on as seeded. Code assumes an asset has one Tier
  (`WebAnalyticsEntityViewProcessor`, the search document's tier field), and nothing re-seeds the
  value once it is changed.

## Decision

- Only a PATCH changes `mutuallyExclusive`. A PUT keeps the stored value, as it did before.
- A PATCH that changes it on a system classification (`provider: system`, such as Tier) is
  refused with 400, as a provider change is. The UI shows that toggle disabled when editing.
- Switching it off is otherwise always allowed.
- Switching it on is refused with 400 while any asset or field carries two or more tags directly
  under the classification, counting the tags its glossary terms imply and leaving out pending
  glossary labels, as the check on write does. The error gives the count. Nested tags
  (`Classification.Tag.Child`) do not count, since their exclusivity is their parent tag's.
- The rules apply to the request against the value stored when it arrived. In-session
  consolidation first diffs back to the session's first version; that internal pass is neither
  checked nor rewritten.
- The change is recorded like any other field update, so it bumps the version and emits a change
  event.

## Consequences

- The UI edit toggle, which already saves through PATCH, works as shown for user classifications.
- Nothing is removed from assets automatically. An admin clears the conflicts first, then switches
  the classification on. The error gives only a count: `tag_usage` holds hashes, not asset names.
  The count includes soft-deleted assets.
- The check reads before the switch commits, so a tag written to an asset in that window is not
  seen. Switching is a rare admin action; a locking scheme was not worth it.
- `Tag.mutuallyExclusive` is unchanged: it is still updated by PUT and PATCH, with no conflict
  check. Bringing tags under the same rule is a separate change.
