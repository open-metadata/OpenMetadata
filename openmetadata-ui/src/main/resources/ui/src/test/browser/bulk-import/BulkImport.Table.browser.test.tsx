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
import { describe, expect, test } from 'vitest';
import { entityConfig } from '../entity-matrix/entityMatrix';
import { csvOf, ENTITY_UPDATED, TABLE_HEADER } from '../fixtures/csvImport';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { TABLE_FQN } from '../fixtures/table';
import { PERSONAL_DATA_PERSONAL } from '../fixtures/tags';
import { suiteTimeout } from '../timeouts';
import {
  addRow,
  applyChanges,
  edit,
  expectResult,
  fillRow,
  openImport,
  previewChanges,
  rowAfter,
  RowEdits,
  uploadAndPreview,
} from './bulkImport';

const config = entityConfig('Table');

// The table's column export.
const EXPORT = [
  ['id', '', 'Order id', 'int', 'INT', '', '', '', ''],
  ['status', '', '', 'varchar(20)', 'VARCHAR', '', '20', '', ''],
  ['total', '', '', 'decimal', 'DECIMAL', '', '', '', ''],
];

// The edits fillColumnDetails makes in a new column row.
const column = (n: number): RowEdits => ({
  'column.name*': edit.text(`playwright,column ${n}`),
  'column.displayName': edit.text('Playwright,Table column'),
  'column.description': edit.description(
    'Playwright Table column description.'
  ),
  'column.dataTypeDisplay': edit.text(
    'struct<a:int,b:string,c:array<string>,d:struct<abc:int>>'
  ),
  'column.dataType*': edit.text('STRUCT'),
  'column.arrayDataType': edit.text('INT'),
  'column.dataLength': edit.text('10'),
  'column.tags': edit.tag(PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? ''),
  'column.glossaryTerms': edit.glossaryTerm(GLOSSARY_TERMS[0]),
});

describe('Bulk import into a table', suiteTimeout(180_000), () => {
  test('adds two columns to the export, previews them, then imports them', async () => {
    // A table import updates its columns: every row is reported updated.
    const csv = await openImport(config, TABLE_HEADER, () => ENTITY_UPDATED);

    await uploadAndPreview(csvOf(TABLE_HEADER, EXPORT));

    expect(csv.requests[0]).toMatchObject({
      path: `/api/v1/tables/name/${TABLE_FQN}/importAsync`,
      dryRun: true,
      rows: [TABLE_HEADER, ...EXPORT],
    });

    const added = [column(1), column(2)];
    for (const edits of added) {
      await fillRow(TABLE_HEADER, await addRow(), edits);
    }
    const rows = [
      TABLE_HEADER,
      ...EXPORT,
      ...added.map((edits) => rowAfter(TABLE_HEADER, edits)),
    ];

    const dryRun = await previewChanges(csv);

    expect(dryRun).toMatchObject({ dryRun: true, rows });

    await expectResult(rows.slice(1).map(() => ENTITY_UPDATED));

    const applied = await applyChanges(
      csv,
      config,
      `Table ${TABLE_FQN} details updated successfully`
    );

    expect(applied).toMatchObject({ dryRun: false, rows });
  });
});
