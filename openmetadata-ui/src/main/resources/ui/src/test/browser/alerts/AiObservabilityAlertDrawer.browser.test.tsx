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
 * The AI shell's Add Alert drawer on `/observability/alerts`
 * (`AlertAiForm`): what it sends to test destinations and what its data
 * contract filter lists. Saving is covered by the Playwright write flows.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { serveAlerts } from '../fixtures/alerts';
import { ADMIN, servePersona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { EMPTY_LIST, worker } from '../msw';
import { renderAiApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE_FQN = 'pw_svc.pw_db.pw_schema.pw_orders';

const CONTRACT = {
  id: '0a8f0c1e-0000-4000-8000-000000000501',
  name: 'pw_orders-contract',
  fullyQualifiedName: `${TABLE_FQN}.pw_orders-contract`,
  entity: { id: '0a8f0c1e-0000-4000-8000-000000000502', type: 'table' },
};

const dialog = () => page.getByRole('dialog');
const inDialog = (id: string) => dialog().getByTestId(id);

/** Opens `trigger` and clicks `name` in the list it controls, not in another popup still closing. */
const pick = async (trigger: Locator, name: string) => {
  await userEvent.click(trigger);

  await expect
    .poll(() => trigger.element().getAttribute('aria-controls'))
    .toBeTruthy();

  const listbox = trigger.element().getAttribute('aria-controls');
  await userEvent.click(
    page
      .getByCSS(`[id="${listbox}"]`)
      .getByRole('option', { name, exact: true })
  );
};

/**
 * Closes an open list by clicking the drawer's own copy: Escape would close
 * the drawer itself.
 */
const dismissPopover = async () => {
  await userEvent.click(
    dialog().getByText('Stay current with timely alerts using webhooks.'),
    { position: { x: 4, y: 4 } }
  );

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

const chooseSource = async (name: string) => {
  await userEvent.click(inDialog('source-select').getByRole('combobox'));
  await userEvent.click(
    page.getByRole('listbox').getByTestId(`${name}-option`)
  );
  await dismissPopover();
};

const addDestination = async (index: number, category: string) => {
  await userEvent.click(inDialog('add-destination-button'));
  await pick(
    inDialog(`destination-category-select-${index}`).getByRole('combobox'),
    category
  );
};

const fillEndpoint = (index: number, endpoint: string) =>
  userEvent.fill(
    inDialog(`endpoint-input-${index}`).getByRole('textbox'),
    endpoint
  );

const openDrawer = async () => {
  const addAlert = page.getByTestId('add-alert-button');

  await expect.element(addAlert, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(addAlert);

  await expect.element(inDialog('alert-name-input')).toBeVisible();
};

describe('AI mode › observability alert drawer', suiteTimeout(150_000), () => {
  beforeEach(() => {
    servePersona(ADMIN);
    serveSearch({ user: [], team: [], table: [] });
    worker.use(
      http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
    );
  });

  test('tests only the configured external destinations and shows each status', async () => {
    const server = serveAlerts();
    await renderAiApp('/observability/alerts');
    await openDrawer();
    const testButton = inDialog('test-destination-button');

    await chooseSource('table');
    await addDestination(0, 'Owners');
    await pick(
      inDialog('destination-type-select-0').getByRole('button'),
      'G Chat'
    );

    // An internal destination has nothing to test.
    await expect.element(testButton).toBeDisabled();

    await pick(
      inDialog('destination-category-select-0').getByRole('combobox'),
      'G Chat'
    );
    await fillEndpoint(0, 'http://localhost:1/gchat');
    await addDestination(1, 'Slack');
    await fillEndpoint(1, 'http://localhost:1/slack');
    // A row left unconfigured is not sent.
    await userEvent.click(inDialog('add-destination-button'));

    await expect.element(testButton).toBeEnabled();

    await userEvent.click(testButton);

    await expect.poll(() => server.destinationTests).toHaveLength(1);
    expect(server.destinationTests[0].destinations).toEqual([
      expect.objectContaining({
        type: 'GChat',
        config: expect.objectContaining({
          endpoint: 'http://localhost:1/gchat',
        }),
      }),
      expect.objectContaining({
        type: 'Slack',
        config: expect.objectContaining({
          endpoint: 'http://localhost:1/slack',
        }),
      }),
    ]);

    for (const index of [0, 1]) {
      await expect
        .element(
          inDialog(`destination-${index}`)
            .getByRole('alert')
            .getByText('Success')
        )
        .toBeInTheDocument();
    }

    expect(server.created).toEqual([]);
  });

  test('the data contract name filter lists contracts from the contract search', async () => {
    const contractQueries: string[] = [];
    serveAlerts();
    worker.use(
      http.get('/api/v1/dataContracts/search', ({ request }) => {
        const q = new URL(request.url).searchParams.get('q') ?? '';
        contractQueries.push(q);
        const data = [CONTRACT].filter(({ name }) => name.includes(q));

        return HttpResponse.json({ data, paging: { total: data.length } });
      })
    );
    await renderAiApp('/observability/alerts');
    await openDrawer();

    await chooseSource('dataContract');
    await userEvent.click(inDialog('add-filters'));
    await pick(
      inDialog('filters-select-0').getByRole('button'),
      'Data Contract Name'
    );
    await userEvent.fill(
      inDialog('filters-0').getByRole('combobox'),
      CONTRACT.name
    );

    // The field searches after a debounce; wait for the typed term.
    await expect.poll(() => contractQueries).toContain(CONTRACT.name);
    await expect
      .element(
        page.getByRole('option', {
          name: CONTRACT.fullyQualifiedName,
          exact: true,
        })
      )
      .toBeVisible();
  });
});
