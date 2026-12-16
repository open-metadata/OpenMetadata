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
/**
 * playwright/e2e/Pages/CSVImportWithQuotesAndCommas.spec.ts, the page's part:
 * a glossary CSV whose values hold commas and doubled quotes shows each value
 * whole in the import grid, and the page sends it back (dry run, then for
 * real) with every value intact; Export starts the glossary's export job, and
 * a CSV escaped the way the server escapes an export imports the same way into
 * another glossary. That the server stores such values and exports them with
 * doubled quotes is GlossaryResourceIT#importExportCsv_roundTripsQuotesAndCommas.
 * The export file itself is downloaded from the CSV jobs tray, not this page:
 * CsvJobsTray.browser.test.tsx ("downloads a completed export") covers that.
 */
import { parse } from 'papaparse';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import '../entity-matrix/entityMatrix';
import {
  CsvImportServer,
  ENTITY_CREATED,
  pushSocket,
  serveCsvExport,
  serveCsvImport,
} from '../fixtures/csvImport';
import { glossaryOf, serveGlossaryPage } from '../glossary/glossaryPage';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expectResult,
  previewChanges,
  uploadAndPreview,
  withCsvJobs,
} from './bulkImport';

/** glossaryCsvDocumentation.json's headers. */
const GLOSSARY_HEADER = [
  'parent',
  'name*',
  'displayName',
  'description',
  'synonyms',
  'relatedTerms',
  'references',
  'tags',
  'reviewers',
  'owner',
  'glossaryStatus',
  'color',
  'iconURL',
  'domains',
  'extension',
];

const LOGIN =
  'Contains a timestamp for the most recent "login" of this feature user, to be used for PIN expiration.';

/** The spec's CSV, quoted by hand as a user would write it. */
const CSV_WITH_QUOTES_AND_COMMAS = `${GLOSSARY_HEADER.join(',')}
,"Term1",TermAnuj,"<p>Contains a timestamp for the most recent ""login"" of this feature user, to be used for PIN expiration.</p>",,,,,,user:admin,Approved,,,,
,"Test1234","Contains a timestamp for the most recent ""login"" of this feature user, to be used for PIN expiration.","<p>Contains a timestamp for the most recent ""login"" of this feature user, to be used for PIN expiration.</p>",,,,,,user:admin,Approved,,,,
,"TermWithComma,AndQuote","Display name with ""quoted"" text, and comma","<p>Description with ""quotes"" and, commas</p>",,,,,,user:admin,Approved,,,,`;

/** Each term's values, as they must reach the server whatever the quoting. */
const TERMS = [
  ['Term1', 'TermAnuj', `<p>${LOGIN}</p>`],
  ['Test1234', LOGIN, `<p>${LOGIN}</p>`],
  [
    'TermWithComma,AndQuote',
    'Display name with "quoted" text, and comma',
    '<p>Description with "quotes" and, commas</p>',
  ],
];

const rowOf = ([name, displayName, description]: string[]) =>
  GLOSSARY_HEADER.map(
    (column) =>
      ({
        'name*': name,
        displayName,
        description,
        owner: 'user:admin',
        glossaryStatus: 'Approved',
      }[column] ?? '')
  );

const EXPECTED_ROWS = [GLOSSARY_HEADER, ...TERMS.map(rowOf)];

/**
 * The rows escaped by hand the way EntityCsv escapes an export: every value
 * with a comma or a quote quoted, inner quotes doubled. Not a captured server
 * export, so it pins the escaping rule, not the server's output.
 */
