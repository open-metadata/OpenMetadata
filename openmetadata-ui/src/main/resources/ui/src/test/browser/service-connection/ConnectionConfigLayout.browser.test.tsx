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
 * The Add Database Service connection form's layout and payload, from
 * playwright/e2e/Flow/ConnectionConfigLayout.spec.ts: connectors whose forms
 * used to stall at loading, the panel owning the scroll, the Snowflake
 * advanced grids, and the inactive auth branch dropped from the test
 * connection payload before the filters step unlocks.
 */
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { scaled, suiteTimeout } from '../timeouts';
import {
  connectionDialog,
  field,
  openAddDatabaseService,
  overlaySettled,
  serveNoServiceNamed,
  serveTestConnection,
} from './serviceConnection';

const box = (element: Element) => element.getBoundingClientRect();

const overlaps = (first: Element, second: Element) => {
  const a = box(first);
  const b = box(second);

  return (
    a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
  );
};

const gridColumns = (element: Element) =>
  getComputedStyle(element).gridTemplateColumns.split(' ').filter(Boolean)
    .length;

const fieldCard = (section: string, name: string) =>
  page
    .getByTestId(`connection-section-${section}`)
    .getByCSS(`[data-field-name="${name}"]`);

const SNOWFLAKE_STEPS = [
  {
    name: 'CheckAccess',
    mandatory: true,
    description: 'Establish Snowflake connection',
  },
  { name: 'GetSchemas', mandatory: true, description: 'Read schemas' },
  { name: 'GetViews', mandatory: false, description: 'Read views' },
];

/** Opens Snowflake and expands its Advanced Config section. */
const openSnowflakeAdvanced = async () => {
  serveNoServiceNamed();
  await openAddDatabaseService('Snowflake');
  await userEvent.fill(page.getByTestId('service-name'), 'pw_layout_snowflake');
  await userEvent.click(
    page
      .getByTestId('connection-section-advanced')
      .getByRole('button', { name: /Advanced Config/i })
  );

  await expect
    .element(page.getByCSS('.connection-advanced-primary-grid'))
    .toBeVisible();
};

