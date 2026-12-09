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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { many } from '../fixtures/entities';
import { closeToasts } from '../session';
import { scaled } from '../timeouts';
import {
  Asset,
  asset,
  card,
  openDataProduct,
  PortsSetup,
  TIMEOUT,
} from './dataProductPorts';

// isolate:false shares the toast queue across files: an earlier suite's toast can cover a target.
beforeEach(closeToasts);

const warning = () => page.getByTestId('output-port-removal-warning');
const dialog = () => page.getByRole('dialog');

/** Opens the data product's Assets tab and waits for every asset card. */
const openAssets = async (setup: PortsSetup) => {
  const server = await openDataProduct(setup, 'assets');
  for (const id of setup.members ?? []) {
    const member = setup.catalog.find((a) => a.id === id) as Asset;

    await expect
      .element(card(member), { timeout: scaled(60_000) })
      .toBeVisible();
  }

  return server;
};

/** Asks to remove one asset from its card's menu. */
const askToRemove = async (a: Asset) => {
  await userEvent.click(
    page.getByTestId(`manage-button-${a.fullyQualifiedName}`)
  );
  await userEvent.click(page.getByTestId('delete-button'));

  await expect.element(dialog()).toBeVisible();
};

describe('Data product assets: removing an output port asset warns', () => {
  test(
    'removing an asset that is an output port warns about the port',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      await openAssets({
        catalog: [table],
        members: [table.id],
        outputPorts: [table.id],
      });

      await askToRemove(table);

      await expect
        .element(warning())
        .toHaveTextContent('This asset is also configured as an Output Port');
    }
  );

  test(
    'removing an asset that is not an output port does not warn',
    TIMEOUT,
    async () => {
      const [t1, t2] = many(2, (i) => asset('table', i));
      await openAssets({
        catalog: [t1, t2],
        members: [t1.id, t2.id],
        outputPorts: [t2.id],
      });

      await askToRemove(t1);

      await expect
        .element(dialog())
        .toHaveTextContent(`Are you sure you want to remove ${t1.displayName}`);
      await expect.element(warning()).not.toBeInTheDocument();
    }
  );

  test(
    'a bulk removal lists only the assets that are output ports',
    TIMEOUT,
    async () => {
      const tables = many(3, (i) => asset('table', i));
      const [t1, t2, t3] = tables;
      await openAssets({
        catalog: tables,
        members: tables.map((t) => t.id),
        outputPorts: [t1.id, t2.id],
      });

      await userEvent.click(page.getByTestId('select-all-assets'));

      await expect.element(page.getByText('3 items selected')).toBeVisible();

      await userEvent.click(page.getByTestId('delete-all-button'));

      await expect
        .element(warning())
        .toHaveTextContent(
          'The following asset(s) are also configured as Output Ports'
        );

      const listed = [...warning().element().querySelectorAll('li')].map(
        (li) => li.textContent
      );

      expect(listed).toEqual([t1.displayName, t2.displayName]);
      expect(listed).not.toContain(t3.displayName);
    }
  );

  test(
    'with no output ports removing an asset does not warn',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      await openAssets({ catalog: [table], members: [table.id] });

      await askToRemove(table);

      await expect.element(warning()).not.toBeInTheDocument();
    }
  );

  test(
    'removing an output port asset also removes the port',
    TIMEOUT,
    async () => {
      const [t1, t2] = many(2, (i) => asset('table', i));
      const server = await openAssets({
        catalog: [t1, t2],
        members: [t1.id, t2.id],
        outputPorts: [t1.id, t2.id],
      });

      await userEvent.click(card(t1).getByTestId('asset-checkbox'));

      await expect.element(page.getByText('1 items selected')).toBeVisible();

      await userEvent.click(page.getByTestId('delete-all-button'));

      await expect.element(warning()).toBeVisible();

      await userEvent.click(dialog().getByTestId('save-button'));

      await expect.element(dialog()).not.toBeInTheDocument();
      await expect.element(card(t1)).not.toBeInTheDocument();
      expect(server.writes).toEqual([
        {
          path: 'assets/remove',
          body: {
            assets: [expect.objectContaining({ id: t1.id, type: 'table' })],
          },
        },
      ]);

      await userEvent.click(page.getByTestId('input_output_ports'));

      await expect
        .element(page.getByTestId('output-port-count'))
        .toHaveTextContent('(1)');
      await expect
        .element(card(t2, page.getByTestId('output-ports-list')))
        .toBeVisible();
      await expect
        .element(card(t1, page.getByTestId('output-ports-list')))
        .not.toBeInTheDocument();
    }
  );
});
