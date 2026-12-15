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
 * playwright/e2e/Features/BulkImportWithDotInName.spec.ts: a service whose
 * name has a dot is quoted in every FQN under it (`"pw.db.service".db`), and
 * the CSV escapes those quotes by doubling them (#24401). Exporting from the
 * service, database or schema page starts an export job for its quoted FQN;
 * importing that CSV back loads it into the grid and sends every row
 * unchanged, quotes and all, in the dry run and in the update. Real pages,
 * real grid; only the network is mocked.
 *
 * Only the spec's database-level import moves here, split with
 * DatabaseResourceIT, which covers the server exporting and parsing quoted
 * FQNs at that level. The service and schema importers have no such IT, so
 * every other spec test stays in Playwright: export and reimport, the quoted
 * CSV in the grid, the full cycle, multiple dots, dotted columns, the bulk
 * edit and the schema level. The service, column, bulk-edit and schema tests
 * below cover the page's side of those cases and replace none of them.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DatabaseServiceType } from '../../../generated/entity/services/databaseService';
import { getEncodedFqn } from '../../../utils/StringUtils';
import { mountEntityPage, PageConfig } from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import {
  CsvImportServer,
  csvOf,
  ENTITY_UPDATED,
  ImportRequest,
  pushSocket,
  RECURSIVE_HEADER,
  serveCsvExport,
  serveCsvImport,
} from '../fixtures/csvImport';
import { ADMIN } from '../fixtures/personas';
import {
  makeDatabase,
  makeDatabaseSchema,
  makeDatabaseService,
} from '../fixtures/services';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import {
  applyChanges,
  edit,
  expectResult,
  fillRow,
  previewChanges,
  rowAfter,
  uploadAndPreview,
  withCsvJobs,
} from './bulkImport';

/** A name with a dot is quoted when it is part of an FQN. */
const quoted = (name: string) => (name.includes('.') ? `"${name}"` : name);

const fqnOf = (...names: string[]) => names.map(quoted).join('.');

interface Hierarchy {
  service: string;
  database: string;
  schema: string;
  table: string;
  columns: string[];
}

const exportRow = (cells: Record<string, string>) =>
  RECURSIVE_HEADER.map((column) => cells[column] ?? '');

/**
 * What the server exports recursively for `level` of `hierarchy`: the rows of
 * every entity under it, each FQN quoted where a name has a dot.
 */
const exportOf = (
  { service, database, schema, table, columns }: Hierarchy,
  level: 'service' | 'database' | 'schema'
) => {
  const tableFqn = fqnOf(service, database, schema, table);
  const rows = [
    exportRow({
      'name*': table,
      description: 'Orders, by day',
      'entityType*': 'table',
      fullyQualifiedName: tableFqn,
    }),
    ...columns.map((column) =>
      exportRow({
        'name*': column,
        'entityType*': 'column',
        fullyQualifiedName: `${tableFqn}.${quoted(column)}`,
        'column.dataTypeDisplay': 'int',
        'column.dataType': 'INT',
      })
    ),
  ];
  if (level === 'schema') {
    return rows;
  }
  const withSchema = [
    exportRow({
      'name*': schema,
      'entityType*': 'databaseSchema',
      fullyQualifiedName: fqnOf(service, database, schema),
    }),
    ...rows,
  ];
  if (level === 'database') {
    return withSchema;
  }

  return [
    exportRow({
      'name*': database,
      'entityType*': 'database',
      fullyQualifiedName: fqnOf(service, database),
    }),
    ...withSchema,
  ];
};

/** `level`'s page for an entity of `hierarchy`, named and linked by its quoted FQN. */
const pageOf = (
  hierarchy: Hierarchy,
  level: 'service' | 'database' | 'schema'
): { config: PageConfig; fqn: string; endpoint: string } => {
  const { service, database, schema } = hierarchy;
  const serviceRef = {
    id: makeDatabaseService().id,
    type: 'databaseService',
    name: service,
    fullyQualifiedName: quoted(service),
  };
  const levels = {
    service: {
      label: 'DatabaseService' as const,
      fqn: quoted(service),
      route: '/service/databaseServices',
      entity: {
        ...makeDatabaseService(),
        name: service,
        fullyQualifiedName: quoted(service),
        serviceType: DatabaseServiceType.Mysql,
      },
    },
    database: {
      label: 'Database' as const,
      fqn: fqnOf(service, database),
      route: '/database',
      entity: {
        ...makeDatabase(),
        name: database,
        fullyQualifiedName: fqnOf(service, database),
        service: serviceRef,
      },
    },
    schema: {
      label: 'DatabaseSchema' as const,
      fqn: fqnOf(service, database, schema),
      route: '/databaseSchema',
      entity: {
        ...makeDatabaseSchema(),
        name: schema,
        fullyQualifiedName: fqnOf(service, database, schema),
        service: serviceRef,
        database: {
          ...makeDatabaseSchema().database,
          name: database,
          fullyQualifiedName: fqnOf(service, database),
        },
      },
    },
  };
  const { label, fqn, route, entity } = levels[level];
  const base = serviceConfigOf(label);

  return {
    config: {
      ...base,
      url: `${route}/${getEncodedFqn(fqn)}`,
      make: () => entity,
    },
    fqn,
    endpoint: base.endpoint,
  };
};

const SERVICE_EXPORT_HIERARCHY = (service: string): Hierarchy => ({
  service,
  database: 'pwdatabase',
  schema: 'pwschema',
  table: 'pwtable',
  columns: ['id', 'name'],
});

/**
 * Opens `level`'s page as an admin and exports it from the Manage menu, which
 * starts one export job for its quoted FQN; then opens Manage > Import and
 * uploads what that job returns, as the spec does with the file it saved.
 * Returns the import server.
 */
const exportThenImport = async (
  hierarchy: Hierarchy,
  level: 'service' | 'database' | 'schema'
) => {
  const { config, fqn, endpoint } = pageOf(hierarchy, level);
  const rows = exportOf(hierarchy, level);
  const exported = csvOf(RECURSIVE_HEADER, rows);
  const socket = pushSocket();
  const exports = serveCsvExport(socket, () => exported);
  const csv = serveCsvImport(RECURSIVE_HEADER, () => ENTITY_UPDATED, socket);
  await mountEntityPage(config, ADMIN, { wrap: withCsvJobs(socket) });

  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('export-button-title'));

  await expect.poll(() => exports.length).toBe(1);

  await networkIdle();

  expect(exports.map((url) => url.pathname)).toEqual([
    `/api/v1/${endpoint}/name/${getEncodedFqn(fqn)}/exportAsync`,
  ]);

  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('import-button-title'));
  await uploadAndPreview(exported);

  // The file is sent as the page parsed it: every quoted FQN survives.
  expect(csv.requests[0]).toMatchObject({
    path: `/api/v1/${endpoint}/name/${getEncodedFqn(fqn)}/importAsync`,
    dryRun: true,
    recursive: true,
    rows: [RECURSIVE_HEADER, ...rows],
  });

  return { csv, config };
};

