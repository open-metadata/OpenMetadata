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
import { networkIdle } from '../network';
import { closeToasts } from '../session';
import { scaled } from '../timeouts';
import {
  Asset,
  asset,
  card,
  openDataProduct,
  PortsServer,
  PortsSetup,
  PRODUCT,
  TIMEOUT,
} from './dataProductPorts';

// isolate:false shares the toast queue across files: an earlier suite's toast can cover a target.
beforeEach(closeToasts);

const tab = () => page.getByTestId('input-output-ports-tab');
const inputCount = () => page.getByTestId('input-port-count');
const outputCount = () => page.getByTestId('output-port-count');
const lineageHeader = () => page.getByTestId('toggle-lineage-collapse');
const drawer = () => page.getByTestId('asset-selection-modal');
const portActions = (a: Asset) => page.getByTestId(`port-actions-${a.id}`);

/** Opens the data product on its Input / Output Ports tab with these ports. */
const openPorts = async (setup: PortsSetup): Promise<PortsServer> => {
  const server = await openDataProduct(setup, 'input_output_ports');

  await expect.element(tab(), { timeout: scaled(60_000) }).toBeVisible();
  await expect
    .element(inputCount())
    .toHaveTextContent(`(${setup.inputPorts?.length ?? 0})`);
  await expect
    .element(outputCount())
    .toHaveTextContent(`(${setup.outputPorts?.length ?? 0})`);

  return server;
};

/** Opens a port picker and waits for its first page of assets. */
const openDrawer = async (
  button: 'add-input-port-button' | 'add-output-port-button'
) => {
  await userEvent.click(page.getByTestId(button));

  await expect.element(drawer()).toBeVisible();
  await expect.element(drawer().getByTestId('asset-filters')).toBeVisible();
};

const closedDrawer = async () => {
  await expect.element(drawer()).not.toBeInTheDocument();
  await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
};

/**
 * Searches the picker and waits out the debounce: the list shows `a` and
 * nothing else before the caller clicks it.
 */
const searchDrawer = async (a: Asset) => {
  await userEvent.fill(drawer().getByTestId('searchbar'), a.name);

  await expect.element(card(a, drawer())).toBeVisible();
  await expect
    .poll(
      () =>
        drawer().element().querySelectorAll('[data-testid^="table-data-card_"]')
          .length
    )
    .toBe(1);
};

const check = (a: Asset) =>
  userEvent.click(card(a, drawer()).getByTestId('asset-checkbox'));

const save = async () => {
  await userEvent.click(drawer().getByTestId('save-btn'));
  await closedDrawer();
};

const refOf = (a: Asset) =>
  expect.objectContaining({ id: a.id, type: a.entityType });

const lastSearchFilter = (server: PortsServer) =>
  server.searches.at(-1)?.get('query_filter') ?? '';

