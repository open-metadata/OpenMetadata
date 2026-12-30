# Image upload in descriptions is open to every entity in OSS

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** Harsha (product), Karan Hotchandani
- **Guard:** `ImageClassBase.test.ts`, `GlossaryTermDescriptionImage.browser.test.tsx`, `AttachmentResourceIT` (upload, download, 403), `AttachmentResourceTest` (storage-off branches)
- **Related:** #40355, #30145, #27658

## Context
The attachments API (`POST /v1/attachments/upload`) already accepted inline images for any entity
whose description the user may edit, and the description sanitizer kept the `file-attachment` node.
Only the UI held it back: `ImageClassBase.getBlockEditorAttachmentProps` allowed image upload for
Knowledge Pages alone, a condition added without explanation in #30145. Earlier, image upload had
been kept Collate-only; Context Center later brought uploads to OSS.

## Decision
`ImageClassBase.getBlockEditorAttachmentProps` returns `allowImageUpload: true` for every entity
type, and an image block's popover offers the Upload tab whenever `allowImageUpload` is set (other
media still follow `allowFileUpload`). Description images upload against the entity's
`description` field link; Knowledge Pages keep the entity-level link.

`POST /v1/attachments/upload` refuses an upload with a 400 when object storage is missing or
resolves to the NoOp provider. The check runs before the bytes are buffered, handed to the provider
or recorded, so no asset row is left pointing at bytes NoOp would discard.

## Consequences
Users can paste, drop or upload images in any entity description. The UI has no signal for
whether object storage is configured, so it does not gate on it; on a server without storage the
user sees the server's error instead of a silently broken image. Restricting upload per entity
type again would reverse this record and needs a new one.
