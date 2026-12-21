# A core icon or assets/svg file is deleted only after no repository imports it

- **Status:** Accepted
- **Revisions:** v1 2026-11-05 (initial) · v2 2026-12-10 (`*Application.svg` no longer loaded at runtime) · v3 2026-12-10 (service logos are WebP, not svgs) · v4 2026-12-15 (illustrations are WebP, not svgs)
- **Deciders:** Rohit Jain
- **Guard:** reviewer; `yarn tw-guard` blocks new `assets/svg` imports
- **Related:** open-metadata/OpenMetadata#37093, open-metadata/openmetadata-collate#8278,
  open-metadata/OpenMetadata#40226, open-metadata/openmetadata-collate#9507, ADR:2026-10-13-core-icons-and-buttons-follow-the-figma-icon-spec

## Context
The UI is moving from `openmetadata-ui/.../assets/svg` files to the generated
`@openmetadata/ui-core-components/icons` set. Collate builds against this repository: collate-ui
and collate-local-webserver import OpenMetadata svgs by path (`openmetadata-ui/src/assets/svg/…`,
`@assets/svg/…`, the `src/openmetadata-ui` mirror) and import core icons by name. Deleting an svg
or a core icon export that Collate still imports breaks the Collate build. Many old svgs also baked
their colour into the file, while core icons draw with `currentColor`, so a straight swap loses the
colour.

## Decision
- An `assets/svg` file or a core icon export is removed only when no code in OpenMetadata,
  collate-ui or collate-local-webserver imports it, counting every path form above. Svgs loaded
  by name at runtime (Collate onboarding icons) are never removed this way; `*Application.svg`
  is no longer loaded by name (see Amendment v2).
- Collate moves off an icon or svg in a PR that merges no later than the OpenMetadata PR that
  deletes it. A Collate PR built against an unmerged OpenMetadata branch points its `OpenMetadata`
  submodule `branch` at that branch and resets it to `main` before merging.
- Svgs used only as image URLs for brand or service logos (`getServiceTypeLogo`,
  `ServiceIconUtils`, plugin logos) stay svgs.
- When an old svg baked in a colour, the replacement core icon gets that colour as a `className`
  where it renders. Shared lookups return the class next to the icon
  (`getStatusBadgeClassName`, `STATUS_ICON_CLASS`, `getDimensionIconClassName`,
  `getTaskStatusIconClassName`). The `color` and `fill` props are not used for this.

## Consequences
Deleting an svg or icon needs a search of both repositories, not just this one. Colour lives at
the call site, so the same icon can be tinted differently per surface and follows dark mode
through `utility-*` tokens. To revisit this, Collate would have to stop importing OpenMetadata
assets by path, or the two repositories would have to release together.

## Amendment
v2, 2026-12-10. App logos now render from core icons (`getAppColoredIcon` / `getAppIcon`), and
the `*Application.svg` runtime globs are gone: `ApplicationsClassBase.assets.ts` in
open-metadata/OpenMetadata#40226 and `ApplicationsClassCollate.assets.ts` in
open-metadata/openmetadata-collate#9507. Nothing loads those files by name any more, so they fall
under the first rule like any other svg and can be deleted once no repository imports them. Svgs
that a runtime glob still loads by name, such as the Collate onboarding icons, stay excluded.

v3, 2026-12-10. The bullet "Svgs used only as image URLs for brand or service logos … stay svgs" no
longer covers service logos — they are WebP files in OpenMetadata `assets/img`
(ADR:2026-12-08-image-urls-come-from-core-svg-files v2). The service svgs they replace, in
`assets/img` and core `icons-custom/`, are removed by this record's rule: only after collate-ui and
collate-local-webserver no longer import them.

v4, 2026-12-15. Illustrations are WebP files in each UI's `assets/img`, not svgs
(ADR:2026-12-08-image-urls-come-from-core-svg-files v4). The illustration svgs they replace in
`assets/img` and `assets/svg` fall under this record's first rule: they are removed only after
collate-ui and collate-local-webserver no longer import them (open-metadata/openmetadata-collate#9676).
