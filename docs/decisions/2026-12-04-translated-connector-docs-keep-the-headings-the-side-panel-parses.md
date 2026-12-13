# Translated connector docs keep the headings the side panel parses, and the form's field names, in English

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Sascha Halm (proposal), the reviewers of the linked PR
- **Guard:** reviewer
- **Related:** open-metadata/OpenMetadata#39209, open-metadata/OpenMetadata#39832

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
