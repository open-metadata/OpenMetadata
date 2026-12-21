# The Classic/AI switcher's icons are a BrandClassBase hook, with a Collate fallback

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Shrabanti Paul
- **Guard:** `AppModeSwitcher.test.tsx`, `AppModeSwitcher.utils.test.ts`
- **Related:** #31911 (AI shell moved into OpenMetadata)

## Context

`AppModeSwitcher` imported the Collate stacked-layers mark (`AppModeClassic`, `AppModeAi`) directly,
so OpenMetadata showed Collate's logo on the sidebar "AI mode" trigger and on both popover options.
The product mark is per distribution, and per-distribution marks already go through
`BrandClassBase` (`getMonogram`, `getSidebarLogo`). Collate does not subclass `BrandClassBase`: its
build replaces the whole module with `overrides/BrandClassCollate.ts`, so a method added in
OpenMetadata does not exist in Collate until Collate adds it.

## Decision

`BrandClassBase.getAppModeIcons()` returns `{ classic, ai }`: icon components that take a `size`
prop and are sized by the switcher (`OPTION_ICON_SIZE` for the options, `TRIGGER_STYLES` for the
trigger). OpenMetadata returns its existing monogram (`LogoMonogramOmd`, the sign-in and sidebar mark) for both modes; no switcher-specific artwork.

The switcher reads the icons only through `getAppModeIcons()` in `AppModeSwitcher.utils.ts`, which
calls the method optionally and falls back to Collate's `AppModeClassic` / `AppModeAi` when the
brand class has no such method. Collate keeps relying on that fallback; if it wants different
marks or sizes it defines `getAppModeIcons()` in `BrandClassCollate`, after which the fallback and
its test can be removed.

## Consequences

OpenMetadata never shows another product's mark in the switcher, and Collate needs no change to
keep its own. The optional call must stay while any brand class lacks the method: making it a
plain call breaks every Collate page that renders the sidebar. Both options share one size, so
Collate's AI option icon renders at 23px instead of the 30px it had before.
