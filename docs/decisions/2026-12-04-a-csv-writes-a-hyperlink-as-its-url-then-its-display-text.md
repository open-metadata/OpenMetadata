# A CSV writes a hyperlink custom property as its URL, then `|` and its display text

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** Aydin Geeringh
- **Guard:** `EntityCsvTest#test_hyperlinkCustomPropertyIsItsUrlThenOptionallyItsDisplayText`, `EntityCsvTest#test_hyperlinkCustomPropertyExportImportsBackUnchanged`, `CsvUtilTest#testAddExtensionWritesAHyperlinkAsItsUrlThenItsDisplayText`; UI `CSV.utils.test.tsx` (the hyperlink read and write cases)
- **Related:** #39996, #39836

## Context

A hyperlink custom property (`hyperlink-cp`) holds an object, `{"url": …, "displayText": …}`, with
the display text optional. The CSV importer had no form for it. A cell stayed a string whatever it
held, and the JSON schema rejected it ("string found, object expected"), so an import failed that
row however the cell was written. The export wrote Java's `Map.toString()`
(`{url=…, displayText=…}`), which nothing reads back. The UI's import grid wrote the value as JSON,
which the server rejected too.

## Decision

- In a CSV `extension` cell, a hyperlink is `name:URL`, or `name:URL|display text`.
- The first `|` ends the URL. RFC 3986 allows no raw `|` in a URL, so a URL containing one is
  percent-encoded (`%7C`). The display text may contain `|`.
- Spaces around the URL are dropped, and an empty display text counts as none.
- The URL must use http or https, the rule the API enforces (`EntityRepository.validateHyperlinkUrl`).
  A row whose URL has another scheme, or that has no URL, fails alone.
- The server export (`CsvUtil.formatHyperlink`), the server import (`EntityCsv.parseHyperlink`) and
  the UI's import grid (`CSVPureUtils`) all write and read this form.

## Consequences

- An exported hyperlink imports back unchanged, and a spreadsheet user types a link as plain text.
- The form follows the `extension` cell's existing conventions: `:` after the property name, as for
  every type, and `|` between a value's parts, as for lists, multi-select enums and table rows.
  Quoting is unchanged.
- A URL containing a raw `|` has to be percent-encoded first.
- Revisit if the hyperlink type gains more fields, or if a cell has to carry the display text
  without a URL.
