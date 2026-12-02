/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/*
 * What each component means, when to use it, and how AI mode in OpenMetadata
 * and Collate uses it. Each story shows its entry as the Docs page description.
 * The usage figures come from a scan of the AI-mode screens of both products
 * (Dec 2026): "N files" is how many AI-mode files import the component.
 * Typography is size/weight in px, per Foundations/Typography rules.
 */
export const SEMANTICS = {
  Box: `
**What it is:** a flex container. Layout goes through props: \`direction\`, \`align\`, \`justify\`,
\`gap\`, \`wrap\`.

**Use for** every row or column of things. **Don't use** a raw \`div\` with \`tw:flex\` — and don't
put colours or borders on a Box when a \`Card\` is what you mean.

**In AI mode** (316 files, the most used component): \`direction="col"\` and \`align="center"\` on
most; \`gap={2}\` (8px) is the default spacing, \`gap={1}\` for title + meta pairs,
\`gap={3}\`/\`gap={4}\` between groups and cards; \`justify="between"\` for a title row with actions
on the right.
`,
  Grid: `
**What it is:** a 24-column grid; \`Grid.Item span\` sets the width.

**Use for** card grids and column splits. **Don't use** for a single row of items — that is a
\`Box\`.

**In AI mode:** \`Grid gap="4"\` > \`Grid.Item span={8}\` is the three-across card grid and the KPI
row. Detail pages split \`span={17}\` main / \`span={7}\` right rail.
`,
  Card: `
**What it is:** a bordered panel with optional \`Card.Header\` (title, subtitle, \`extra\` actions),
\`Card.Content\` and \`Card.Footer\`.

**Use for** any panel, tile or clickable item: KPI tiles, item cards in a grid, section panels on
detail pages. **Don't use** a \`div\` with \`rounded-xl border p-4\`. Inside a modal, drawer or
another surface panel, use \`variant="muted"\`.

**In AI mode** (124 files): \`size="sm"\` for tiles and item cards; \`variant="muted"\` when nested
(AI mode prefers muted where classic uses \`elevated\`); \`isClickable\` for cards that open
something. Almost always \`Card.Content\` > \`Box direction="col"\`.

**Typography:** header title 14/600, subtitle 14/400 tertiary.

**Compose with:** \`FeaturedIcon\` (leading tile), \`Typography\` title + meta pair,
\`BadgeWithDot\` status, \`Button color="link-color"\` "see all".
`,
  Typography: `
**Semantics:** all text goes through \`Typography\`; \`as\` sets the element (\`h1\`–\`h6\`, \`p\`,
\`span\`), \`size\`/\`weight\`/\`color\` set the look. Follow **Foundations/Typography rules**:
14/400 by default, 12px for metadata, 600 for every heading, never \`weight="bold"\`.

**In AI mode** (345 files): \`text-sm\` 53% and \`text-xs\` 30% of all text. The everyday pairs are
a title (\`text-sm\` semibold or medium) over a meta line (\`text-xs\`, \`color="secondary"\`), and
\`ellipsis={{ rows: 2 }}\` on descriptions.
`,
  Button: `
**What it is:** every text button and link-styled action. \`color\` sets the emphasis, \`size\` the
height, \`iconLeading\`/\`iconTrailing\` an icon.

**Use for** actions with a text label. **Don't use** for icon-only actions (\`ButtonUtility\`), for
a choice between options (\`ButtonGroup\`, \`Tabs\`), or for navigation inside text (a link).

**Emphasis:** one \`primary\` per area (create, save, run); \`secondary\` for the others;
\`tertiary\` for low-emphasis actions in dense areas; \`link-color\` for "see all"/"view" links;
\`*-destructive\` for delete.

**In AI mode** (245 files): \`size="sm"\` nearly everywhere; \`size="md"\` only for the create
button in a page header, to match the \`md\` search beside it. Most used: \`secondary sm\`,
\`primary sm\` with \`iconLeading={Plus}\`, \`link-color sm\` with \`iconTrailing={ArrowRight}\`.

**Typography:** 14/500 at \`sm\`, \`md\`, \`lg\`. Avoid \`xs\` (12px) and \`xl\` (16px).

**Compose with:** grouped in \`Box gap={2}\` or \`gap={3}\`, secondary before primary, in
\`PageHeader actions\`, \`Dialog.Footer\` and \`Alert\`.
`,
  ButtonUtility: `
**What it is:** an icon-only button that carries its own tooltip.

**Use for** compact repeated actions: edit, close, delete, copy, expand, ⋯ menus, thumbs up/down.
**Don't use** for a primary action, or without \`tooltip\` — the tooltip is the label.

**In AI mode** (113 files): \`size="lg"\` in headers and drawers, \`size="xs"\` in table rows;
default \`tertiary\` colour; \`tertiary-destructive\` for delete. Icons: \`XClose\`, \`Edit01\`,
\`DotsVertical\`, \`Trash01\`.
`,
  Badge: `
**What it is:** a small non-interactive label. \`BadgeWithDot\` adds a status dot, \`BadgeWithIcon\`
an icon, \`BadgeWithButton\` a remove button.

**Use for** status (\`BadgeWithDot\`), counts next to a title, categories and "Beta"/"Preview"
markers. **Don't use** for anything clickable — use \`Button\` or \`Tag\`.

**Status colours:** \`success\` enabled/succeeded, \`gray\` paused/inactive, \`error\` failed,
\`warning\` needs attention, \`brand\` informational.

**In AI mode** (150 files with \`BadgeWithDot\`): \`size="sm"\` always; \`type="pill-color"\` for
status, \`type="color"\` for neutral labels; a count is \`Badge color="gray" size="sm"\` beside a
section title.

**Typography:** \`size="sm"\` is 12px — always pass it (the default \`md\` is 14px). Never
\`size="xs"\` (10px).
`,
  Input: `
**What it is:** a text field with optional \`label\`, \`hint\`, \`tooltip\`, leading \`icon\` and
validation.

**Use for** free text and search. **Don't use** for a fixed set of choices (\`Select\`) or long text
(\`TextArea\`).

**In AI mode** (67 files): a search is \`Input icon={Search}\` — \`size="sm"\` in toolbars,
\`size="md"\` (\`w-80\`) in a page header. Form fields wire errors with \`isInvalid\` + \`hint\`.
Never force height or font size on it.

**Typography:** label 14/500, value and placeholder 14/400, hint 14/400 tertiary.
`,
  Select: `
**What it is:** a single choice from a list (\`Select.ComboBox\` when the list needs search).
\`MultiSelect\` picks several.

**Use for** choosing one known value in a form or setting. **Don't use** for 2–4 options that should
all be visible (\`RadioGroup\`, \`ButtonGroup\`), or for filtering a list (\`FilterSelect\`).

**In AI mode** (35 files): \`items\` + \`selectedKey\` + \`onSelectionChange\`, default or
\`size="sm"\`.
`,
  Tooltip: `
**What it is:** a short hint on hover or focus.

**Use for** naming an icon-only control or explaining a truncated value. **Don't use** a native
\`title\` attribute, and don't put essential information only in a tooltip.

**In AI mode** (50 files): plain \`title\`, \`placement="top"\`. Icon buttons get theirs through
\`ButtonUtility tooltip\`.

**Typography:** title 12/600, description 12/500.
`,
  Dropdown: `
**What it is:** an action menu: \`Dropdown.Root\` > trigger > \`Dropdown.Popover\` >
\`Dropdown.Menu\` > \`Dropdown.Item\` (with \`Section\`, \`Separator\`).

**Use for** a list of actions on one thing (⋯ row menu, "Create ▾" split). **Don't use** for
choosing a value — that is \`Select\`.

**In AI mode** (48 files): the trigger is \`ButtonUtility icon={DotsVertical}\` or
\`Dropdown.DotsButton\` on rows, or \`Button color="primary" iconTrailing={ChevronDown}\` for a
create menu. Items stay \`size="sm"\` (14px); AI mode often drops item icons.
`,
  Toggle: `
**What it is:** an on/off switch that applies immediately.

**Use for** enabling a feature or agent, settings rows. **Don't use** inside a form that is saved
with a button — use \`Checkbox\` there.

**In AI mode** (39 files): \`size="sm"\` with \`label\` and \`hint\` (the description). Label
14/500, hint 14/400.
`,
  Alert: `
**What it is:** an inline banner with \`variant\` success / warning / error / brand / gray, a title,
text and optional actions.

**Use for** page- or section-level notices: a limit reached, a feature unavailable, a failed run.
**Don't use** for transient confirmation (\`toast\`) or field errors (\`Input hint\`).

**In AI mode** (32 files): mostly \`warning\` and \`error\`; actions as \`Button color="secondary"\`
or \`link-color\` \`size="sm"\` in \`rightContent\`.

**Typography:** title 14/600, body 14/400.
`,
  FeaturedIcon: `
**What it is:** an icon inside a tinted circle or square.

**Use for** the leading visual of KPI tiles, item cards, dialogs, empty states and page headers.
**Don't use** a hand-made \`div\` with \`rounded-xl bg-…\` around an icon.

**In AI mode** (39 files): \`shape="square" size="md" theme="light"\` is the icon tile;
\`color="brand"\` for AI and primary items, \`gray\` for neutral ones, success/warning for KPI
meaning. AI items use \`icon={Stars02}\` (the sparkle).
`,
  PageLayout: `
**What it is:** the page frame: \`PageLayout.PageHeader\` (or \`.Header\`), \`.Content\`, optional
\`.LeftPanel\`/\`.RightPanel\`.

**Use for** every page. **Don't** hand-roll a page wrapper or use the legacy \`PageLayoutV1\` for
new pages.

**In AI mode** (35 files): \`scroll="page"\` for list and detail pages; content in \`Box
direction="col" gap={4} className="tw:px-2"\`. The AI shell itself is a \`PageLayout\` with a
\`LeftPanel\` sidebar.
`,
  PageHeader: `
**What it is:** the page title block: breadcrumb, icon, title, subtitle, badge, actions, and a
footer (usually tabs).

**Use for** the one title of a page — it renders the only 20px heading. **Don't** build a title row
with \`Typography\` instead.

**In AI mode:** \`variant="gradient"\` (classic uses \`flat\`), \`density="comfortable"\`,
breadcrumb inside the header, search \`Input md\` + \`Button md primary\` as actions, \`footer\`
tabs.

**Typography:** title 20/600, subtitle 14/400 secondary.
`,
  Modal: `
**What it is:** \`ModalOverlay\` > \`Modal\` > \`Dialog\` (+ \`Dialog.Header\`, \`.Content\`,
\`.Footer\`), opened by \`DialogTrigger\`.

**Use for** a focused task that blocks the page: create, edit, confirm, share. **Don't use** for
side detail that should keep the page visible (\`SlideoutMenu\`) or a one-line confirm
(\`ConfirmPopover\`).

**In AI mode** (38 files): \`width\` 480–600; \`title\` prop or \`Dialog.Header\`; new dialogs pass
\`dividers="scroll"\`; fields in \`Box direction="col" gap={4}\`; footer \`Button secondary sm\` +
\`Button primary sm\`.

**Typography:** title 16/600. Don't replace it with an 18px or bold title.
`,
  SimpleModal: `
**What it is:** a \`Dialog\` with only a title, body and OK / Cancel.

**Use for** a simple confirmation or message. **Don't use** when the dialog has a form or custom
footer — compose \`Dialog\` instead.
`,
  Table: `
**What it is:** a data table: \`Table.Header\` > \`Table.Head\`, \`Table.Body\` > \`Table.Row\` >
\`Table.Cell\`; wrap it in \`TableCard.Root\` for the bordered frame.

**Use for** lists that need columns, sorting or bulk actions. **Don't use** for a handful of items
with no columns (\`Card\` list).

**In AI mode** (30 files): \`TableCard.Root variant="muted" size="compact"\` > \`Table
size="compact"\` (or \`sm\`), column titles through \`Table.Head label\`, then
\`PaginationCardWithControls\`. The first cell is an icon + name (14/500 primary) + meta (12/400
tertiary); status is \`BadgeWithDot sm\`; row actions are \`ButtonUtility xs\`.

**Typography:** column header 12/600 (pass \`label\`, don't hand-write the header text), cell
14/400.
`,
  Divider: `
**What it is:** a horizontal or vertical separator, optionally with a centred label.

**Use for** separating groups inside a panel, or toolbar groups (\`orientation="vertical"\`).
**Don't** add dividers around a \`Dialog\` header or footer — the dialog owns those.
`,
  ConfirmPopover: `
**What it is:** an "are you sure?" anchored to the button that triggered it.

**Use for** confirming a single destructive or irreversible action on a row or card. **Don't use**
when the confirmation needs input or explanation — use a \`Dialog\`.

**In AI mode** (23 files): default \`destructive\`; \`variant="primary"\` for non-destructive
confirmations. Title 14/600, description 14/400 tertiary.
`,
  Pagination: `
**What it is:** page navigation. \`PaginationCardWithControls\` adds page size and goes in the
footer of a \`TableCard\`.

**Use for** lists and tables longer than one page. **Don't** hand-roll "prev · n / m · next"
buttons.

**In AI mode** (28 files): \`PaginationCardWithControls\` with \`page\`, \`pageSize\`,
\`pageSizeOptions\`, \`total\`.
`,
  EmptyPlaceholder: `
**What it is:** the empty, no-results, error or no-access state of an area. \`variant="features"\`
explains a feature with feature cards and actions.

**Use for** any list, table or panel with nothing to show. In OpenMetadata, call its prefilled
wrappers (\`NoDataPlaceholder\`, \`FeaturesPlaceholder\`, \`SomethingWentWrongPlaceholder\`). The
host needs \`tw:relative\` and a height.

**Typography:** blank — title 14/600, description 12/400 secondary; features — title 18/600,
description 14/400.
`,
  SlideoutMenu: `
**What it is:** a side drawer with \`SlideoutMenu.Header\`, \`.Content\` and \`.Footer\`.

**Use for** detail, history or a secondary form while the page stays visible. **Don't** hand-roll a
fixed \`div\` with a backdrop.

**In AI mode:** \`width\` 520–640; header with a 16/600 title and a 14/400 secondary subtitle.
`,
  FilterSelect: `
**What it is:** a filter trigger that opens a searchable option list; selected values show as a
count or chips.

**Use for** the filter toolbar above a list or table. **Don't use** for a form value — that is
\`Select\`.

**In AI mode:** \`bordered triggerVariant="button" selectionMode="multiple"\`, next to a search
\`Input size="sm"\`.
`,
  ButtonGroup: `
**What it is:** a segmented control of two to five options.

**Use for** switching a view (grid / list) or a short range (7d / 30d / 90d). **Don't** build
segmented filters from raw buttons.

**In AI mode:** \`size="sm"\`, at the right end of a list toolbar.
`,
  Avatar: `
**What it is:** a person's or agent's picture or initials. \`AvatarLabelGroup\` adds name and
subtitle.

**Use for** owners, authors and assignees. **In AI mode:** \`xs\`/\`sm\` in rows and cards. Use
\`sm\` or larger when showing initials (smaller sizes render text below 12px).
`,
  Dot: `
**What it is:** a small coloured status dot.

**Use for** a status next to text where a full badge is too heavy (nav items, legends). For a status
with a label, use \`BadgeWithDot\`.
`,
  Autocomplete: `
**What it is:** a type-ahead input that adds the picked items as chips.

**Use for** picking several entities (users, teams, assets) by searching. **Don't use** for a short
fixed list (\`Select\`, \`MultiSelect\`).
`,
  Skeleton: `
**What it is:** a loading placeholder that keeps the layout.

**Use for** content that is loading in place: cards, rows, text. **In AI mode** (68 files):
\`variant="rounded"\` shaped like the card or row it replaces.
`,
  Tags: `
**What it is:** selectable or removable tags (\`TagGroup\` > \`TagList\` > \`Tag\`).

**Use for** values the user picks or removes. **Don't use** for read-only labels (\`Badge\`) or
entity tags (\`ClassificationTag\`, \`GlossaryTag\`, …).

**Typography:** \`size="sm"\` 12/500.
`,
  EntityTags: `
**What it is:** chips for OpenMetadata entities: \`ClassificationTag\`, \`GlossaryTag\`,
\`DomainTag\`, \`DataProductTag\`, \`MetricTag\`, \`AutoClassificationTag\`.

**Use for** showing the tags, glossary terms, domain and data products of an asset. **Don't**
rebuild them from \`Badge\`.
`,
  Breadcrumbs: `
**What it is:** the trail from a parent page to the current one.

**Use for** detail pages. Pass it to \`PageHeader breadcrumb\` (AI mode puts it inside the header)
rather than placing it on its own.
`,
  ProgressSteps: `
**What it is:** the steps of a multi-step flow.

**Use for** wizards (create agent, set up a connection). **In AI mode:** inside a \`Dialog\`, steps
of \`Card\` grids.
`,
  Toast: `
**What it is:** a transient notification (\`showToast\` / \`toast\`, one \`ToastProvider\` per app).

**Use for** confirming that something finished (saved, copied, run started). **Don't use** for
errors that need action — use \`Alert\` or an inline hint.
`,
  Popover: `
**What it is:** a floating panel attached to a trigger.

**Use for** small interactive panels (a context picker, a filter form). **Don't use** for menus
(\`Dropdown\`), hints (\`Tooltip\`) or confirmations (\`ConfirmPopover\`).
`,
  Tabs: `
**What it is:** switches between views of the same page: \`Tabs\` > \`Tabs.List\` > \`Tabs.Item\`,
and \`Tabs.Panel\`.

**Use for** sections of one page or one object. **Don't use** for navigating between pages or for
filters that combine (\`FilterSelect\`).

**Types:** \`underline\` for page-level tabs (in AI mode, in the \`PageHeader\` footer);
\`button-border\` for in-content view switches; \`button-gray\` vertical for settings side
navigation.

**In AI mode** (48 files): \`size="sm"\` always. Counts go in the item's \`badge\`.

**Typography:** \`size="sm"\` 14/500. The selected tab currently renders 600 — a known gap, don't
copy it into other components.
`,
} as const;
