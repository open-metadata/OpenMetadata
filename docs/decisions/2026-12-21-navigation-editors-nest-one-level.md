# The classic navigation editors allow a group and its children, never a third level

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** harsh-vador
- **Guard:** `NavigationEditor.utils.test.ts` and `SettingsNavigationPageUtils.test.tsx` (`moveNavNode`
  and `moveNavigationItem` reject an `on` drop onto a nested node, a group nested into another node,
  and a group dropped beside a nested node)
- **Related:** #41055, #41084

## Context
The Settings → Navigation and Persona → Customize → Navigation editors accepted a drop at any depth,
so dragging an item onto a submenu item, or moving a group into or beside one, built a third level.
The save kept it, but the left sidebar draws only a group and its children (`LeftSidebar` renders a
group's children through `renderLeaf`), and the reload in `CustomizeNavigation.ts` rebuilds two
levels. The third level never showed, was lost on reopen, and the next save erased it. Making the
reload recursive was tried first and rejected: it keeps a tree the sidebar cannot render. The
AI-mode sidebar editor already refuses nested drops except onto "More".

## Decision
A navigation tree is at most two levels deep: top-level items, and the children of a group.
`exceedsNavigationDepth` in `SettingsNavigationPageUtils.tsx` holds the limit, and both classic
editors check the tree a move produces, returning the tree unchanged when it is deeper. The check
runs on the result rather than on the drop position, so every way of building a third level is
covered.

## Consequences
An editor cannot save a layout the sidebar cannot draw. A document saved with three levels before
this still flattens on reload, as before. Deeper navigation needs the sidebar to render it first;
only then can the limit be raised, together with the reload in `CustomizeNavigation.ts`.