describe('Connection config layout', suiteTimeout(180_000), () => {
  afterEach(() => page.viewport(1440, 900));

  test.each(['Cassandra', 'Cockroach', 'Databricks', 'Glue', 'Greenplum'])(
    '%s: the connection form renders instead of stalling at loading',
    async (connector) => {
      await openAddDatabaseService(connector);

      await expect
        .element(page.getByTestId('connection-schema-loader'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('connection-section-connection'))
        .toBeVisible();
    }
  );

  test('the panel, not the centred form, owns the scroll', async () => {
    // Wide enough to leave blank margins beside the centred form, short
    // enough that the connector grid overflows.
    await page.viewport(1920, 700);
    await serveNoServiceNamed();
    await openAddDatabaseService('Mysql');
    const panel = document.querySelector(
      '.resizable-first-panel'
    ) as HTMLElement;
    const formBody = panel.firstElementChild as HTMLElement;

    expect(box(panel).right - box(formBody).right).toBeGreaterThan(40);
    expect(panel.scrollHeight).toBeGreaterThan(panel.clientHeight);
    expect(formBody.scrollHeight).toBeLessThanOrEqual(formBody.clientHeight);

    // userEvent.wheel points at the panel's centre, over the form: the wheel
    // must still scroll the panel, the one scroll port the margins share.
    await userEvent.wheel(panel, { delta: { y: 600 } });

    await expect.poll(() => panel.scrollTop).toBeGreaterThan(0);
  });

  test('Snowflake scope and advanced fields stay aligned', async () => {
    await openSnowflakeAdvanced();
    await userEvent.click(
      page.getByTestId('connection-section-scope').getByRole('button')
    );
    const scope = page.getByTestId('connection-section-scope');

    await expect
      .element(scope.getByCSS('.connection-section-boolean-grid'))
      .toBeVisible();

    expect(
      gridColumns(scope.getByCSS('.connection-section-boolean-grid').element())
    ).toBe(2);

    for (const [name, help] of [
      [
        'includeTransientTables',
        'Ingest transient tables alongside permanent ones.',
      ],
      ['includeStreams', 'Ingest Snowflake streams as data assets.'],
      ['includeStages', 'Ingest external and internal stages.'],
      [
        'clientSessionKeepAlive',
        'Keep the session alive for long-running scans.',
      ],
    ]) {
      await expect
        .element(fieldCard('scope', name).getByText(help))
        .toBeVisible();
    }

    expect(
      overlaps(
        fieldCard('scope', 'includeTransientTables').element(),
        fieldCard('scope', 'includeStreams').element()
      )
    ).toBe(false);

    const advanced = page.getByTestId('connection-section-advanced');

    expect(
      gridColumns(
        advanced.getByCSS('.connection-advanced-primary-grid').element()
      )
    ).toBe(3);
    expect(
      overlaps(
        fieldCard('advanced', 'useAccessHistory').element(),
        fieldCard('advanced', 'accessHistoryChunkSize').element()
      )
    ).toBe(false);

    const addOption = page.getByTestId('add-item-Connection Options');
    const addButton = addOption.element();
    const icon = addButton.querySelector('[data-icon]') as Element;

    // The add button's icon is centred in it.
    expect(
      Math.abs(
        box(addButton).left +
          box(addButton).width / 2 -
          (box(icon).left + box(icon).width / 2)
      )
    ).toBeLessThan(1);
    expect(
      Math.abs(
        box(addButton).top +
          box(addButton).height / 2 -
          (box(icon).top + box(icon).height / 2)
      )
    ).toBeLessThan(1);

    await userEvent.click(addOption);
    const options = fieldCard('advanced', 'connectionOptions');

    await expect
      .element(options.getByCSS('.core-wrap-if-additional-key input'))
      .toHaveAttribute('placeholder', 'key');

    // The add button and each row's remove button share one right edge.
    const remove = options
      .getByCSS('.core-wrap-if-additional-remove-button')
      .element();

    expect(
      Math.abs(box(addOption.element()).right - box(remove).right)
    ).toBeLessThan(1);
    // The value input carries no label of its own (absent or hidden).
    expect(
      options
        .getByCSS('.core-wrap-if-additional-value .design-field-label')
        .query()
        ?.checkVisibility() ?? false
    ).toBe(false);
  });

  test('Snowflake drops the inactive auth fields from the test payload and unlocks the filters step', async () => {
    serveNoServiceNamed();
    const server = serveTestConnection(SNOWFLAKE_STEPS, [
      {
        name: 'CheckAccess',
        mandatory: true,
        passed: true,
        message: 'Connected',
      },
      {
        name: 'GetSchemas',
        mandatory: true,
        passed: true,
        message: 'Schemas readable',
      },
      {
        name: 'GetViews',
        mandatory: false,
        passed: true,
        message: 'Views readable',
      },
    ]);
    await openAddDatabaseService('Snowflake');
    await userEvent.fill(page.getByTestId('service-name'), 'pw_snowflake_auth');
    await userEvent.fill(field('root/account'), 'fsad');
    await userEvent.fill(field('root/username'), 'openmetadata');
    await userEvent.fill(field('root/warehouse'), 'COMPUTE_WH');
    await userEvent.fill(field('root/authType/password'), 'stale-secret');
    await userEvent.click(page.getByTestId('auth-method-1'));

    await expect
      .element(field('root/authType/password'))
      .not.toBeInTheDocument();

    await userEvent.fill(field('root/authType/privateKey'), 'pem-key');
    await userEvent.click(page.getByTestId('test-connection-btn'));

    await expect.element(connectionDialog()).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: 'Done' }))
      .toBeVisible();

    const { config } = server.created[0].request.connection as {
      config: Record<string, unknown>;
    };

    expect(config).toMatchObject({
      account: 'fsad',
      privateKey: 'pem-key',
      type: 'Snowflake',
      username: 'openmetadata',
      warehouse: 'COMPUTE_WH',
    });
    expect(config.password).toBeUndefined();
    expect(config.authType).toBeUndefined();

    await overlaySettled();
    await userEvent.click(page.getByRole('button', { name: 'Done' }));

    await expect.element(connectionDialog()).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('test-connection-card-Successful'))
      .toBeVisible();

    const next = page.getByRole('button', { name: 'Next: what to ingest' });

    await expect.element(next).toBeEnabled();

    await userEvent.click(next);
    const tables = page.getByTestId('filter-section-tableFilterPattern');

    await expect
      .element(page.getByTestId('filters-config-form'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    await userEvent.click(tables.getByRole('button', { name: /Tables/ }));
    await userEvent.click(
      tables.getByRole('button', { name: 'Only specific tables' })
    );
    await userEvent.fill(
      tables.getByPlaceholder('e.g. a table name'),
      'orders'
    );
    await userEvent.click(tables.getByRole('button', { name: 'Add' }).first());

    await expect
      .element(
        tables.getByText('Only tables matching 1 include rule are in scope.')
      )
      .toBeVisible();

    await userEvent.click(
      tables.getByRole('button', { name: 'Show equivalent regex' })
    );

    await expect
      .element(tables.getByText('includes += .*orders.*'))
      .toBeVisible();
  });
});