const quote = (value: string) =>
  /[",\n]/.test(value) ? `"${value.replace(/"/g, '""')}"` : value;
const HAND_ESCAPED_EXPORT = EXPECTED_ROWS.map((row) =>
  row.map(quote).join(',')
).join('\n');

const SOURCE = glossaryOf('QuotesCommas', 81);
const TARGET = glossaryOf('QuotesCommasTarget', 82);

/** Opens `glossary`'s page with the CSV import and export jobs served. */
const openGlossary = async (glossary: typeof SOURCE) => {
  const socket = pushSocket();
  const csv = serveCsvImport(GLOSSARY_HEADER, () => ENTITY_CREATED, socket);
  // Only the export job's request is checked here; its file is the tray's.
  const exports = serveCsvExport(socket, () => '');
  serveGlossaryPage([
    { glossary: SOURCE, terms: [] },
    { glossary: TARGET, terms: [] },
  ]);
  await renderApp(`/glossary/${glossary.fullyQualifiedName}`, undefined, {
    wrap: withCsvJobs(socket),
  });

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(glossary.name);

  return { csv, exports };
};

const manage = async (item: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(
    page.getByTestId('manage-dropdown-list-container').getByTestId(item)
  );
};

const gridCell = (text: string) =>
  page.getByRole('gridcell', { name: text, exact: true });

// Test1234's display name is also the text of two description cells once the
// rich-text preview renders them, so the display name is read from its own
// row and column.
const DISPLAY_NAME_COLUMN = GLOSSARY_HEADER.indexOf('displayName') + 1;
const displayNameOf = (name: string) =>
  page
    .getByRole('row')
    .filter({ has: gridCell(name) })
    .getByCSS(`[aria-colindex="${DISPLAY_NAME_COLUMN}"]`);

/** Imports `content` into `glossary`: grid, dry run, then Update. */
const importCsv = async (
  csv: CsvImportServer,
  glossary: typeof SOURCE,
  content: string
) => {
  await manage('import-button');
  await uploadAndPreview(content);

  // The preview is itself a dry run of the uploaded file.
  expect(csv.requests).toHaveLength(1);
  expect(csv.requests[0]).toMatchObject({
    dryRun: true,
    rows: EXPECTED_ROWS,
  });

  for (const [name, displayName] of TERMS) {
    await expect.element(gridCell(name)).toBeVisible();
    await expect.element(displayNameOf(name)).toHaveTextContent(displayName);
  }

  const dryRun = await previewChanges(csv);

  expect(dryRun).toMatchObject({
    path: `/api/v1/glossaries/name/${glossary.fullyQualifiedName}/importAsync`,
    dryRun: true,
    rows: EXPECTED_ROWS,
  });

  await expectResult(TERMS.map(() => ENTITY_CREATED));
  await userEvent.click(page.getByRole('button', { name: 'Update' }));

  await expect.poll(() => csv.requests).toHaveLength(3);

  expect(csv.requests[2]).toMatchObject({
    dryRun: false,
    rows: EXPECTED_ROWS,
  });

  await expect
    .poll(currentUrl, { timeout: scaled(30_000) })
    .toBe(`/glossary/${glossary.fullyQualifiedName}`);
};

describe('Glossary CSV with quotes and commas', suiteTimeout(180_000), () => {
  test('imports each quoted, comma-holding value whole', async () => {
    const { csv } = await openGlossary(SOURCE);

    // The hand-written file is a valid CSV of the same rows.
    expect(
      parse<string[]>(CSV_WITH_QUOTES_AND_COMMAS, { skipEmptyLines: true }).data
    ).toEqual(EXPECTED_ROWS);

    await importCsv(csv, SOURCE, CSV_WITH_QUOTES_AND_COMMAS);
  });

  test('Export starts the glossary’s CSV export job', async () => {
    const source = await openGlossary(SOURCE);
    await manage('export-button');

    await expect
      .poll(() => source.exports.map(({ pathname }) => pathname))
      .toEqual([
        `/api/v1/glossaries/name/${SOURCE.fullyQualifiedName}/exportAsync`,
      ]);
  });

  test('a CSV escaped by EntityCsv’s rule imports the same rows into another glossary', async () => {
    const target = await openGlossary(TARGET);
    await importCsv(target.csv, TARGET, HAND_ESCAPED_EXPORT);
  });
});
