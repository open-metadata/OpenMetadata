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
 * The service connection form, from playwright/e2e/Flow/ServiceForm.spec.ts:
 * what Superset's oneOf and provider selects, an uploaded certificate and
 * Looker's string-in-oneOf send to test connection; the service name checks;
 * and clearing a string field that has a default (Kafka's topic suffix,
 * Datalake's escape character) sends `''` and reopens as `''`.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateWorkflow } from '../../../generated/api/automations/createWorkflow';
import { serveEntity } from '../fixtures/entityPage';
import {
  makeDatabaseService,
  makeMessagingService,
} from '../fixtures/services';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  connectionDialog,
  field,
  openAddService,
  openEditConnection,
  overlaySettled,
  save,
  serveNoServiceNamed,
  serveTestConnection,
} from './serviceConnection';

const STEPS = [
  { name: 'CheckAccess', mandatory: true, description: 'Check access' },
];
const PASSED = [{ name: 'CheckAccess', passed: true, mandatory: true }];

// A long single-line name: the chip has to hold it without overflowing.
const CERT_FILE =
  '-----BEGIN ENCRYPTED PRIVATE KEY-----MIIFHDBOBgkqhkiG9w0BBQ0wQTApBgkqhkiG9w0BBQwwHAQIiWx6KP.crt';

type ConnectionConfig = Record<string, unknown> & {
  connection?: Record<string, unknown> & {
    sslConfig?: Record<string, unknown>;
  };
};

const sentConfig = (workflow: CreateWorkflow) =>
  (workflow.request as { connection: { config: ConnectionConfig } }).connection
    .config;

/** Picks `option` in a react-aria select, by the select's test id. */
const pick = async (selectTestId: string, option: RegExp | string) => {
  const trigger = page.getByTestId(selectTestId).getByRole('button');
  await userEvent.click(trigger);
  await userEvent.click(page.getByRole('option', { name: option }));

  await expect.element(trigger).toHaveTextContent(option);

  await overlaySettled();
};

/** Picks a oneOf branch rendered as tabs, by the field's id. */
const pickTab = async (fieldId: string, option: RegExp) => {
  const tab = page
    .getByCSS(`[data-field-id="${fieldId}"]`)
    .getByRole('tab', { name: option });
  await userEvent.click(tab);

  await expect.element(tab).toHaveAttribute('aria-selected', 'true');
};

/** Runs test connection, waits for the request, then closes the dialog. */
const testConnection = async (server: { created: CreateWorkflow[] }) => {
  const before = server.created.length;
  await userEvent.click(page.getByTestId('test-connection-btn'));

  await expect.poll(() => server.created.length).toBe(before + 1);

  await expect.element(connectionDialog()).toBeVisible();

  await overlaySettled();
  await userEvent.click(page.getByTestId('test-connection-close'));

  await expect.element(connectionDialog()).not.toBeInTheDocument();

  return sentConfig(server.created[before]);
};

/** From the service page Save lands on, opens the connection form again. */
const reopenEditConnection = async () => {
  await userEvent.click(page.getByRole('tab', { name: 'Connection' }));
  await userEvent.click(page.getByTestId('edit-connection-button'));

  await expect
    .element(page.getByTestId('next-button'), { timeout: scaled(30_000) })
    .toBeVisible();
};

const SUPERSET_COMBOS = [
  {
    type: /^Superset API Connection$/i,
    hostPort: 'http://localhost:8088',
    provider: 'db',
    username: 'test-user-1',
    password: 'test-password-1',
  },
  {
    type: /^Superset API Connection$/i,
    hostPort: 'http://localhost:8085',
    provider: 'ldap',
    username: 'test-user-2',
    password: 'test-password-2',
  },
  {
    type: /^Postgres Connection$/i,
    hostPort: 'http://localhost:8086',
    username: 'test-user-3',
    password: 'test-password-3',
    connectionHostPort: 'http://localhost:5432',
    database: 'test_db',
    scheme: 'postgresql+psycopg2',
  },
  {
    type: /^Mysql Connection$/i,
    hostPort: 'http://localhost:8086',
    username: 'test-user-3',
    password: 'test-password-3',
    connectionHostPort: 'http://localhost:5432',
    scheme: 'mysql+pymysql',
  },
] as const;

type SupersetCombo = (typeof SUPERSET_COMBOS)[number];