describe('Ports tab: empty states and counts', () => {
  test('with no assets only an input port can be added', TIMEOUT, async () => {
    await openPorts({ catalog: [asset('table', 1)] });

    await expect
      .element(page.getByTestId('add-input-port-button'))
      .toBeEnabled();
    await expect
      .element(page.getByTestId('no-output-ports-placeholder'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('add-output-port-button'))
      .not.toBeInTheDocument();
  });

  test(
    'with assets and no ports both lists are empty and both can be added',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      await openPorts({ catalog: [table], members: [table.id] });

      await expect
        .element(page.getByTestId('no-input-ports-placeholder'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('no-output-ports-placeholder'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('add-input-port-button'))
        .toBeEnabled();
      await expect
        .element(page.getByTestId('add-output-port-button'))
        .toBeEnabled();
      await expect
        .element(lineageHeader())
        .toHaveTextContent('(0 input, 0 output)');
    }
  );

  test('the counts come from the ports view', TIMEOUT, async () => {
    const [t1, t2] = many(2, (i) => asset('table', i));
    const [d1, d2] = many(2, (i) => asset('dashboard', i));
    const topic = asset('topic', 1);
    const all = [t1, t2, d1, d2, topic];
    await openPorts({
      catalog: all,
      members: all.map((a) => a.id),
      inputPorts: [t1.id, t2.id],
      outputPorts: [d1.id, d2.id, topic.id],
    });

    await expect
      .element(lineageHeader())
      .toHaveTextContent('(2 input, 3 output)');
  });

  test('the lineage section starts collapsed', TIMEOUT, async () => {
    const table = asset('table', 1);
    await openPorts({
      catalog: [table],
      members: [table.id],
      inputPorts: [table.id],
    });

    // The collapsed header carries the counts; the graph loads on expand.
    await expect
      .element(lineageHeader())
      .toHaveTextContent('(1 input, 0 output)');
    await expect
      .element(page.getByTestId('ports-lineage-view'))
      .not.toBeInTheDocument();
  });
});

describe('Ports tab: adding ports', () => {
  test('adds an input port', TIMEOUT, async () => {
    const table = asset('table', 1);
    const server = await openPorts({ catalog: [table], members: [table.id] });

    await openDrawer('add-input-port-button');
    await check(table);
    await save();

    await expect.element(inputCount()).toHaveTextContent('(1)');
    await expect
      .element(card(table, page.getByTestId('input-ports-list')))
      .toBeVisible();
    expect(server.writes).toEqual([
      { path: 'inputPorts/add', body: { assets: [refOf(table)] } },
    ]);
  });

  test('adds an output port', TIMEOUT, async () => {
    const dashboard = asset('dashboard', 1);
    const server = await openPorts({
      catalog: [dashboard],
      members: [dashboard.id],
    });

    await openDrawer('add-output-port-button');
    await check(dashboard);
    await save();

    await expect.element(outputCount()).toHaveTextContent('(1)');
    await expect
      .element(card(dashboard, page.getByTestId('output-ports-list')))
      .toBeVisible();
    expect(server.writes).toEqual([
      { path: 'outputPorts/add', body: { assets: [refOf(dashboard)] } },
    ]);
  });

  test(
    'the output port picker hides assets that are already input ports',
    TIMEOUT,
    async () => {
      const [inputPort, candidate] = many(2, (i) => asset('table', i));
      const server = await openPorts({
        catalog: [inputPort, candidate],
        members: [inputPort.id, candidate.id],
        inputPorts: [inputPort.id],
      });

      await openDrawer('add-output-port-button');

      await expect.element(card(candidate, drawer())).toBeVisible();
      await expect.element(card(inputPort, drawer())).not.toBeInTheDocument();
      // The picker read every input port, then excluded them by id.
      expect(
        server.portReads.map(({ kind, params }) => [kind, params.get('limit')])
      ).toContainEqual(['input', '1000']);
      expect(lastSearchFilter(server)).toContain(
        `"must_not":[{"ids":{"values":["${inputPort.id}"]}}`
      );
    }
  );

  test('adds several input ports at once', TIMEOUT, async () => {
    const [t1, t2] = many(2, (i) => asset('table', i));
    const server = await openPorts({
      catalog: [t1, t2],
      members: [t1.id, t2.id],
    });

    await openDrawer('add-input-port-button');
    await searchDrawer(t1);
    await check(t1);
    await searchDrawer(t2);
    await check(t2);

    await expect.element(drawer().getByText('2 selected')).toBeVisible();

    await save();

    await expect.element(inputCount()).toHaveTextContent('(2)');
    expect(server.writes).toEqual([
      { path: 'inputPorts/add', body: { assets: [refOf(t1), refOf(t2)] } },
    ]);
  });

  test('adds ports of different entity types', TIMEOUT, async () => {
    const table = asset('table', 1);
    const topic = asset('topic', 1);
    const dashboard = asset('dashboard', 1);
    const server = await openPorts({
      catalog: [table, topic, dashboard],
      members: [table.id, topic.id, dashboard.id],
    });

    await openDrawer('add-input-port-button');
    await check(table);
    await save();

    await expect.element(inputCount()).toHaveTextContent('(1)');

    await openDrawer('add-input-port-button');
    await check(topic);
    await save();

    await expect.element(inputCount()).toHaveTextContent('(2)');

    await openDrawer('add-output-port-button');
    await check(dashboard);
    await save();

    await expect.element(outputCount()).toHaveTextContent('(1)');

    const inputs = page.getByTestId('input-ports-list');

    await expect.element(card(table, inputs)).toBeVisible();
    await expect.element(card(topic, inputs)).toBeVisible();
    await expect
      .element(card(dashboard, page.getByTestId('output-ports-list')))
      .toBeVisible();
    expect(server.writes.map((w) => [w.path, w.body.assets])).toEqual([
      ['inputPorts/add', [refOf(table)]],
      ['inputPorts/add', [refOf(topic)]],
      ['outputPorts/add', [refOf(dashboard)]],
    ]);
  });

  test('cancelling the picker adds nothing', TIMEOUT, async () => {
    const table = asset('table', 1);
    const server = await openPorts({ catalog: [table], members: [table.id] });

    await openDrawer('add-input-port-button');
    await userEvent.click(drawer().getByTestId('cancel-btn'));
    await closedDrawer();

    await expect
      .element(page.getByTestId('no-input-ports-placeholder'))
      .toBeVisible();
    expect(server.writes).toEqual([]);
  });

  test(
    'the input port picker offers assets outside the data product',
    TIMEOUT,
    async () => {
      const [member, outsider] = many(2, (i) => asset('table', i));
      const server = await openPorts({
        catalog: [member, outsider],
        members: [member.id],
      });

      await openDrawer('add-input-port-button');
      await searchDrawer(outsider);

      expect(lastSearchFilter(server)).not.toContain(
        'dataProducts.fullyQualifiedName'
      );
    }
  );

  test(
    'adds an input port from an asset outside the data product',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      const server = await openPorts({ catalog: [table] });

      await openDrawer('add-input-port-button');
      await check(table);
      await save();

      await expect.element(inputCount()).toHaveTextContent('(1)');
      await expect
        .element(card(table, page.getByTestId('input-ports-list')))
        .toBeVisible();
      expect(server.inputPorts()).toEqual([table.id]);
    }
  );

  test(
    'the output port picker says output ports come from the assets',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      await openPorts({ catalog: [table], members: [table.id] });

      await openDrawer('add-output-port-button');

      await expect
        .element(drawer().getByTestId('asset-selection-info-banner'))
        .toHaveTextContent(
          'Output ports can only be added from assets that belong to this Data Product'
        );
    }
  );

  test('the input port picker shows no such banner', TIMEOUT, async () => {
    await openPorts({ catalog: [asset('table', 1)] });

    await openDrawer('add-input-port-button');

    await expect
      .element(drawer().getByTestId('asset-selection-info-banner'))
      .not.toBeInTheDocument();
  });

  test(
    'the output port picker lists only the data product assets',
    TIMEOUT,
    async () => {
      const [member, outsider] = many(2, (i) => asset('table', i));
      const server = await openPorts({
        catalog: [member, outsider],
        members: [member.id],
      });

      await openDrawer('add-output-port-button');

      await expect.element(card(member, drawer())).toBeVisible();
      await expect.element(card(outsider, drawer())).not.toBeInTheDocument();

      await userEvent.fill(drawer().getByTestId('searchbar'), outsider.name);

      await expect
        .poll(() => server.searches.at(-1)?.get('q') ?? '')
        .toContain(outsider.name);
      await expect.element(card(member, drawer())).not.toBeInTheDocument();
      await expect.element(card(outsider, drawer())).not.toBeInTheDocument();
      expect(lastSearchFilter(server)).toContain(
        `{"term":{"dataProducts.fullyQualifiedName":"${PRODUCT.fullyQualifiedName}"}}`
      );
    }
  );
});

