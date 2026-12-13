# A settings card icon is a bare core glyph on a tile the card draws

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** Rohit Jain
- **Guard:** `SettingsItemCard.test.tsx`; reviewer for Collate overrides
- **Related:** open-metadata/OpenMetadata#39468, open-metadata/openmetadata-collate#9157, open-metadata/openmetadata-collate#9156, ADR:2026-11-05-a-core-icon-or-svg-is-deleted-only-after-no-repo-imports-it

## Context
Classic settings cards drew legacy `assets/svg` files with a 90px rounded tile baked into each
file. The settings modal draws `@openmetadata/ui-core-components/icons` glyphs on a tile coloured in
code, so the two surfaces looked different and the baked tiles did not follow the theme. Collate
adds its own cards through `GlobalSettingsClassCollate`, `PersonaClassCollate` and
`SettingMenuItem` overrides, so the rule has to hold across both repositories.

## Decision
- `SettingMenuItem.icon` is a plain `currentColor` core glyph with no background of its own.
- `SettingItemCard` always draws the tile: 90px, 28px radius, 32px glyph. Its colour is
  `iconClassName` when set, otherwise `getLandingIconColor(index)` for the card's grid position,
  the same cycling the modal's landing pages use. That palette lives in
  `constants/LandingIcon.constants.ts`, shared by both surfaces.
- Entity cards (services, custom properties, search settings, persona entity pages) take
  `iconClassName` from `ENTITY_ICON_MAPPER` through `getEntitySettingIcon`.

## Consequences
Every settings card, in OpenMetadata and Collate, matches the modal and follows dark mode through
`utility-*` tokens. An svg with a baked-in tile passed as `icon` renders as a tile inside a tile,
so a Collate card must move to a core glyph in the same release as any change here. To revisit,
the card would need a full-size path again, which brings back two icon systems.
