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
  DATABASE_EXPORT,
  entityRow,
  expectResult,
  fillRow,
  openImport,
  previewChanges,
  rowAfter,
  RowEdits,
  uploadAndPreview,
} from './bulkImport';

const config = serviceConfigOf('Database');
const DB = 'pw_database_service.pw_database';
const SCHEMA = `${DB}.playwright,database,schema 1`;
const TABLE = `${SCHEMA}.playwright,table 1`;

// The spec's rows: a schema (with custom properties), a table with one
// column, and a second schema.
const ROWS: RowEdits[] = [
  {
    ...entityRow({
      name: 'playwright,database,schema 1',
      label: 'Database Schema',
      entityType: 'databaseSchema',
      fullyQualifiedName: SCHEMA,
    }),
    extension: customPropertiesEdit,
  },
  entityRow({
    name: 'playwright,table 1',
    label: 'Table',
    entityType: 'table',
    fullyQualifiedName: TABLE,
  }),
  columnRow('playwright,column 1', `${TABLE}.playwright,column 1`),
  entityRow({
    name: 'playwright,database,schema 2',
    label: 'Database Schema',
    entityType: 'databaseSchema',
    fullyQualifiedName: `${DB}.playwright,database,schema 2`,
  }),
];

// EntityCsv reports a new schema or table as created; an existing entity,
// and a column row (an update of its table), as updated.
const detail = (row: Record<string, string>) =>
  row['name*'].startsWith('playwright,') && row['entityType*'] !== 'column'
    ? ENTITY_CREATED
    : ENTITY_UPDATED;

describe('Bulk import into a database', suiteTimeout(240_000), () => {
  test('adds schemas, a table and a column to the export, previews them, then imports them', async () => {
    // The custom properties a schema row can set.
    serveEntityType('databaseSchema', CUSTOM_PROPERTIES);
    const csv = await openImport(config, RECURSIVE_HEADER, detail);

    await uploadAndPreview(csvOf(RECURSIVE_HEADER, DATABASE_EXPORT));

    expect(csv.requests[0]).toMatchObject({
      path: `/api/v1/databases/name/${DB}/importAsync`,
      dryRun: true,
      recursive: true,
      rows: [RECURSIVE_HEADER, ...DATABASE_EXPORT],
    });

    for (const edits of ROWS) {
      await fillRow(RECURSIVE_HEADER, await addRow(), edits);
    }
    const rows = [
      RECURSIVE_HEADER,
      ...DATABASE_EXPORT,
      ...ROWS.map((edits) => rowAfter(RECURSIVE_HEADER, edits)),
    ];

    const dryRun = await previewChanges(csv);

    expect(dryRun).toMatchObject({ dryRun: true, recursive: true, rows });

    await expectResult([
      ...DATABASE_EXPORT.map(() => ENTITY_UPDATED),
      ENTITY_CREATED,
      ENTITY_CREATED,
      ENTITY_UPDATED,
      ENTITY_CREATED,
    ]);

    const applied = await applyChanges(
      csv,
      config,
      `Database ${DB} details updated successfully`
    );

    expect(applied).toMatchObject({ dryRun: false, recursive: true, rows });
  });
});