describe('Ports tab: port lists', () => {
  test('the input ports list shows a card per port', TIMEOUT, async () => {
    const tables = many(3, (i) => asset('table', i));
    await openPorts({
      catalog: tables,
      members: tables.map((t) => t.id),
      inputPorts: tables.map((t) => t.id),
    });

    const list = page.getByTestId('input-ports-list');
    for (const table of tables) {
      await expect.element(card(table, list)).toBeVisible();
    }
  });

  test('the output ports list shows a card per port', TIMEOUT, async () => {
    const dashboards = many(2, (i) => asset('dashboard', i));
    await openPorts({
      catalog: dashboards,
      members: dashboards.map((d) => d.id),
      outputPorts: dashboards.map((d) => d.id),
    });

    const list = page.getByTestId('output-ports-list');
    for (const dashboard of dashboards) {
      await expect.element(card(dashboard, list)).toBeVisible();
    }
  });

  test(
    'a port offers Remove to a user who can edit the data product',
    TIMEOUT,
    async () => {
      const table = asset('table', 1);
      await openPorts({
        catalog: [table],
        members: [table.id],
        inputPorts: [table.id],
      });

      await userEvent.click(portActions(table));

      await expect
        .element(page.getByRole('menuitem', { name: 'Remove' }))
        .toBeVisible();
    }
  );
});

