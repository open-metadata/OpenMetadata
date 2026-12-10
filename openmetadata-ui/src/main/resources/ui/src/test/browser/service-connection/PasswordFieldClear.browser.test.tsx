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
 * Editing a saved connection whose stored secret comes back masked, from
 * playwright/e2e/Flow/PasswordFieldClear.spec.ts: the mask shows in the
 * password input, saving without touching it sends no op for the secret, and
 * clearing it never sends `replace ''` (which would store an empty secret).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { serveEntity } from '../fixtures/entityPage';
import {
  makeDashboardService,
  makeDatabaseService,
  makeMessagingService,
} from '../fixtures/services';
import { EMPTY_LIST, worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { field } from './serviceConnection';

// What the server returns for a stored secret to every non-bot user.
const MASKED = '*********';

const SERVICES = {
  kafka: {
    category: 'messagingServices',
    name: 'pw_messaging_service',
    secret: 'root/saslPassword',
    other: ['root/bootstrapServers', 'regression-broker:9092'],
    children: ['topics'],
  },
  mysql: {
    category: 'databaseServices',
    name: 'pw_database_service',
    secret: 'root/authType/password',
    other: ['root/hostPort', 'mysql:3307'],
    children: ['databases'],
  },
  superset: {
    category: 'dashboardServices',
    name: 'pw_dashboard_service',
    secret: 'root/connection/password',
    other: ['root/hostPort', 'http://localhost:8089'],
    children: ['dashboards', 'dashboard/datamodels'],
  },
} as const;

type Ops = { op: string; path: string; value?: unknown }[];

const secretOps = (ops: Ops, key: string) =>
  ops.filter(({ path }) => path.endsWith(`/${key}`));

const kafka = () =>
  serveEntity('services/messagingServices', {
    ...makeMessagingService(),
    connection: {
      config: {
        type: 'Kafka',
        bootstrapServers: 'localhost:9092',
        saslUsername: 'pw_user',
        saslPassword: MASKED,
      },
    },
  });

const mysql = () =>
  serveEntity('services/databaseServices', {
    ...makeDatabaseService(),
    connection: {
      config: {
        type: 'Mysql',
        scheme: 'mysql+pymysql',
        username: 'pw_user',
        hostPort: 'mysql:3306',
        authType: { password: MASKED },
      },
    },
  });

const superset = () =>
  serveEntity('services/dashboardServices', {
    ...makeDashboardService(),
    serviceType: 'Superset',
    connection: {
      config: {
        type: 'Superset',
        hostPort: 'http://localhost:8088',
        connection: { provider: 'db', username: 'pw_user', password: MASKED },
      },
    },
  } as ReturnType<typeof makeDashboardService>);

/**
 * What the service page loads once Save lands on it: no children, no
 * insight charts, no search hits.
 */
const serveServicePage = (children: readonly string[]) =>
  worker.use(
    ...children.map((list) =>
      http.get(`/api/v1/${list}`, () => HttpResponse.json(EMPTY_LIST))
    ),
    http.get('/api/v1/analytics/dataInsights/system/charts/listChartData', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    )
  );

const openEditConnection = async (
  category: string,
  name: string,
  children: readonly string[]
) => {
  serveServicePage(children);
  await renderApp(`/service/${category}/${name}/connection/edit-connection`);

  await expect
    .element(page.getByTestId('next-button'), { timeout: scaled(60_000) })
    .toBeVisible();
};

/** Next on the connection step, then Save on the filters step; lands on the service page. */
const save = async (category: string, name: string) => {
  await userEvent.click(page.getByTestId('next-button'));

  // The filters step loads lazily; Save before it mounts submits nothing.
  await expect
    .element(page.getByTestId('filters-config-form'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await userEvent.click(page.getByRole('button', { name: 'Save' }));

  await expect
    .poll(currentUrl, { timeout: scaled(30_000) })
    .toMatch(new RegExp(`^/service/${category}/${name}(/|$)`));
};

describe('Password field clear', suiteTimeout(120_000), () => {
  test.each([
    ['Kafka', kafka, SERVICES.kafka],
    ['Mysql', mysql, SERVICES.mysql],
    ['Superset', superset, SERVICES.superset],
  ] as const)(
    '%s: the stored password shows masked, and saving without touching it sends no op for it',
    async (_, serve, { category, name, secret, other, children }) => {
      const server = serve();
      await openEditConnection(category, name, children);

      await expect.element(field(secret)).toHaveValue(MASKED);
      expect((field(secret).element() as HTMLInputElement).type).toBe(
        'password'
      );

      await userEvent.fill(field(other[0]), other[1]);
      await save(category, name);

      await expect.poll(() => server.patches.length).toBe(1);

      expect(
        secretOps(server.patches[0], secret.split('/').pop() as string)
      ).toEqual([]);
      expect(server.patches[0]).toContainEqual({
        op: 'replace',
        path: `/connection/config/${other[0].replace('root/', '')}`,
        value: other[1],
      });
    }
  );

  test.each([
    ['Kafka', kafka, SERVICES.kafka],
    ['Mysql', mysql, SERVICES.mysql],
  ] as const)(
    '%s: clearing the password removes it rather than sending an empty value',
    async (_, serve, { category, name, secret, other, children }) => {
      const server = serve();
      await openEditConnection(category, name, children);

      await expect.element(field(secret)).toHaveValue(MASKED);

      await userEvent.fill(field(secret), '');
      await userEvent.fill(field(other[0]), other[1]);
      await save(category, name);

      await expect.poll(() => server.patches.length).toBe(1);

      const key = secret.split('/').pop() as string;

      expect(secretOps(server.patches[0], key)).toEqual([
        {
          op: 'remove',
          path: `/connection/config/${secret.replace('root/', '')}`,
        },
      ]);
    }
  );

  test('Kafka: after clearing and saving, reopening the form shows an empty password', async () => {
    const { category, name, secret, other, children } = SERVICES.kafka;
    kafka();
    await openEditConnection(category, name, children);
    await userEvent.fill(field(secret), '');

    await expect.element(field(secret)).toHaveValue('');

    await userEvent.fill(field(other[0]), 'roundtrip-broker:9092');
    await save(category, name);
    await userEvent.click(page.getByRole('tab', { name: 'Connection' }));
    await userEvent.click(page.getByTestId('edit-connection-button'));

    await expect
      .element(page.getByTestId('next-button'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect.element(field(secret)).toHaveValue('');
    await expect.element(field(other[0])).toHaveValue('roundtrip-broker:9092');
  });
});
