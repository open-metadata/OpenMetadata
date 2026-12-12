# Translated connector docs keep the headings the side panel parses, and the form's field names, in English

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial) · v2 2026-12-10 (names from the source product's UI, mistakes in the English source)
- **Deciders:** Sascha Halm (proposal), the reviewers of the linked PR
- **Guard:** reviewer
- **Related:** open-metadata/OpenMetadata#39209, open-metadata/OpenMetadata#39832, open-metadata/OpenMetadata#39869, open-metadata/OpenMetadata#40335

## Context
`ServiceDocPanel.tsx` loads `public/locales/<language>/<ServiceType>/<Connector>.md` and falls back
to `en-US`. It finds the requirements block by the heading `## Requirements` and replaces
`### Usage & Lineage`, `### Profiler & Data Quality` and `### Auto Classification` with translated
labels. A file that translates these headings loses the requirements view: `sv-SE/Database/Redshift.md`
has "## Krav", and with the UI in Swedish the Redshift panel shows no requirements. The connection
form labels its fields with `schema.title` from the JSON Schema, which is English in every language.

## Decision
- In a translated connector doc, `## Requirements`, `### Usage & Lineage`,
  `### Profiler & Data Quality` and `### Auto Classification` stay exactly as in `en-US`. The panel
  shows them with the translated labels.
- A heading that names something the form shows in English keeps the English name: the field
  headings (`### Username $(id="username")`) and the auth type groups (`## Basic Auth`). Only the
  text below them is translated.
- `$$section`, `$$note` and `$$` markers, `$(id="…")` anchors, code blocks and links stay as in
  `en-US`.

## Consequences
- All other headings and all prose can be translated freely.
- The full doc view mixes English and translated headings; that is accepted.
- Revisit if the panel stops matching headings by their English text, or if the form starts
  translating `schema.title` (then the field headings follow the form).
- `sv-SE/Database/Redshift.md` does not follow this yet; it is not changed here.

## Amendment — 2026-12-10: names from the source product's UI, mistakes in the English source

Follow-up to #39209, tracked in #40335, after the MSSQL docs in #39869 set the first example.

- Names of menus, buttons, settings and dialogs in the source product's own UI (Azure portal,
  Power BI admin portal, Tableau, Windows firewall) stay as in `en-US`, so that a reader finds them
  on screen. Without backticks in `en-US` they are set in German quotation marks („Developer Access“).
- Object names that are product terms of the source stay in English where German has no established
  word ("Workbook", "Explore", "Dossier"); generic words are translated ("Diagramm" for chart,
  "Arbeitsbereich" for workspace, "Datensatz" for dataset). A Power BI "Dataset" stays, because it
  names the Power BI object.
- A mistake in the English source that changes no meaning a reader acts on (a product name copied
  from another connector, a typo, a sentence that breaks off) is translated as closely as German
  allows and reported in the PR, not fixed in the translation alone. The fix belongs in `en-US`, so that every language gets it.

