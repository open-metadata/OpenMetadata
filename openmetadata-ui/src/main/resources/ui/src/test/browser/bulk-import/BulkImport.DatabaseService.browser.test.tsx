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
import { DOMAINS } from '../fixtures/domains';
import { suiteTimeout } from '../timeouts';
import {
  addRow,
  applyChanges,
  columnRow,
  customPropertiesEdit,
  CUSTOM_PROPERTIES,
  edit,
  entityRow,
  expectResult,
  fillRow,
  openImport,
  previewChanges,
  rowAfter,
  RowEdits,
  uploadAndPreview,
} from './bulkImport';

const config = serviceConfigOf('DatabaseService');
const SERVICE = 'pw_database_service';
const DB = `${SERVICE}.playwright,database,1`;
const SCHEMA = `${DB}.playwright,database,schema 1`;
const TABLE = `${SCHEMA}.playwright,table 1`;

// The spec's rows: a database (with custom properties), its schema, a table
// with one column, a stored procedure and a second database.
const ROWS: RowEdits[] = [
  {
    ...entityRow({
      name: 'playwright,database,1',
      label: 'Database',
      entityType: 'database',
      fullyQualifiedName: DB,
    }),
    extension: customPropertiesEdit,
  },
  entityRow({
    name: 'playwright,database,schema 1',
    label: 'Database Schema',
    entityType: 'databaseSchema',
    fullyQualifiedName: SCHEMA,
  }),
  entityRow({
    name: 'playwright,table 1',
    label: 'Table',
    entityType: 'table',
    fullyQualifiedName: TABLE,
  }),
  columnRow('playwright,column 1', `${TABLE}.playwright,column 1`),
  {
    ...entityRow({
      name: 'playwright,storedprocedure,1',
      label: 'Stored Procedure',
      entityType: 'storedProcedure',
      fullyQualifiedName: `${SCHEMA}.playwright,storedprocedure,1`,
      domain: DOMAINS[1],
    }),
    'storedProcedure.code': edit.code('select * from orders'),
  },
  entityRow({
    name: 'playwright,database,2',
    label: 'Database',
    entityType: 'database',
    fullyQualifiedName: `${SERVICE}.playwright,database,2`,
    domain: DOMAINS[1],
  }),
];

// EntityCsv reports a new entity as created, and a column row as an update
// of its table.
const detail = (row: Record<string, string>) =>
  row['entityType*'] === 'column' ? ENTITY_UPDATED : ENTITY_CREATED;

describe('Bulk import into a database service', suiteTimeout(240_000), () => {
  test('adds a database hierarchy in the grid, previews it, then imports it', async () => {
    // The custom properties a database row can set.
    serveEntityType('database', CUSTOM_PROPERTIES);
    const csv = await openImport(config, RECURSIVE_HEADER, detail);

    // The service has no children yet, so its export is the header alone.
    await uploadAndPreview(csvOf(RECURSIVE_HEADER));

    expect(csv.requests[0]).toMatchObject({
      path: `/api/v1/services/databaseServices/name/${SERVICE}/importAsync`,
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
      ENTITY_CREATED,
      ENTITY_CREATED,
      ENTITY_UPDATED,
      ENTITY_CREATED,
      ENTITY_CREATED,
    ]);

    const applied = await applyChanges(
      csv,
      config,
      `Databaseservice ${SERVICE} details updated successfully`
    );

    expect(applied).toMatchObject({ dryRun: false, recursive: true, rows });
  });
});
