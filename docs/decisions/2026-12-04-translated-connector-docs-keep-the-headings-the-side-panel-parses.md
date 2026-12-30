# Translated connector docs keep the headings the side panel parses, and the form's field names, in English

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial) · v2 2026-12-10 (names from the source product's UI, mistakes in the English source) · v3 2026-12-14 (workflow docs, names the German UI translates) · v4 2026-12-15 (text after a parsed heading)
- **Deciders:** Sascha Halm (proposal), the reviewers of the linked PR
- **Guard:** reviewer
- **Related:** open-metadata/OpenMetadata#39209, open-metadata/OpenMetadata#39832, open-metadata/OpenMetadata#39869, open-metadata/OpenMetadata#40335, open-metadata/OpenMetadata#40548, open-metadata/OpenMetadata#40607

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

## Amendment — 2026-12-14: workflow docs, names the German UI translates

Follow-up to #39209, tracked in #40548, with the first translated workflow docs.

- The rules above also apply to the workflow docs (`<ServiceType>/workflows/<workflow>.md`). The
  side panel of the "Add agent" page loads them per language with the same fallback to `en-US`.
- A name from OpenMetadata's own UI follows what the UI shows in that language. Fields rendered from
  the JSON Schema show `schema.title` in English in every language, so their headings stay English
  (v1). Where a UI component translates the name, the heading and the text use the translated name:
  the schedule step („Anzahl der Wiederholungen“, „Fehler beim Ausführen anzeigen“), the filter
  cards (`### Filtermuster: Datenbanken`), and the sample settings of the profiler
  („Profilstichprobe“, „Profil-Sample-Typ“, „Stichprobenverfahrenstyp“, options „Prozentsatz“ and
  „Zeilen“).
- When the English source names a UI element that the UI now shows under another name, the
  translation uses the current name and the PR reports the outdated source: the "Ingestion tab" of a
  service is the „Agenten“ tab. A name the UI no longer shows in any language (the `Include` and
  `Exclude` fields of the filter patterns) is treated as a mistake in the source (v2).
- Revisit when a component changes its labels: the docs follow the UI, not the other way round.

## Amendment — 2026-12-15: text after a parsed heading

Follow-up to #39209, tracked in #40607, with the first doc that continues a parsed heading.

- `ServiceDocPanel.tsx` matches `### Usage & Lineage`, `### Profiler & Data Quality` and
  `### Auto Classification` as a prefix (`\b`) and replaces only that prefix with the translated
  label; the section lookup for the lineage fields matches the same prefix. Where `en-US` continues
  the heading after the prefix (`### Usage & Lineage from Query History` in `Databricks.md`), the
  prefix stays exactly as in `en-US` and the rest is translated
  (`### Usage & Lineage aus dem Abfrageverlauf`). A German UI then shows "Lineage aus dem
  Abfrageverlauf"; the line left in English would show "Lineage from Query History".
- Revisit if the panel starts matching the whole heading line.
