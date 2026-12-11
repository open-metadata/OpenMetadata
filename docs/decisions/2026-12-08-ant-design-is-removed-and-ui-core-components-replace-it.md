# Ant Design is removed and `@openmetadata/ui-core-components` replaces it

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `openmetadata-ui/src/main/resources/ui/package.json` has no `antd` or `@ant-design/*` dependency, so an antd import fails to build; `yarn tw-guard` and review for new `.less` files
- **Related:** open-metadata/openmetadata-collate#8288, ADR:2026-10-28-antd-global-styles-live-on-in-legacy-base-css, ADR:2026-10-11-migrated-antd-components-adopt-core-styling

## Context
`antd` and `@ant-design/icons` were uninstalled, and every component that used them now renders
UntitledUI components from `@openmetadata/ui-core-components`. Records, specs and rules written
during the migration still described antd workarounds (popup containers inside core modals, antd
import restrictions, antd theming through `variables.less`) as if antd were present.

## Decision
- The UI has no Ant Design. New and changed UI uses `@openmetadata/ui-core-components`; nothing
  reintroduces `antd`, `@ant-design/*` or a `.ant-*` selector.
- Workarounds that existed only for antd are retired: the popup top-layer container for antd fields
  inside core modals (ADR:2026-10-12-antd-popups-in-core-modals-use-the-top-layer-container).
- What remains of the legacy stack is `.less` styling, `legacy-base.css` and the `--theme-*`
  variables; they are removed by the LESS→Tailwind work in open-metadata/openmetadata-collate#8288.
- Records whose rule still applies to core components stay in force:
  ADR:2026-10-11-migrated-antd-components-adopt-core-styling (core components keep their own
  styling) and ADR:2026-10-12-dark-mode-targets-ai-mode-core-surfaces-only.

## Consequences
Specs and rules describe core components as the only component library. `rc-virtual-list` (used by
`SelectableList`) and the `less` package stay until their replacements land; revisit this record
only if a second component library is ever proposed.
