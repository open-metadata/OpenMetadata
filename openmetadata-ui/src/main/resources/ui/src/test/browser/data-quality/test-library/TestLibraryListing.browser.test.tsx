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
 * The Test Library listing at /test-library: columns, search, sort and filters
 * held in the URL, paging resets, the refetch state, the details panel, the
 * enable switch and what each persona may do with a row; and the AI-mode page
 * at /observability/test-library.
 */
import { http } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../../constants/constants';
import {
  EntityType,
  ProviderType,
  TestDefinition,
  TestPlatform,
} from '../../../../generated/tests/testDefinition';
import { queryClient } from '../../../../queryClient';
import { serveObservability } from '../../app-mode/appMode';
import { openPicker } from '../../entity-matrix/entityMatrix';
import { makeTestCase, serveTestCases } from '../../fixtures/dataQuality';
import { many } from '../../fixtures/entities';
import { encodeCursor } from '../../fixtures/paging';
import { ADMIN, Persona, servePersona } from '../../fixtures/personas';
import {
  makeTestDefinition,
  serveTestDefinitions,
  TEST_DEFINITION_EDITOR,
  TEST_DEFINITION_VIEWER,
} from '../../fixtures/testDefinitions';
import { worker } from '../../msw';
import { networkIdle } from '../../network';
import { describePaginatedList } from '../../paginationContract';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const USER_TABLE = makeTestDefinition(1, { displayName: 'Alpha rule' });
const SYSTEM_COLUMN = makeTestDefinition(2, {
  displayName: 'Bravo rule',
  entityType: EntityType.Column,
  provider: ProviderType.System,
});
const EXTERNAL = makeTestDefinition(3, {
  displayName: 'Charlie rule',
  testPlatforms: [TestPlatform.Dbt, TestPlatform.GreatExpectations],
});
const DEFINITIONS = [USER_TABLE, SYSTEM_COLUMN, EXTERNAL];
/** More than one page, for the paging resets. */
const MANY = many(PAGE_SIZE_BASE + 5, (i) => makeTestDefinition(i));
const PAGE_TWO = `/test-library?currentPage=2&cursorType=after&cursorValue=${encodeCursor(
  PAGE_SIZE_BASE
)}`;

const table = () => page.getByTestId('test-definition-table');
const header = (name: string) => page.getByRole('columnheader', { name });
const lastCall = (calls: URL[]) => calls[calls.length - 1];
const urlParam = (key: string) => new URL(location.href).searchParams.get(key);
/** The URL changes first; the refetch it triggers follows. */
const sent = (calls: URL[], key: string) => () =>
  lastCall(calls).searchParams.get(key);
/** Back on page 1, whether the URL says so or drops the page altogether. */
const expectFirstPage = async (calls: URL[]) => {
  await expect.poll(sent(calls, 'after')).toBeNull();
  expect(urlParam('cursorValue')).toBeNull();
  expect(urlParam('currentPage') ?? '1').toBe('1');
  await expect
    .element(page.getByTestId('page-indicator'))
    .toHaveTextContent(/1\s*of\s*\d+/);
};

/** The display names of the rows on screen, top to bottom. */
const rowNames = () =>
  Array.from(table().element().querySelectorAll('tbody tr td:first-child')).map(
    (cell) => cell.textContent?.trim()
  );

const switchOf = (definition: TestDefinition) =>
  page.getByTestId(`enable-switch-${definition.name}`).getByRole('switch');
/** The input sits under its label, which takes the click. */
const toggle = (definition: TestDefinition) =>
  userEvent.click(page.getByTestId(`enable-switch-${definition.name}`));

const mount = async (
  url = '/test-library',
  { persona = ADMIN, definitions = DEFINITIONS } = {}
) => {
  servePersona(persona);
  const server = serveTestDefinitions(definitions, persona);
  const screen = await renderApp(url, persona.user);

  await expect
    .poll(() => server.calls.length, { timeout: scaled(60_000) })
    .toBeGreaterThan(0);
  await expect.element(table(), { timeout: scaled(60_000) }).toBeVisible();

  await networkIdle();

  return {
    server,
    remount: async () => {
      const at = currentUrl();
      await screen.unmount();
      await renderApp(at, persona.user);
      await networkIdle();
    },
  };
};