describe('Ports tab: removing ports', () => {
  const removeDialog = () => page.getByRole('dialog', { name: 'Remove Port' });

  const askToRemove = async (a: Asset) => {
    await userEvent.click(portActions(a));
    await userEvent.click(page.getByRole('menuitem', { name: 'Remove' }));

    await expect.element(removeDialog()).toBeVisible();
  };

  const confirmRemove = async () => {
    await userEvent.click(
      removeDialog().getByRole('button', { name: 'Remove', exact: true })
    );

    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
  };

  test('removes one input port', TIMEOUT, async () => {
    const [t1, t2] = many(2, (i) => asset('table', i));
    const server = await openPorts({
      catalog: [t1, t2],
      members: [t1.id, t2.id],
      inputPorts: [t1.id, t2.id],
    });

    await askToRemove(t1);

    await expect
      .element(removeDialog())
      .toHaveTextContent(`Are you sure you want to remove ${t1.displayName}`);

    await confirmRemove();

    await expect.element(portActions(t1)).not.toBeInTheDocument();
    await expect.element(portActions(t2)).toBeVisible();
    await expect.element(inputCount()).toHaveTextContent('(1)');
    expect(server.writes).toEqual([
      { path: 'inputPorts/remove', body: { assets: [refOf(t1)] } },
    ]);
  });

  test('removes one output port', TIMEOUT, async () => {
    const [d1, d2] = many(2, (i) => asset('dashboard', i));
    const server = await openPorts({
      catalog: [d1, d2],
      members: [d1.id, d2.id],
      outputPorts: [d1.id, d2.id],
    });

    await askToRemove(d1);
    await confirmRemove();

    await expect
      .element(page.getByText(`"${d1.displayName}" deleted successfully!`))
      .toBeVisible();
    await expect.element(portActions(d1)).not.toBeInTheDocument();
    await expect.element(portActions(d2)).toBeVisible();
    await expect.element(outputCount()).toHaveTextContent('(1)');
    expect(server.writes).toEqual([
      { path: 'outputPorts/remove', body: { assets: [refOf(d1)] } },
    ]);
  });

  test('cancelling the removal keeps the port', TIMEOUT, async () => {
    const table = asset('table', 1);
    const server = await openPorts({
      catalog: [table],
      members: [table.id],
      inputPorts: [table.id],
    });

    await askToRemove(table);
    await userEvent.click(
      removeDialog().getByRole('button', { name: 'Cancel', exact: true })
    );

    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
    await expect.element(portActions(table)).toBeVisible();
    await expect.element(inputCount()).toHaveTextContent('(1)');
    expect(server.writes).toEqual([]);
  });

  test('removing the last port shows the empty state', TIMEOUT, async () => {
    const table = asset('table', 1);
    await openPorts({
      catalog: [table],
      members: [table.id],
      inputPorts: [table.id],
    });

    await askToRemove(table);
    await confirmRemove();

    await expect
      .element(page.getByText(`"${table.displayName}" deleted successfully!`))
      .toBeVisible();
    await expect
      .element(page.getByTestId('no-input-ports-placeholder'))
      .toBeVisible();
    await expect.element(inputCount()).toHaveTextContent('(0)');
  });
});