const fillSuperset = async (combo: SupersetCombo) => {
  await userEvent.fill(field('root/hostPort'), combo.hostPort);
  await pickTab('root/connection', combo.type);

  if ('provider' in combo) {
    await pick('select-widget-root/connection/provider', combo.provider);
  }
  if ('connectionHostPort' in combo) {
    await userEvent.fill(
      field('root/connection/hostPort'),
      combo.connectionHostPort
    );
  }
  if ('database' in combo) {
    await userEvent.fill(field('root/connection/database'), combo.database);
  }
  await userEvent.fill(field('root/connection/username'), combo.username);
  await userEvent.fill(
    field(
      'provider' in combo
        ? 'root/connection/password'
        : 'root/connection/authType/password'
    ),
    combo.password
  );
};

const openSuperset = async () => {
  serveNoServiceNamed('dashboardServices');
  const server = serveTestConnection(STEPS, PASSED);
  await openAddService('dashboardServices', 'Superset');
  await userEvent.fill(page.getByTestId('service-name'), 'test-superset');

  return server;
};

describe('Service form', suiteTimeout(180_000), () => {
  test(
    'Superset: each connection type and provider reaches test connection as picked',
    async () => {
      const server = await openSuperset();

      for (const combo of SUPERSET_COMBOS) {
        await fillSuperset(combo);
        const config = await testConnection(server);

        expect(config.hostPort).toBe(combo.hostPort);
        expect(config.connection).toMatchObject({
          username: combo.username,
          ...('provider' in combo && { provider: combo.provider }),
          ...('connectionHostPort' in combo && {
            hostPort: combo.connectionHostPort,
          }),
          ...('database' in combo && { database: combo.database }),
          ...('scheme' in combo && { scheme: combo.scheme }),
        });
      }
    },
    scaled(180_000)
  );

  test(
    'Superset: an uploaded certificate shows its long name and is sent as its content',
    async () => {
      const server = await openSuperset();
      await fillSuperset(SUPERSET_COMBOS[0]);
      await userEvent.click(
        page.getByRole('button', { name: /Show advanced credential/ })
      );
      const certificate = page.getByCSS('[data-field-name="caCertificate"]');
      await userEvent.upload(
        certificate.getByCSS('input[type="file"]'),
        new File([CERT_FILE], CERT_FILE, { type: 'application/x-pem-file' })
      );

      await expect
        .element(certificate.getByTestId('credential-file-name'))
        .toHaveTextContent(CERT_FILE);

      const config = await testConnection(server);

      expect(config.connection?.sslConfig?.caCertificate).toBe(CERT_FILE);
    },
    scaled(120_000)
  );

  test(
    'Looker: a string branch of a oneOf is sent as the string',
    async () => {
      serveNoServiceNamed('dashboardServices');
      const server = serveTestConnection(STEPS, PASSED);
      await openAddService('dashboardServices', 'Looker');
      await userEvent.fill(page.getByTestId('service-name'), 'pw-looker');
      await userEvent.fill(field('root/clientId'), 'test-client-id');
      await userEvent.fill(field('root/clientSecret'), 'test-client-secret');
      await userEvent.fill(field('root/hostPort'), 'http://localhost:19999');
      await userEvent.click(page.getByTestId('connection-section-scope'));
      await pick(
        'select-widget-root/gitCredentials__oneof_select',
        /^Local Path$/i
      );
      await userEvent.fill(field('root/gitCredentials'), 'local/path');
      const config = await testConnection(server);

      expect(config).toMatchObject({
        type: 'Looker',
        clientId: 'test-client-id',
        hostPort: 'http://localhost:19999',
        gitCredentials: 'local/path',
      });
    },
    scaled(120_000)
  );

  test(
    'a service name already in use is rejected on the name card',
    async () => {
      const taken = 'pw-taken-database';
      serveNoServiceNamed();
      worker.use(
        http.get(`/api/v1/services/databaseServices/name/${taken}`, () =>
          HttpResponse.json(makeDatabaseService())
        )
      );
      await openAddService('databaseServices', 'Databricks');

      await expect.element(page.getByTestId('next-button')).toBeDisabled();

      await userEvent.fill(page.getByTestId('service-name'), taken);

      await expect
        .element(
          page
            .getByTestId('service-name-card')
            .getByCSS('[slot="errorMessage"]')
        )
        .toHaveTextContent(`A database service named ${taken} already exists.`);
    },
    scaled(120_000)
  );

  describe('test connection without a service name', () => {
    const openMysql = async () => {
      serveNoServiceNamed();
      const server = serveTestConnection(STEPS, PASSED);
      await openAddService('databaseServices', 'Mysql');

      return server;
    };

    test(
      'counts the name among the missing required fields',
      async () => {
        await openMysql();
        // "Fill N more required field(s) ..."; none left hides the count.
        const missing = () =>
          Number(
            /Fill (\d+) more required field/.exec(
              page.getByTestId('message-container').element().textContent ?? ''
            )?.[1] ?? 0
          );

        await expect
          .element(page.getByTestId('message-container'))
          .toHaveTextContent(/more required field/);

        const before = missing();
        await userEvent.fill(page.getByTestId('service-name'), 'pw_named');

        await expect.poll(missing).toBe(before - 1);
      },
      scaled(120_000)
    );

    test(
      'shows the name error, focuses the name and opens no dialog',
      async () => {
        const server = await openMysql();
        await userEvent.click(page.getByTestId('test-connection-btn'));

        await expect
          .element(
            page
              .getByTestId('service-name-card')
              .getByCSS('[slot="errorMessage"]')
          )
          .toHaveTextContent('Service Name is required.');
        await expect.element(page.getByTestId('service-name')).toHaveFocus();
        await expect.element(connectionDialog()).not.toBeInTheDocument();

        expect(server.created).toEqual([]);
      },
      scaled(120_000)
    );
  });

  describe('clearing a string field with a default sends an empty string', () => {
    test(
      'Kafka: the schema registry topic suffix',
      async () => {
        const server = serveEntity('services/messagingServices', {
          ...makeMessagingService(),
          connection: {
            config: {
              type: 'Kafka',
              bootstrapServers: 'localhost:9092',
              schemaRegistryURL: 'http://localhost:8081',
              schemaRegistryTopicSuffixName: '-value',
            },
          },
        } as ReturnType<typeof makeMessagingService>);
        const { name } = server.current();
        const suffix = field('root/schemaRegistryTopicSuffixName');
        await openEditConnection('messagingServices', name, ['topics']);
        await userEvent.click(page.getByTestId('connection-section-scope'));

        await expect.element(suffix).toHaveValue('-value');

        await userEvent.clear(suffix);
        await save('messagingServices', name);

        await expect.poll(() => server.patches.length).toBe(1);

        expect(server.patches[0]).toContainEqual({
          op: 'replace',
          path: '/connection/config/schemaRegistryTopicSuffixName',
          value: '',
        });

        await reopenEditConnection();
        await userEvent.click(page.getByTestId('connection-section-scope'));

        await expect.element(suffix).toHaveValue('');
      },
      scaled(150_000)
    );

    test(
      'Datalake: the CSV escape character',
      async () => {
        const server = serveEntity('services/databaseServices', {
          ...makeDatabaseService(),
          serviceType: 'Datalake',
          connection: {
            config: {
              type: 'Datalake',
              configSource: {
                securityConfig: {
                  awsAccessKeyId: 'aws-access-key-id',
                  awsSecretAccessKey: 'aws-secret-access-key',
                  awsRegion: 'us-east-1',
                },
              },
              bucketName: 'pw-bucket',
            },
          },
        } as ReturnType<typeof makeDatabaseService>);
        const { name } = server.current();
        const escape = field('root/csvEscapeChar');
        await openEditConnection('databaseServices', name, ['databases']);
        await userEvent.click(page.getByTestId('connection-section-scope'));

        await expect.element(escape).toHaveValue('\\');

        await userEvent.clear(escape);
        await save('databaseServices', name);

        await expect.poll(() => server.patches.length).toBe(1);

        // The stored config has no csvEscapeChar (the form shows the schema
        // default), so clearing it adds an empty string.
        expect(server.patches[0]).toContainEqual({
          op: 'add',
          path: '/connection/config/csvEscapeChar',
          value: '',
        });

        await reopenEditConnection();
        await userEvent.click(page.getByTestId('connection-section-scope'));

        await expect.element(escape).toHaveValue('');
      },
      scaled(150_000)
    );
  });
});
