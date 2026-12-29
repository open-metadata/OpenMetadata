# File previews never render untrusted HTML and enforce security and size caps

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Context Center / Platform Security
- **Guard:** `FilePreviewer.test.tsx`, `htmlDocument.utils.test.ts`, `PdfRenderer.test.tsx`, `CsvRenderer.test.tsx`, `TextRenderer.test.tsx`, `ContextCenterUtils.test.ts`, `ContextFileResourceTest`, `WordDocumentTest`
- **Related:** #41891, PR #41892, ADR:2026-12-15-csv-previews-cap-at-500-rows-and-the-text-character-limit

## Context

Context Center lets users upload arbitrary files and preview them in the browser. Rendering
untrusted content on OpenMetadata's origin creates same-origin XSS vectors (e.g., opening a
`blob:` URL with `text/html` or `image/svg+xml` in a new tab, unsanitized Markdown/Word HTML, or
unvalidated Word hyperlinks), same-origin credentialed requests via relative `img[src]` paths, and
client/server resource exhaustion via oversized PDF canvases, multi-megabyte text blobs, or
entry-count OOXML zip bombs.

## Decision

File previews never render untrusted HTML; HTML files are previewed as escaped plain text
(`TextRenderer`) rather than rendered in a sandboxed `<iframe srcdoc>`. In addition:

1. **SVG previews** are sanitized with DOMPurify (`sanitizeSvg`, stripping `<script>`, event
   handlers, `<foreignObject>`, and external `href`/`xlink:href`/`src`) before creating an explicit
   `image/svg+xml` `blob:` URL.
2. **Non-raster and download `blob:` URLs** (`FilePreviewer` non-image renderers and `downloadBlob`)
   are forced to `application/octet-stream` so opening them in a new tab cannot execute active
   content on OpenMetadata's origin. Direct server downloads send `X-Content-Type-Options: nosniff`
   and `Content-Security-Policy: sandbox`.
3. **Markdown and Word HTML previews** (`toDocumentHtml`) allow only safe `a[href]` schemes
   (excluding `/\host` and `//host`), block same-origin relative URLs and `data:image/svg+xml` in
   `img[src]`, set `referrerpolicy="no-referrer"` on `<img>`, and force `disabled` on checklist
   checkboxes.
4. **PDF canvases** are clamped to `MAX_PDF_CANVAS_DIMENSION = 4096` pixels per side.
5. **Text and CSV previews** pre-slice blobs at `MAX_PREVIEW_TEXT_BYTES = MAX_PREVIEW_TEXT_CHARS * 4 + 4`
   before decoding UTF-8 text.
6. **OOXML Word archives** (`WordDocument`) reject archives with more than `MAX_ZIP_ENTRIES = 10_000`
   entries and strip hyperlink schemes other than `http`, `https`, and `mailto`.

## Consequences

- Untrusted uploads cannot execute scripts on OpenMetadata's origin or crash the browser/server
  through oversized canvases, blobs, or zip entry counts.
- HTML files show their source text rather than rendered layout; revisiting that requires an
  isolated origin or sandboxed iframe design with its own threat model.
