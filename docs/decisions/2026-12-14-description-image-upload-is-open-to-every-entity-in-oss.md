# Image upload in descriptions is open to every entity in OSS

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Harsha (product), Karan Hotchandani
- **Guard:** `ImageClassBase.test.ts`
- **Related:** #40355, #30145, #27658

## Context
The attachments API (`POST /v1/attachments/upload`) already accepted inline images for any entity
whose description the user may edit, and the description sanitizer kept the `file-attachment` node.
Only the UI held it back: `ImageClassBase.getBlockEditorAttachmentProps` allowed image upload for
Knowledge Pages alone, a condition added without explanation in #30145. Earlier, image upload had
been kept Collate-only; Context Center later brought uploads to OSS.

## Decision
`ImageClassBase.getBlockEditorAttachmentProps` returns `allowImageUpload: true` for every entity
type. Description images upload against the entity's `description` field link; Knowledge Pages
keep the entity-level link.

## Consequences
Users can paste, drop or upload images in any entity description. Uploads still need object
storage configured on the server; the UI has no signal for whether it is, so it does not gate on
it. Restricting upload per entity type again would reverse this record and needs a new one.