describe('Ports tab: collapsing sections', () => {
  const lineageView = () => page.getByTestId('ports-lineage-view');
  const inputList = () => page.getByTestId('input-ports-list');
  const outputList = () => page.getByTestId('output-ports-list');

  const withBothPorts = () => {
    const table = asset('table', 1);
    const dashboard = asset('dashboard', 1);

    return openPorts({
      catalog: [table, dashboard],
      members: [table.id, dashboard.id],
      inputPorts: [table.id],
      outputPorts: [dashboard.id],
    });
  };

  test('the lineage section expands and collapses', TIMEOUT, async () => {
    await withBothPorts();

    await expect.element(lineageView()).not.toBeInTheDocument();

    await userEvent.click(lineageHeader());

    await expect.element(lineageView()).toBeVisible();

    await userEvent.click(lineageHeader());

    await expect.element(lineageView()).not.toBeVisible();
  });

  test('the input ports section collapses and expands', TIMEOUT, async () => {
    await withBothPorts();

    await expect.element(inputList()).toBeVisible();
    await expect
      .element(page.getByTestId('add-input-port-button'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('toggle-input-ports-collapse'));

    await expect.element(inputList()).not.toBeVisible();
    await expect
      .element(page.getByTestId('add-input-port-button'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('toggle-input-ports-collapse'));

    await expect.element(inputList()).toBeVisible();
    await expect
      .element(page.getByTestId('add-input-port-button'))
      .toBeVisible();
  });

  test('the output ports section collapses and expands', TIMEOUT, async () => {
    await withBothPorts();

    await expect.element(outputList()).toBeVisible();

    await userEvent.click(page.getByTestId('toggle-output-ports-collapse'));

    await expect.element(outputList()).not.toBeVisible();
    await expect
      .element(page.getByTestId('add-output-port-button'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('toggle-output-ports-collapse'));

    await expect.element(outputList()).toBeVisible();
    await expect
      .element(page.getByTestId('add-output-port-button'))
      .toBeVisible();
  });

  test('each section collapses on its own', TIMEOUT, async () => {
    await withBothPorts();

    await userEvent.click(page.getByTestId('toggle-input-ports-collapse'));

    await expect.element(inputList()).not.toBeVisible();
    await expect.element(outputList()).toBeVisible();

    await userEvent.click(lineageHeader());

    await expect.element(lineageView()).toBeVisible();
    await expect.element(inputList()).not.toBeVisible();
    await expect.element(outputList()).toBeVisible();
  });
});

describe('Ports tab: paging', () => {
  test('the input ports list pages through the ports', TIMEOUT, async () => {
    const tables = many(20, (i) => asset('table', i));
    const server = await openPorts({
      catalog: tables,
      members: tables.map((t) => t.id),
      inputPorts: tables.map((t) => t.id),
    });

    const list = page.getByTestId('input-ports-list');

    await expect.element(card(tables[0], list)).toBeVisible();
    await expect.element(card(tables[15], list)).not.toBeInTheDocument();

    await userEvent.click(list.getByTestId('next'));

    await expect.element(card(tables[15], list)).toBeVisible();
    await expect.element(card(tables[0], list)).not.toBeInTheDocument();

    await networkIdle();

    expect(
      server.portReads
        .filter(({ kind }) => kind === 'input')
        .map(({ params }) => params.get('offset'))
        .filter((offset) => offset !== null)
    ).toEqual(['0', '15']);
  });

  test(
    'paging the input ports leaves the output ports on their first page',
    TIMEOUT,
    async () => {
      const tables = many(20, (i) => asset('table', i));
      const [d1, d2] = many(2, (i) => asset('dashboard', i));
      const all = [...tables, d1, d2];
      const server = await openPorts({
        catalog: all,
        members: all.map((a) => a.id),
        inputPorts: tables.map((t) => t.id),
        outputPorts: [d1.id, d2.id],
      });
      const inputs = page.getByTestId('input-ports-list');

      await expect.element(card(tables[0], inputs)).toBeVisible();

      await userEvent.click(inputs.getByTestId('next'));

      await expect.element(card(tables[15], inputs)).toBeVisible();

      // Removing an output port refreshes the output list at its own page.
      await userEvent.click(portActions(d1));
      await userEvent.click(page.getByRole('menuitem', { name: 'Remove' }));
      await userEvent.click(
        page
          .getByRole('dialog', { name: 'Remove Port' })
          .getByRole('button', { name: 'Remove', exact: true })
      );

      await expect.element(outputCount()).toHaveTextContent('(1)');
      await expect
        .element(card(d2, page.getByTestId('output-ports-list')))
        .toBeVisible();
      await expect.element(card(tables[15], inputs)).toBeVisible();

      const outputOffsets = server.portReads
        .filter(({ kind, params }) => kind === 'output' && params.has('offset'))
        .map(({ params }) => params.get('offset'));

      expect(outputOffsets.length).toBeGreaterThan(1);
      expect(new Set(outputOffsets)).toEqual(new Set(['0']));
    }
  );
});

describe('Ports tab: picker quick filters', () => {
  const popover = () => page.getByTestId('drop-down-menu');
  const trigger = (key: string) => page.getByTestId(`search-dropdown-${key}`);
  const badge = (key: string) => trigger(key).getByTestId('filter-count-badge');

  const openFilter = async (key: string) => {
    await userEvent.click(trigger(key));

    await expect.element(popover()).toBeVisible();
  };

  const listed = () =>
    [
      ...drawer()
        .element()
        .querySelectorAll('[data-testid^="table-data-card_"]'),
    ].map((el) =>
      el.getAttribute('data-testid')?.replace('table-data-card_', '')
    );

  /** The four assets the Playwright matrix seeded: one table carries Tier1. */
  const seeded = () => ({
    tiered: asset('table', 1, { tier: 'Tier.Tier1' }),
    plain: asset('table', 2),
    topic: asset('topic', 1),
    dashboard: asset('dashboard', 1),
  });

  const runMatrix = async (
    button: 'add-input-port-button' | 'add-output-port-button',
    members: boolean
  ) => {
    const { tiered, plain, topic, dashboard } = seeded();
    const all = [tiered, plain, topic, dashboard];
    const server = await openPorts({
      catalog: all,
      members: members ? all.map((a) => a.id) : [],
    });
    const fqns = (...assets: Asset[]) =>
      assets.map((a) => a.fullyQualifiedName).sort();

    await openDrawer(button);

    await expect.poll(() => listed().sort()).toEqual(fqns(...all));

    // The popover is interactive and its search filters its options.
    await openFilter('entityType');

    await expect.element(popover().getByTestId('table')).toBeVisible();
    await expect.element(popover().getByTestId('topic')).toBeVisible();

    await userEvent.fill(popover().getByRole('textbox'), 'table');

    await expect.element(popover().getByTestId('table')).toBeVisible();
    await expect
      .element(popover().getByTestId('topic'))
      .not.toBeInTheDocument();

    await userEvent.fill(
      popover().getByRole('textbox'),
      'a-non-existent-option-value'
    );

    await expect.element(popover()).toHaveTextContent(/no data available/i);

    await userEvent.click(popover().getByTestId('close-btn'));

    await expect.element(popover()).not.toBeInTheDocument();

    // Close discards the staged selection.
    await openFilter('entityType');
    await userEvent.click(popover().getByTestId('dashboard'));
    await userEvent.click(popover().getByTestId('close-btn'));

    await expect.element(popover()).not.toBeInTheDocument();
    await expect.element(badge('entityType')).not.toBeInTheDocument();
    expect(listed().sort()).toEqual(fqns(...all));

    // Selecting a type and Update narrows the list to it.
    await openFilter('entityType');
    await userEvent.click(popover().getByTestId('table'));
    await userEvent.click(popover().getByTestId('update-btn'));

    await expect.element(popover()).not.toBeInTheDocument();
    await expect.element(badge('entityType')).toHaveTextContent('1');
    await expect.poll(() => listed().sort()).toEqual(fqns(tiered, plain));
    expect(lastSearchFilter(server)).toContain(
      '{"term":{"entityType":"table"}}'
    );

    // A second filter intersects with the first.
    await openFilter('tier.tagFQN');
    await userEvent.click(popover().getByTestId('Tier.Tier1'));
    await userEvent.click(popover().getByTestId('update-btn'));

    await expect.element(popover()).not.toBeInTheDocument();
    await expect.poll(() => listed()).toEqual(fqns(tiered));

    const filter = lastSearchFilter(server);

    expect(filter).toContain('{"term":{"entityType":"table"}}');
    expect(filter).toContain('{"term":{"tier.tagFQN":"Tier.Tier1"}}');

    await userEvent.click(drawer().getByTestId('cancel-btn'));
    await closedDrawer();

    return filter;
  };

  test('the input port picker filters by type and tier', TIMEOUT, async () => {
    const filter = await runMatrix('add-input-port-button', false);

    expect(filter).not.toContain('dataProducts.fullyQualifiedName');
  });

  test(
    'the output port picker filters by type and tier within the assets',
    TIMEOUT,
    async () => {
      const filter = await runMatrix('add-output-port-button', true);

      expect(filter).toContain(
        `{"term":{"dataProducts.fullyQualifiedName":"${PRODUCT.fullyQualifiedName}"}}`
      );
    }
  );
});
