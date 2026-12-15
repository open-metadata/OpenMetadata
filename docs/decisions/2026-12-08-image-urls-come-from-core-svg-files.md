# An image URL for a core icon comes from its published SVG file

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial) · v2 2026-12-10 (service logos are WebP files in OpenMetadata `assets/img`) · v3 2026-12-15 (illustrations are WebP files in `assets/img`)
- **Deciders:** Rohit Jain
- **Guard:** reviewer; the OMD, Collate and collate-local-webserver builds fail on an import of a missing SVG
- **Related:** open-metadata/OpenMetadata#40094, open-metadata/openmetadata-collate#9436, ADR:2026-11-05-a-core-icon-or-svg-is-deleted-only-after-no-repo-imports-it

## Context
Some callers need an image URL instead of a React icon: service and entity logos drawn as
`<img src>`, graph canvases, the PDF export, and brand marks on the sign-in page. The legacy
`assets/svg` imports gave a URL for free. Moving those icons to core left two choices: render the
component to a `data:` URL at runtime, or import the source SVG the component was generated from.
The runtime serializer repeated work on every logo lookup and had to reproduce React's SVG attribute
casing by hand.

## Decision
A caller that needs an image URL imports the source SVG through
`@openmetadata/ui-core-components/svg/icons/<file>.svg` or `svg/icons-custom/<file>.svg`. Core
exports those two subpaths from its `icons/` and `icons-custom/` folders and does not turn icon
components into URLs at runtime. The image uses the colours in the file; when a URL needs a
different colour, add a coloured copy to `icons-custom/` (as `default-dashboard.svg` does).

## Consequences
The file names under `icons/` and `icons-custom/` are package API that Collate and
collate-local-webserver import by path. Renaming or deleting one follows
ADR:2026-11-05-a-core-icon-or-svg-is-deleted-only-after-no-repo-imports-it. Collate's Vite config
needs an `@openmetadata/ui-core-components/svg` alias because its root alias points into `dist`.
Revisit if logos have to follow the theme, which a static image cannot do.

## Amendment
v2 2026-12-10: service logos (`ServiceIconUtils`, `DataAssetServiceUtils`) are exempt. Every
service logo is a WebP file in `openmetadata-ui/.../src/assets/img/service-icon-*.webp`, imported by
relative path; svg service logos and the service svgs in core `icons-custom/` are no longer used for
them. One file format and one folder means collate-ui and collate-local-webserver import the same
file OpenMetadata renders instead of keeping copies that drift. The rule above still holds for every
other image URL. The old service svgs stay until no repository imports them, per
ADR:2026-11-05-a-core-icon-or-svg-is-deleted-only-after-no-repo-imports-it.

v3 2026-12-15: illustrations are exempt too. A large raster-style picture that is not an icon
(the welcome and upgrade screens, the 404 art, page headings, empty-state and landing artwork) is a
WebP file in the owning UI's `src/assets/img/`, imported by relative path: OpenMetadata's in
`openmetadata-ui/.../src/assets/img`, Collate-only ones in `collate-ui/.../src/assets/img`. These
were heavy SVGs (up to 280 KB) that no caller recolours, so a 2× WebP is smaller and renders the
same. The core-SVG rule above applies to icons and logos only. The svgs they replace stay until no
repository imports them, per ADR:2026-11-05-a-core-icon-or-svg-is-deleted-only-after-no-repo-imports-it
(tracked in open-metadata/openmetadata-collate#9676).
