# Menu

## Metadata

| | |
| --- | --- |
| **Name** | Menu |
| **Category** | Navigation |
| **Status** | Removed — replaced by core components |
| **Styles** | None (the Ant Design `Menu` and its `menu.less` styles are gone) |
| **Component** | `Dropdown` from `@openmetadata/ui-core-components` for action menus |

## Overview

The Ant Design `Menu` this spec described (`.custom-menu`, `.custom-menu-v1`, `.ant-dropdown-menu`)
no longer exists: Ant Design is not installed, and UntitledUI through
`@openmetadata/ui-core-components` replaced it.

- **Action menus** (a button that opens a list of actions): use the core `Dropdown`. See
  [`specs/untitled/`](../untitled/) and the component's own props for its API.
- **Other navigable lists**: compose core components; do not reintroduce a bespoke menu style.

## Cross-references

- [Drawer](drawer.md) · [Pagination](pagination.md) · [Button](button.md)
- Foundations: [Color](../foundations/color.md), [Spacing](../foundations/spacing.md), [Typography](../foundations/typography.md)