/**
 * The grid holds one row per exported entity. It renders only the columns in
 * view, so the FQNs themselves are checked in the CSV the page sends back.
 */
const expectGridRows = (rows: string[][]) =>
  expect
    .poll(() => page.getByCSS('.rdg-row').elements().length)
    .toBe(rows.length);

/** Next sends the grid back as a dry run; nothing fails. */
const validate = async (csv: CsvImportServer, rows: string[][]) => {
  const dryRun: ImportRequest = await previewChanges(csv);

  expect(dryRun).toMatchObject({
    dryRun: true,
    recursive: true,
    rows: [RECURSIVE_HEADER, ...rows],
  });

  await expectResult(rows.map(() => ENTITY_UPDATED));

  return dryRun;
};

describe(
  'Bulk import with a dot in the service name',
  suiteTimeout(240_000),
  () => {
    test.each(['pw.db.service', 'org.team.mysql.prod'])(
      'a service named %s exports, loads into the grid, validates and imports with its FQNs quoted',
      async (service) => {
        const hierarchy = SERVICE_EXPORT_HIERARCHY(service);
        const rows = exportOf(hierarchy, 'service');
        const { csv, config } = await exportThenImport(hierarchy, 'service');

        await expectGridRows(rows);
        const dryRun = await validate(csv, rows);

        // The page writes the grid back with each quote doubled, as CSV escapes it.
        expect(dryRun.csv).toContain(`"""${service}"".pwdatabase"`);

        const applied = await applyChanges(
          csv,
          config,
          `Databaseservice ${quoted(service)} details updated successfully`
        );

        expect(applied).toMatchObject({
          dryRun: false,
          rows: [RECURSIVE_HEADER, ...rows],
        });
      }
    );

    test('columns with a dot in their name are quoted inside the quoted service FQN', async () => {
      const hierarchy: Hierarchy = {
        ...SERVICE_EXPORT_HIERARCHY('col.test.svc'),
        columns: ['user.email', 'order.total'],
      };
      const rows = exportOf(hierarchy, 'service');
      const { csv } = await exportThenImport(hierarchy, 'service');

      await expectGridRows(rows);
      const dryRun = await validate(csv, rows);

      expect(dryRun.csv).toContain(
        `"""col.test.svc"".pwdatabase.pwschema.pwtable.""user.email"""`
      );
    });

    test('a description edited in the grid is sent with the quoted FQNs intact', async () => {
      const hierarchy = SERVICE_EXPORT_HIERARCHY('edit.test.svc');
      const [first, ...rest] = exportOf(hierarchy, 'service');
      const { csv, config } = await exportThenImport(hierarchy, 'service');

      const description = edit.description('Updated description via bulk edit');
      await fillRow(RECURSIVE_HEADER, 0, { description });
      const rows = [
        rowAfter(RECURSIVE_HEADER, { description }, first),
        ...rest,
      ];

      await validate(csv, rows);

      const applied = await applyChanges(
        csv,
        config,
        'Databaseservice "edit.test.svc" details updated successfully'
      );

      expect(applied).toMatchObject({
        dryRun: false,
        rows: [RECURSIVE_HEADER, ...rows],
      });
    });

    test('the database page exports, validates and imports its children with the service FQN quoted', async () => {
      const hierarchy = SERVICE_EXPORT_HIERARCHY('db.level.svc');
      const rows = exportOf(hierarchy, 'database');
      const { csv, config } = await exportThenImport(hierarchy, 'database');

      await expectGridRows(rows);
      await validate(csv, rows);

      const applied = await applyChanges(
        csv,
        config,
        'Database "db.level.svc".pwdatabase details updated successfully'
      );

      expect(applied).toMatchObject({
        dryRun: false,
        rows: [RECURSIVE_HEADER, ...rows],
      });
    });

    test('the schema page exports and validates its children with the service FQN quoted', async () => {
      const hierarchy = SERVICE_EXPORT_HIERARCHY('schema.level.svc');
      const rows = exportOf(hierarchy, 'schema');
      const { csv } = await exportThenImport(hierarchy, 'schema');

      await expectGridRows(rows);
      await validate(csv, rows);
    });
  }
);