/** Opens a quick filter, picks an option and applies it. */
const applyFilter = async (label: string, option: string) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${label}`));

  await expect.element(page.getByTestId('drop-down-menu')).toBeVisible();

  await userEvent.click(page.getByTestId(option));
  await userEvent.click(page.getByTestId('update-btn'));

  await expect
    .element(page.getByTestId('drop-down-menu'))
    .not.toBeInTheDocument();

  await networkIdle();
};

beforeEach(() => {
  queryClient.clear();
});

afterEach(async () => {
  await networkIdle();
});

describe('Test Library listing', suiteTimeout(120_000), () => {
  test('shows every column, with entity type and platforms per row', async () => {
    await mount();

    for (const name of [
      'Name',
      'Description',
      'Entity Type',
      'Test Platforms',
      'Enabled',
      'Actions',
    ]) {
      await expect.element(header(name)).toBeVisible();
    }

    expect(rowNames()).toEqual(['Alpha rule', 'Bravo rule', 'Charlie rule']);

    const external = page.getByRole('row', { name: /Charlie rule/ });

    await expect
      .element(external.getByText('dbt, GreatExpectations'))
      .toBeVisible();
    await expect
      .element(
        page.getByRole('row', { name: /Bravo rule/ }).getByText('COLUMN')
      )
      .toBeVisible();
  });

  test('searches on the server, keeps the term in the URL and restores it', async () => {
    const { server, remount } = await mount();

    await userEvent.fill(page.getByTestId('test-definition-search'), 'charlie');

    await expect
      .poll(() => lastCall(server.calls).searchParams.get('q'))
      .toBe('charlie');
    await expect.poll(() => urlParam('q')).toBe('charlie');
    await expect.poll(rowNames).toEqual(['Charlie rule']);

    const before = server.calls.length;
    await remount();

    await expect
      .element(page.getByTestId('test-definition-search'))
      .toHaveValue('charlie');
    // The input shows the URL term on first render; the search request starts later, from an effect.
    await expect.poll(() => server.calls.length).toBeGreaterThan(before);
    await expect
      .poll(() => lastCall(server.calls).searchParams.get('q'))
      .toBe('charlie');
    await expect.poll(rowNames).toEqual(['Charlie rule']);
  });

  test('sorts by display name in both directions', async () => {
    const { server } = await mount();

    await expect
      .element(header('Name'))
      .toHaveAttribute('aria-sort', 'ascending');

    await userEvent.click(header('Name'));

    await expect
      .element(header('Name'))
      .toHaveAttribute('aria-sort', 'descending');
    expect(urlParam('sortField')).toBe('displayName');
    expect(urlParam('sortOrder')).toBe('desc');
    await expect.poll(sent(server.calls, 'sortOrder')).toBe('desc');
    await expect
      .poll(rowNames)
      .toEqual(['Charlie rule', 'Bravo rule', 'Alpha rule']);

    await userEvent.click(header('Name'));

    await expect
      .element(header('Name'))
      .toHaveAttribute('aria-sort', 'ascending');
    expect(urlParam('sortOrder')).toBe('asc');
    await expect
      .poll(rowNames)
      .toEqual(['Alpha rule', 'Bravo rule', 'Charlie rule']);
  });

  test('sorts by entity type and by test platforms', async () => {
    const { server } = await mount();

    await userEvent.click(header('Entity Type'));

    await expect
      .element(header('Entity Type'))
      .toHaveAttribute('aria-sort', 'ascending');
    expect(urlParam('sortField')).toBe('entityType');
    await expect.poll(sent(server.calls, 'sortField')).toBe('entityType');
    await expect.poll(() => rowNames()[0]).toBe('Bravo rule');

    await userEvent.click(header('Test Platforms'));

    await expect
      .element(header('Test Platforms'))
      .toHaveAttribute('aria-sort', 'ascending');
    expect(urlParam('sortField')).toBe('testPlatforms');
    await expect.poll(sent(server.calls, 'sortField')).toBe('testPlatforms');
    await expect.poll(() => rowNames()[0]).toBe('Charlie rule');
  });

  test('restores a sorted listing from the URL', async () => {
    const { server } = await mount(
      '/test-library?sortField=entityType&sortOrder=desc'
    );

    expect(server.calls[0].searchParams.get('sortField')).toBe('entityType');
    expect(server.calls[0].searchParams.get('sortOrder')).toBe('desc');
    await expect
      .element(header('Entity Type'))
      .toHaveAttribute('aria-sort', 'descending');
    await expect.element(header('Name')).toHaveAttribute('aria-sort', 'none');
    expect(rowNames()[2]).toBe('Bravo rule');
  });

  test('goes back to the first page when the sort changes', async () => {
    const { server } = await mount(PAGE_TWO, { definitions: MANY });

    expect(lastCall(server.calls).searchParams.get('after')).toBe(
      encodeCursor(PAGE_SIZE_BASE)
    );

    await userEvent.click(header('Entity Type'));

    await expect.poll(() => urlParam('sortField')).toBe('entityType');

    await expectFirstPage(server.calls);
  });

  test('goes back to the first page when a filter changes', async () => {
    const { server } = await mount(PAGE_TWO, { definitions: MANY });

    await applyFilter('Entity Type', EntityType.Table);

    expect(urlParam('entityType')).toBe(EntityType.Table);
    await expect.poll(sent(server.calls, 'entityType')).toBe(EntityType.Table);

    await expectFirstPage(server.calls);
  });

  test('keeps the previous rows on screen but inert while refetching', async () => {
    await mount();
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    // Holds the next list request, then falls through to the fixture handler.
    worker.use(
      http.get(
        '/api/v1/dataQuality/testDefinitions',
        async () => {
          await held;
        },
        { once: true }
      )
    );

    await userEvent.click(header('Name'));

    // Released even when an assertion fails, so the held request cannot leave
    // afterEach's networkIdle waiting until the suite timeout.
    try {
      await expect
        .element(page.getByTestId('test-definition-table-container'))
        .toHaveAttribute('aria-busy', 'true');
      expect(rowNames()).toEqual(['Alpha rule', 'Bravo rule', 'Charlie rule']);
      await expect.element(switchOf(USER_TABLE)).toBeDisabled();
      await expect
        .element(page.getByTestId(`edit-test-definition-${USER_TABLE.name}`))
        .toBeDisabled();
      await expect
        .element(page.getByTestId(`delete-test-definition-${USER_TABLE.name}`))
        .toBeDisabled();
    } finally {
      release();
    }

    await expect
      .element(page.getByTestId('test-definition-table-container'))
      .toHaveAttribute('aria-busy', 'false');
    await expect
      .poll(rowNames)
      .toEqual(['Charlie rule', 'Bravo rule', 'Alpha rule']);
    await expect.element(switchOf(USER_TABLE)).toBeEnabled();
  });
});

describe('Test Library filters', suiteTimeout(120_000), () => {
  test('a single-select filter sends its value and reflects it in the URL and the menu', async () => {
    const { server } = await mount();

    await userEvent.click(page.getByTestId('search-dropdown-Entity Type'));
    const column = page.getByTestId(EntityType.Column);

    await expect.element(column).toHaveAttribute('aria-checked', 'false');

    await userEvent.click(column);

    await expect.element(column).toHaveAttribute('aria-checked', 'true');

    await userEvent.click(column);

    await expect.element(column).toHaveAttribute('aria-checked', 'false');
    expect(page.getByTestId('clear-button').query()).toBeNull();

    await userEvent.click(column);
    await userEvent.click(page.getByTestId('update-btn'));

    await expect
      .element(page.getByTestId('drop-down-menu'))
      .not.toBeInTheDocument();
    await expect.poll(() => urlParam('entityType')).toBe(EntityType.Column);
    await expect.poll(sent(server.calls, 'entityType')).toBe(EntityType.Column);
    await expect.poll(rowNames).toEqual(['Bravo rule']);

    await applyFilter('Entity Type', EntityType.Table);

    expect(urlParam('entityType')).toBe(EntityType.Table);

    await userEvent.click(page.getByTestId('search-dropdown-Entity Type'));

    await expect
      .element(page.getByTestId(EntityType.Table))
      .toHaveAttribute('aria-checked', 'true');
    await expect
      .element(page.getByTestId(EntityType.Column))
      .toHaveAttribute('aria-checked', 'false');

    await userEvent.keyboard('{Escape}');
  });

  test('combines filters in the URL and drops one at a time', async () => {
    const { server } = await mount();

    await applyFilter('Entity Type', EntityType.Table);
    await applyFilter('Test Platforms', TestPlatform.Dbt);

    expect(urlParam('entityType')).toBe(EntityType.Table);
    expect(urlParam('testPlatforms')).toBe(TestPlatform.Dbt);
    await expect
      .poll(sent(server.calls, 'testPlatform'))
      .toBe(TestPlatform.Dbt);
    await expect.poll(rowNames).toEqual(['Charlie rule']);

    await applyFilter('Entity Type', EntityType.Table);

    expect(urlParam('entityType')).toBeNull();
    expect(urlParam('testPlatforms')).toBe(TestPlatform.Dbt);
    await expect.poll(sent(server.calls, 'entityType')).toBeNull();
  });

  test('restores filters from the URL and keeps a changed one across a remount', async () => {
    const { server, remount } = await mount(
      '/test-library?entityType=TABLE&testPlatforms=OpenMetadata'
    );

    expect(server.calls[0].searchParams.get('entityType')).toBe(
      EntityType.Table
    );
    expect(server.calls[0].searchParams.get('testPlatform')).toBe(
      TestPlatform.OpenMetadata
    );
    await expect.poll(rowNames).toEqual(['Alpha rule']);

    await applyFilter('Entity Type', EntityType.Column);

    await expect.poll(sent(server.calls, 'entityType')).toBe(EntityType.Column);

    await remount();

    expect(lastCall(server.calls).searchParams.get('entityType')).toBe(
      EntityType.Column
    );
    expect(lastCall(server.calls).searchParams.get('testPlatform')).toBe(
      TestPlatform.OpenMetadata
    );

    await userEvent.click(page.getByTestId('search-dropdown-Entity Type'));

    await expect
      .element(page.getByTestId(EntityType.Column))
      .toHaveAttribute('aria-checked', 'true');

    await userEvent.keyboard('{Escape}');
  });
});

describe('Test Library rows', suiteTimeout(120_000), () => {
  test('opens a definition in a panel that lists its test cases', async () => {
    const testCase = makeTestCase(1, {
      testDefinition: {
        id: USER_TABLE.id ?? '',
        type: 'testDefinition',
        name: USER_TABLE.name,
        fullyQualifiedName: USER_TABLE.fullyQualifiedName,
      },
    });
    const testCaseCalls = serveTestCases([testCase]);
    await mount();

    await userEvent.click(page.getByTestId(USER_TABLE.name));

    const panel = page.getByTestId('test-definition-details-panel');

    await expect
      .element(panel.getByTestId('test-definition-details-name'))
      .toHaveTextContent('Alpha rule');
    await expect
      .element(panel.getByText(testCase.displayName ?? ''))
      .toBeVisible();
    expect(lastCall(testCaseCalls).searchParams.get('testDefinition')).toBe(
      USER_TABLE.fullyQualifiedName
    );
    expect(location.pathname).toBe('/test-library');
  });

  test('the switch disables a system definition with a PATCH', async () => {
    const { server } = await mount();

    await expect.element(switchOf(SYSTEM_COLUMN)).toBeChecked();

    await toggle(SYSTEM_COLUMN);

    await expect.element(switchOf(SYSTEM_COLUMN)).not.toBeChecked();
    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/enabled', value: false }],
    ]);
  });

  test('an external definition cannot be toggled and says why', async () => {
    await mount();

    await expect.element(switchOf(EXTERNAL)).toBeDisabled();

    // A disabled control gets no pointer events; the tooltip listens on the
    // wrapper around it.
    const trigger = page
      .getByTestId(`enable-switch-${EXTERNAL.name}`)
      .element().parentElement;
    await userEvent.hover(page.elementLocator(trigger as Element));

    await expect
      .element(page.getByText(/External test definitions are managed outside/))
      .toBeVisible();
  });

  test('an edit keeps the page; a delete goes back to the first page', async () => {
    const onPageTwo = MANY[PAGE_SIZE_BASE];
    const { server } = await mount(PAGE_TWO, { definitions: MANY });

    await userEvent.click(
      page.getByTestId(`edit-test-definition-${onPageTwo.name}`)
    );
    await userEvent.fill(
      page.getByTestId('description').getByRole('textbox'),
      'Edited rule'
    );
    await userEvent.click(page.getByTestId('save-test-definition'));

    await expect.poll(() => server.patches.length).toBe(1);
    await expect.element(page.getByText('Edited rule')).toBeVisible();
    expect(urlParam('currentPage')).toBe('2');
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent(/2\s*of\s*\d+/);

    await userEvent.click(
      page.getByTestId(`delete-test-definition-${onPageTwo.name}`)
    );
    await userEvent.click(
      page.getByTestId('delete-modal').getByTestId('confirm-button')
    );

    await expect
      .poll(() => server.deleted)
      .toEqual([onPageTwo.fullyQualifiedName]);

    await expectFirstPage(server.calls);
  });
});

describe('Test Library permissions', suiteTimeout(120_000), () => {
  const expectRowControls = async (
    definition: TestDefinition,
    { edit, delete: canDelete, toggle }: Record<string, boolean>
  ) => {
    const state = (enabled: boolean) =>
      enabled ? 'toBeEnabled' : 'toBeDisabled';

    await expect
      .element(page.getByTestId(`edit-test-definition-${definition.name}`))
      [state(edit)]();
    await expect
      .element(page.getByTestId(`delete-test-definition-${definition.name}`))
      [state(canDelete)]();
    await expect.element(switchOf(definition))[state(toggle)]();
  };

  test.each<{ persona: Persona; label: string; edit: boolean }>([
    { persona: TEST_DEFINITION_VIEWER, label: 'ViewAll', edit: false },
    { persona: TEST_DEFINITION_EDITOR, label: 'EditAll', edit: true },
  ])(
    'testDefinition $label: no Add, no delete, edit and switch only with EditAll',
    async ({ persona, edit }) => {
      const { server } = await mount('/test-library', { persona });

      await expect.element(switchOf(USER_TABLE)).toBeInTheDocument();
      expect(page.getByTestId('add-test-definition-button').query()).toBeNull();

      await expectRowControls(USER_TABLE, {
        edit,
        delete: false,
        toggle: edit,
      });

      if (edit) {
        await toggle(USER_TABLE);

        await expect.element(switchOf(USER_TABLE)).not.toBeChecked();
        expect(server.patches).toEqual([
          [{ op: 'replace', path: '/enabled', value: false }],
        ]);
      }
    }
  );

  test('admin gets Add, and delete on all but system definitions', async () => {
    await mount();

    await expect
      .element(page.getByTestId('add-test-definition-button'))
      .toBeVisible();

    await expectRowControls(USER_TABLE, {
      edit: true,
      delete: true,
      toggle: true,
    });
    await expectRowControls(SYSTEM_COLUMN, {
      edit: true,
      delete: false,
      toggle: true,
    });
  });
});

describePaginatedList({
  name: 'Test Library',
  route: '/test-library',
  listPath: '/api/v1/dataQuality/testDefinitions',
  items: many(40, (i) => makeTestDefinition(i)),
  itemLabel: (definition) => definition.displayName ?? definition.name,
  rowSelector: '[data-testid="test-definition-table"] tbody tr',
});

describe('Test Library in AI mode', suiteTimeout(120_000), () => {
  test('searches, opens a definition from its name and lists its test cases', async () => {
    const testCase = makeTestCase(1, {
      testDefinition: {
        id: USER_TABLE.id ?? '',
        type: 'testDefinition',
        name: USER_TABLE.name,
        fullyQualifiedName: USER_TABLE.fullyQualifiedName,
      },
    });
    const testCaseCalls = serveTestCases([testCase]);
    servePersona(ADMIN);
    serveObservability();
    const server = serveTestDefinitions(DEFINITIONS);
    await renderAiApp('/observability/test-library', ADMIN.user);

    await expect.element(table(), { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.fill(
      page.getByTestId('test-definition-search'),
      USER_TABLE.fullyQualifiedName ?? ''
    );

    await expect
      .poll(sent(server.calls, 'q'))
      .toBe(USER_TABLE.fullyQualifiedName);
    await expect
      .element(page.getByTestId(SYSTEM_COLUMN.name))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId(USER_TABLE.name));

    const panel = page.getByTestId('test-definition-details-panel');

    await expect
      .element(panel.getByTestId('test-definition-details-name'))
      .toHaveTextContent('Alpha rule');
    await expect
      .element(panel.getByText(testCase.displayName ?? ''))
      .toBeVisible();
    expect(lastCall(testCaseCalls).searchParams.get('testDefinition')).toBe(
      USER_TABLE.fullyQualifiedName
    );
    expect(location.pathname).toBe('/observability/test-library');

    await userEvent.click(panel.getByRole('button', { name: 'Close' }));

    await expect.element(panel).not.toBeInTheDocument();
  });

  test('the Test Platforms filter keeps an All option once it has a value, and All clears it', async () => {
    servePersona(ADMIN);
    serveObservability();
    const server = serveTestDefinitions(DEFINITIONS);
    await renderAiApp('/observability/test-library', ADMIN.user);

    await expect.element(table(), { timeout: scaled(60_000) }).toBeVisible();

    const platforms = page.getByRole('button', { name: 'Test Platforms' });
    const option = (name: string) =>
      page.getByRole('option', { name, exact: true });

    await openPicker(platforms, option('All'));
    await userEvent.click(option(TestPlatform.Deequ));

    await expect.poll(() => urlParam('testPlatforms')).toBe('Deequ');
    await expect.poll(sent(server.calls, 'testPlatform')).toBe('Deequ');
    await expect.element(platforms).toHaveTextContent('Deequ');
    // The closing list stays mounted while it animates out; openPicker would
    // take its options for the reopened list.
    await expect.element(option('All')).not.toBeInTheDocument();

    await openPicker(platforms, option('All'));
    // All is a real option, not the placeholder that vanishes once picked.
    await userEvent.click(option('All'));

    await expect.poll(() => urlParam('testPlatforms')).toBeNull();
    await expect.poll(sent(server.calls, 'testPlatform')).toBeNull();
    await expect.element(platforms).toHaveTextContent('All');
  });
});
