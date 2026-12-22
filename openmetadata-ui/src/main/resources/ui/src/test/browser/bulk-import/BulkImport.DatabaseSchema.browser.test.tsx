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
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import {
  csvOf,
  ENTITY_CREATED,
  ENTITY_UPDATED,
  RECURSIVE_HEADER,
} from '../fixtures/csvImport';
import { serveEntityType } from '../fixtures/customProperties';
import { suiteTimeout } from '../timeouts';
import {
  addRow,
  applyChanges,
  columnRow,
  customPropertiesEdit,
  CUSTOM_PROPERTIES,
  entityRow,
  expectResult,
  fillRow,
  openImport,
  previewChanges,
  rowAfter,
  RowEdits,
  uploadAndPreview,
} from './bulkImport';

const config = serviceConfigOf('DatabaseSchema');
const SCHEMA = 'pw_database_service.pw_database.pw_schema';

const table = (n: number): RowEdits => ({
  ...entityRow({
    name: `playwright,table ${n}`,
    label: 'Table',
    entityType: 'table',
    fullyQualifiedName: `${SCHEMA}.playwright,table ${n}`,
  }),
  extension: customPropertiesEdit,
});

// The spec's rows: two tables (with custom properties), each with a column.
const ROWS: RowEdits[] = [
  table(1),
  columnRow(
    'playwright,column 1',
    `${SCHEMA}.playwright,table 1.playwright,column 1`
  ),
  table(2),
  columnRow(
    'playwright,column 2',
    `${SCHEMA}.playwright,table 2.playwright,column 2`
  ),
];

// EntityCsv reports a new table as created, and a column row as an update
// of its table.
const detail = (row: Record<string, string>) =>
  row['entityType*'] === 'column' ? ENTITY_UPDATED : ENTITY_CREATED;

describe('Bulk import into a database schema', suiteTimeout(240_000), () => {
  test('adds two tables with a column each, previews them, then imports them', async () => {
    // The custom properties a table row can set.
    serveEntityType('table', CUSTOM_PROPERTIES);
    const csv = await openImport(config, RECURSIVE_HEADER, detail);

    // The schema has no tables yet, so its export is the header alone.
    await uploadAndPreview(csvOf(RECURSIVE_HEADER));

    expect(csv.requests[0]).toMatchObject({
      path: `/api/v1/databaseSchemas/name/${SCHEMA}/importAsync`,
      dryRun: true,
      recursive: true,
      rows: [RECURSIVE_HEADER],
    });

    for (const edits of ROWS) {
      await fillRow(RECURSIVE_HEADER, await addRow(), edits);
    }
    const rows = [
      RECURSIVE_HEADER,
      ...ROWS.map((edits) => rowAfter(RECURSIVE_HEADER, edits)),
    ];

    const dryRun = await previewChanges(csv);

    expect(dryRun).toMatchObject({ dryRun: true, recursive: true, rows });

    await expectResult([
      ENTITY_CREATED,
      ENTITY_UPDATED,
      ENTITY_CREATED,
      ENTITY_UPDATED,
    ]);

    const applied = await applyChanges(
      csv,
      config,
      `Databaseschema ${SCHEMA} details updated successfully`
    );

    expect(applied).toMatchObject({ dryRun: false, recursive: true, rows });
  });
});
