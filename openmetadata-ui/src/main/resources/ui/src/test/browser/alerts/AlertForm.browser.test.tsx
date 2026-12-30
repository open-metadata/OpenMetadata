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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
// Registers the `getByCSS` locator.
import {
  AlertType,
  EventSubscription,
  SubscriptionCategory,
  SubscriptionType,
} from '../../../generated/events/eventSubscription';
import '../entity-matrix/entityMatrix';
import { AlertsServer, makeAlert, serveAlerts } from '../fixtures/alerts';
import { DOMAINS } from '../fixtures/domains';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { renderWithToasts } from '../session';
import { serveNoSettingsSource } from '../settings/platformSettings';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const doc = (kind: string, n: number, fqn: string, displayName = fqn) => ({
  id: `0a8f0c1e-0000-4000-8000-0000000003${String(n).padStart(2, '0')}`,
  name: fqn.split('.').pop() ?? fqn,
  displayName,
  fullyQualifiedName: fqn,
  entityType: kind,
});

const OWNER = doc('user', 1, 'pw_alert_owner', 'PW Alert Owner');
const TEAM = doc('team', 2, 'Organization', 'Organization');
const UPDATER = doc('user', 9, 'pw_alert_updater', 'PW Alert Updater');
const DASHBOARD = doc('dashboard', 10, 'pw_dashboard_svc.pw_sales');
const DOMAIN = DOMAINS[0];
const TABLE = doc('table', 3, 'pw_svc.pw_db.pw_schema.pw_orders');
const OTHER_TABLE = doc('table', 4, 'pw_svc.pw_db.pw_schema.pw_customers');
const PIPELINE = doc('pipeline', 5, 'pw_pipeline_svc.pw_pipeline');
const INGESTION = doc('ingestionPipeline', 6, 'pw_pipeline_svc.pw_ingestion');
const TEST_CASE = doc(
  'testCase',
  7,
  `${TABLE.fullyQualifiedName}.pw_row_count`
);
const TEST_SUITE = doc(
  'testSuite',
  8,
  `${TABLE.fullyQualifiedName}.testSuite`,
  'pw_orders test suite'
);

const serveCorpus = () =>
  serveSearch({
    user: [OWNER, UPDATER],
    team: [TEAM],
    dashboard: [DASHBOARD],
    // An alert on every source searches every index.
    all: [DASHBOARD],
    domain: [DOMAIN],
    table: [TABLE, OTHER_TABLE],
    pipeline: [PIPELINE],
    ingestionPipeline: [INGESTION],
    testCase: [TEST_CASE],
    testSuite: [TEST_SUITE],
  });

const byTestId = (id: string) => page.getByTestId(id);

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
 * Closes `combobox`'s list if picking left it open, by moving focus away as a
 * click elsewhere would. Not Escape: a list that shuts between a check and the
 * key press (a search landing) lets the Escape reach the settings modal, which
 * asks to discard the form. A blur is harmless when the list is already shut.
 */
const closeList = async (combobox: Locator) => {
  (combobox.element() as HTMLElement).blur();

  await expect.element(combobox).not.toHaveAttribute('aria-expanded', 'true');
};

/** A click a re-render made miss: the option detached or never became clickable. */
const isMissedClick = (error: unknown) =>
  error instanceof Error &&
  /timeout|detached|not attached/i.test(error.message);

const chooseSource = async (name: string) => {
  const combobox = byTestId('source-select').getByRole('combobox');
  await userEvent.click(combobox);
  await userEvent.click(byTestId(`${name}-option`));
  await closeList(combobox);
};

/** Types `text` into the search field `testId` and picks `option` from what it finds. */
const searchAndPick = async (testId: string, text: string, option: string) => {
  const field = byTestId(testId);
  const input = field.getByRole('combobox');
  const chip = field
    .getByTestId('autocomplete-selected-item')
    .getByText(option, { exact: true });
  await userEvent.fill(input, text);

  // The field's debounced search re-renders the list when it lands, and a click
  // inside that re-render is lost. The chip confirms the pick; only a pick that
  // did not stick is made again (onItemInserted ignores a repeat).
  await expect
    .poll(
      async () => {
        const listbox = input.element().getAttribute('aria-controls');
        if (!chip.query() && listbox) {
          await userEvent
            .click(
              page
                .getByCSS(`[id="${listbox}"]`)
                .getByRole('option', { name: option, exact: true }),
              { timeout: scaled(2_000) }
            )
            .catch((error: unknown) => {
              if (!isMissedClick(error)) {
                throw error;
              }
            });
        }

        return chip.query() !== null;
      },
      { timeout: scaled(10_000), interval: 300 }
    )
    .toBe(true);

  await closeList(input);
};

interface RuleChoice {
  /** The option the rule select lists. */
  label: string;
  /** The search fields the rule shows, in order, with what to type and pick in each. */
  values?: { field: string; text: string; option: string }[];
  exclude?: boolean;
}

const addRule = async (
  kind: 'filter' | 'trigger',
  index: number,
  { label, values = [], exclude }: RuleChoice
) => {
  await userEvent.click(
    byTestId(kind === 'filter' ? 'add-filters' : 'add-trigger')
  );
  await pick(byTestId(`${kind}-select-${index}`).getByRole('button'), label);
  for (const { field, text, option } of values) {
    await searchAndPick(field, text, option);
  }
  if (exclude) {
    await userEvent.click(
      byTestId(`${kind}-${index}`).getByTestId(`${kind}-switch-${index}`)
    );
  }
};

interface DestinationChoice {
  category: string;
  /** Internal destinations: how to send. */
  type?: string;
  /** External destinations: where to send. */
  endpoint?: string;
  /** Teams and Users destinations: who, by the name the picker lists. */
  recipient?: string;
}

const addDestination = async (
  index: number,
  { category, type, endpoint, recipient }: DestinationChoice
) => {
  await userEvent.click(byTestId('add-destination-button'));
  await pick(
    byTestId(`destination-category-select-${index}`).getByRole('combobox'),
    category
  );
  if (recipient) {
    await userEvent.click(byTestId(`team-user-select-trigger-${index}`));
    await userEvent.fill(
      byTestId(`team-user-select-dropdown-${index}`).getByTestId(
        'search-input-field'
      ),
      recipient
    );
    await userEvent.click(byTestId(`${recipient}-option-label`));
    await userEvent.keyboard('{Escape}');
  }
  if (type) {
    await pick(
      byTestId(`destination-type-select-${index}`).getByRole('button'),
      type
    );
  }
  if (endpoint && category === 'Email') {
    await userEvent.fill(byTestId(`email-input-field-${index}`), endpoint);
    await userEvent.keyboard('{Enter}');
  } else if (endpoint) {
    await userEvent.fill(byTestId(`endpoint-input-field-${index}`), endpoint);
  }
};

const fillBasics = async (displayName: string, description: string) => {
  await expect
    .element(byTestId('displayName'), { timeout: scaled(60_000) })
    .toBeVisible();

  await userEvent.fill(byTestId('displayName'), displayName);
  await userEvent.click(
    page.getByCSS('.om-block-editor[contenteditable="true"]')
  );
  await userEvent.keyboard(description);
};

/**
 * The text box of a destination field by its wrapper test id. The classic form
 * puts `-input-field-` on the box itself; the AI form only tests the wrapper.
 */
type DestinationInput = (wrapperTestId: string) => Locator;

const CLASSIC_INPUT: DestinationInput = (id) =>
  byTestId(id.replace('-input-', '-input-field-'));
const AI_INPUT: DestinationInput = (id) => byTestId(id).getByRole('textbox');

/**
 * Adds an internal and two external destinations: Test stays disabled for the
 * internal one, then sends only the external ones with their advanced settings
 * and shows each status. Nothing is saved.
 */
const expectOnlyExternalDestinationsTested = async (
  server: AlertsServer,
  input: DestinationInput
) => {
  await addDestination(0, { category: 'Owners', type: 'G Chat' });
  const testButton = byTestId('test-destination-button');

  await expect.element(testButton).toBeDisabled();

  await pick(
    byTestId('destination-category-select-0').getByRole('combobox'),
    'G Chat'
  );
  await userEvent.fill(
    input('endpoint-input-0'),
    'https://gchat.example.com/hook'
  );
  await addDestination(1, { category: 'Slack' });
  await userEvent.fill(
    input('endpoint-input-1'),
    'https://slack.example.com/hook'
  );
  const advanced = byTestId('destination-1').getByRole('button', {
    name: 'Advanced Configuration',
    exact: true,
  });

  // The classic form opens it collapsed; the AI form may already show it.
  await expect.element(advanced).toBeVisible();

  if (advanced.element().getAttribute('aria-expanded') !== 'true') {
    await userEvent.click(advanced);
  }
  await userEvent.click(byTestId('add-header-button-1'));
  await userEvent.fill(input('header-key-input-1-0'), 'header1');
  await userEvent.fill(input('header-value-input-1-0'), 'value1');
  await userEvent.click(byTestId('add-query-param-button-1'));
  await userEvent.fill(input('query-param-key-input-1-0'), 'param1');
  await userEvent.fill(input('query-param-value-input-1-0'), 'value1');
  // A row left empty is not tested.
  await userEvent.click(byTestId('add-destination-button'));

  await expect.element(testButton).toBeEnabled();

  await userEvent.click(testButton);

  await expect.poll(() => server.destinationTests).toHaveLength(1);
  expect(server.destinationTests[0].destinations).toEqual([
    expect.objectContaining({
      type: 'GChat',
      config: expect.objectContaining({
        endpoint: 'https://gchat.example.com/hook',
      }),
    }),
    expect.objectContaining({
      type: 'Slack',
      config: expect.objectContaining({
        endpoint: 'https://slack.example.com/hook',
        headers: { header1: 'value1' },
        queryParams: { param1: 'value1' },
      }),
    }),
  ]);

  for (const index of [0, 1]) {
    await expect
      .element(
        byTestId(`destination-${index}`)
          .getByRole('alert')
          .getByText('Status: 200 Success OK', { exact: true })
      )
      .toBeVisible();
  }

  expect(server.created).toEqual([]);
};

/** Saves the form; the real router then opens the saved alert's configuration. */
const saveAndOpenDetails = async (server: AlertsServer, path: string) => {
  const saved = server.created.length + server.patches.length;
  await userEvent.click(byTestId('save-button'));

  await expect
    .poll(() => server.created.length + server.patches.length)
    .toBe(saved + 1);
  await expect
    .element(byTestId('alert-details-container'), { timeout: scaled(30_000) })
    .toBeVisible();
  expect(currentUrl()).toMatch(new RegExp(`^${path}/[^/]+/configuration$`));
};

/** The include switch of each filter or trigger row on the details page, in order. */
const expectEffects = async (
  kind: 'filter' | 'trigger',
  effects: boolean[]
) => {
  for (const [index, included] of effects.entries()) {
    const toggle = byTestId(`${kind}-switch-${index}`).getByRole('switch');

    await expect.element(toggle).toBeDisabled();

    if (included) {
      await expect.element(toggle).toBeChecked();
    } else {
      await expect.element(toggle).not.toBeChecked();
    }
  }
};

const OWNER_FILTER: RuleChoice = {
  label: 'Owner Name',
  values: [
    { field: 'owner-name-select', text: 'PW Alert', option: OWNER.displayName },
  ],
};

const DOMAIN_FILTER: RuleChoice = {
  label: 'Domain',
  values: [
    {
      field: 'domain-select',
      text: DOMAIN.name,
      option: DOMAIN.displayName ?? DOMAIN.name,
    },
  ],
};

const fqnFilter = (label: string, fqn: string, exclude = false) => ({
  label,
  exclude,
  values: [{ field: 'fqn-list-select', text: fqn, option: fqn }],
});

// The container alert the first test creates, as the server stores it.
const CONTAINER_ALERT = makeAlert(1, {
  name: 'pw_container_alert',
  displayName: 'PW container alert',
  description: 'Container alert',
  filteringRules: { resources: ['container'], rules: [], actions: [] },
  input: {
    filters: [
      {
        name: 'filterByOwner',
        effect: 'include' as never,
        arguments: [
          { name: 'ownerNameList', input: [OWNER.fullyQualifiedName] },
        ],
      },
    ],
    actions: [
      { name: 'GetContainerSchemaChanges', effect: 'include' as never },
    ],
  },
  destinations: [
    {
      category: SubscriptionCategory.Admins,
      type: SubscriptionType.Email,
      config: { sendToAdmins: true } as never,
      timeout: 26,
      readTimeout: 26,
    },
  ],
});

describe('Observability alert form', suiteTimeout(150_000), () => {
  test('creates a container alert and opens its configuration', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/observability/alerts/add');

    await fillBasics('pw-container-alert', 'Container alert');
    await chooseSource('container');
    await addRule('filter', 0, OWNER_FILTER);
    await addRule('trigger', 0, { label: 'Get Schema Changes' });
    await userEvent.fill(byTestId('connection-timeout-input'), '26');
    await userEvent.fill(byTestId('read-timeout-input'), '26');
    await addDestination(0, { category: 'Admins', type: 'Email' });
    await saveAndOpenDetails(server, '/observability/alert');

    expect(server.created).toEqual([
      expect.objectContaining({
        alertType: 'Observability',
        displayName: 'pw-container-alert',
        description: '<p>Container alert</p>',
        resources: ['container'],
        input: {
          filters: [
            {
              name: 'filterByOwner',
              effect: 'include',
              arguments: [
                { name: 'ownerNameList', input: [OWNER.fullyQualifiedName] },
              ],
            },
          ],
          actions: [{ name: 'GetContainerSchemaChanges', effect: 'include' }],
        },
        destinations: [
          expect.objectContaining({
            category: 'Admins',
            type: 'Email',
            timeout: 26,
            readTimeout: 26,
          }),
        ],
      }),
    ]);
    await expect
      .element(byTestId('entity-header-display-name'))
      .toHaveTextContent('pw-container-alert');
    await expect
      .element(byTestId('alert-description'))
      .toHaveTextContent('Container alert');
    await expect
      .element(byTestId('source-select'))
      .toHaveTextContent('Container');
    await expect
      .element(byTestId('filter-select-0').getByRole('button'))
      .toHaveTextContent('Owner Name');

    await expectEffects('filter', [true]);

    await expect
      .element(byTestId('trigger-select-0').getByRole('button'))
      .toHaveTextContent('Get Schema Changes');
    await expect.element(byTestId('connection-timeout-input')).toHaveValue(26);
    await expect.element(byTestId('read-timeout-input')).toHaveValue(26);
    await expect.element(byTestId('destination-0')).toBeVisible();
  });

  test('the diagnostic info help icon takes a visible focus ring and shows its tooltip', async () => {
    serveAlerts([CONTAINER_ALERT]);
    serveCorpus();
    await renderWithToasts(
      `/observability/alert/${CONTAINER_ALERT.fullyQualifiedName}/configuration`
    );
    const tab = page.getByRole('tab', { name: /diagnostic info/i });
    await userEvent.click(tab, { timeout: scaled(30_000) });
    const help = page.getByRole('button', {
      name: /whether the alert is enabled/i,
    });

    await expect.element(help).toBeVisible();

    // The Status row comes first, so its help icon is the first stop after the tab.
    tab.element().focus();
    await userEvent.keyboard('{Tab}');

    await expect.element(help).toHaveFocus();
    await expect
      .poll(() => {
        const style = getComputedStyle(help.element());

        return (
          help.element().matches(':focus-visible') &&
          Number.parseFloat(style.outlineWidth) >= 2 &&
          style.outlineStyle !== 'none' &&
          !/rgba\([^)]*,\s*0\)|transparent/.test(style.outlineColor)
        );
      })
      .toBe(true);
    await expect
      .element(
        page.getByRole('tooltip', { name: /whether the alert is enabled/i })
      )
      .toBeVisible();
  });

  test('editing a container alert into a pipeline alert patches its source, filters, trigger and destinations', async () => {
    const server = serveAlerts([CONTAINER_ALERT]);
    serveCorpus();
    await renderWithToasts(
      `/observability/alert/${CONTAINER_ALERT.fullyQualifiedName}/configuration`
    );
    await userEvent.click(byTestId('edit-button'), { timeout: scaled(30_000) });

    await expect
      .element(byTestId('displayName'), { timeout: scaled(30_000) })
      .toHaveValue(CONTAINER_ALERT.displayName);

    await userEvent.click(
      page.getByCSS('.om-block-editor[contenteditable="true"]')
    );
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}Updated alert');
    await userEvent.click(byTestId('source-select').getByRole('button'));
    await chooseSource('pipeline');

    // The rules belong to the source they were chosen for.
    await expect.element(byTestId('filter-select-0')).not.toBeInTheDocument();

    await addRule('filter', 0, OWNER_FILTER);
    await addRule(
      'filter',
      1,
      fqnFilter('Pipeline Name', PIPELINE.fullyQualifiedName, true)
    );
    await addRule('filter', 2, DOMAIN_FILTER);
    await addRule('trigger', 0, {
      label: 'Get Pipeline Status Updates',
      values: [
        { field: 'pipeline-status-select', text: 'Succ', option: 'Successful' },
      ],
      exclude: true,
    });
    await addDestination(0, { category: 'Owners', type: 'G Chat' });
    await addDestination(1, {
      category: 'Teams',
      type: 'Slack',
      recipient: TEAM.displayName,
    });
    await saveAndOpenDetails(server, '/observability/alert');

    const [saved] = server.alerts;

    expect(saved.description).toBe('<p>Updated alert</p>');
    expect(saved.filteringRules?.resources).toEqual(['pipeline']);
    expect(saved.input).toEqual({
      filters: [
        {
          name: 'filterByOwner',
          effect: 'include',
          arguments: [
            { name: 'ownerNameList', input: [OWNER.fullyQualifiedName] },
          ],
        },
        {
          name: 'filterByFqn',
          effect: 'exclude',
          arguments: [
            { name: 'fqnList', input: [PIPELINE.fullyQualifiedName] },
          ],
        },
        {
          name: 'filterByDomain',
          effect: 'include',
          arguments: [
            { name: 'domainList', input: [DOMAIN.fullyQualifiedName] },
          ],
        },
      ],
      actions: [
        {
          name: 'GetPipelineStatusUpdates',
          effect: 'exclude',
          arguments: [{ name: 'pipelineStateList', input: ['Successful'] }],
        },
      ],
    });
    expect(saved.destinations).toEqual([
      expect.objectContaining({ category: 'Owners', type: 'GChat' }),
      expect.objectContaining({
        category: 'Teams',
        type: 'Slack',
        config: expect.objectContaining({ receivers: [TEAM.name] }),
      }),
    ]);
    await expect
      .element(byTestId('source-select'))
      .toHaveTextContent('Pipeline');

    await expectEffects('filter', [true, false, true]);
    await expectEffects('trigger', [false]);

    await expect.element(byTestId('destination-1')).toBeVisible();
  });

  test('switching an alert off from its form makes it read-only and saves enabled false, and back on', async () => {
    const server = serveAlerts([CONTAINER_ALERT]);
    serveCorpus();
    const edit = `/observability/alerts/edit/${CONTAINER_ALERT.fullyQualifiedName}`;
    const enabled = page.getByRole('switch', { name: 'Enabled' });
    const description = byTestId('alert-enabled-description');
    await renderWithToasts(edit);

    await expect.element(enabled, { timeout: scaled(30_000) }).toBeChecked();
    await expect.element(byTestId('displayName')).toBeEnabled();
    await expect.element(description).toHaveTextContent('sends notifications');

    await userEvent.click(byTestId('alert-enabled-switch'));

    await expect.element(enabled).not.toBeChecked();
    await expect.element(byTestId('displayName')).toBeDisabled();
    await expect.element(description).toHaveTextContent('It sends nothing');
    await expect.element(byTestId('save-button')).toBeEnabled();

    await saveAndOpenDetails(server, '/observability/alert');

    expect(server.patches.at(-1)).toContainEqual(
      expect.objectContaining({ path: '/enabled', value: false })
    );

    await userEvent.click(byTestId('edit-button'));

    await expect
      .element(enabled, { timeout: scaled(30_000) })
      .not.toBeChecked();
    await expect.element(byTestId('displayName')).toBeDisabled();

    await userEvent.click(byTestId('alert-enabled-switch'));

    await expect.element(enabled).toBeChecked();
    await expect.element(byTestId('displayName')).toBeEnabled();
    await expect.element(description).toHaveTextContent('sends notifications');

    await saveAndOpenDetails(server, '/observability/alert');

    expect(server.patches.at(-1)).toContainEqual(
      expect.objectContaining({ path: '/enabled', value: true })
    );
    expect(server.alerts[0].enabled).toBe(true);
  });

  test('deleting an alert from the list removes it', async () => {
    const server = serveAlerts([CONTAINER_ALERT]);
    await renderWithToasts('/observability/alerts');

    await userEvent.click(byTestId(`alert-delete-${CONTAINER_ALERT.name}`), {
      timeout: scaled(30_000),
    });
    await userEvent.click(byTestId('confirm-button'));

    await expect
      .element(
        page.getByText(`"${CONTAINER_ALERT.displayName}" deleted successfully!`)
      )
      .toBeVisible();
    expect(server.deleted).toEqual([CONTAINER_ALERT.id]);
    await expect
      .element(byTestId(`alert-delete-${CONTAINER_ALERT.name}`))
      .not.toBeInTheDocument();
  });

  test.each([
    {
      source: 'table',
      label: 'Table',
      filters: [
        fqnFilter('Table Name', TABLE.fullyQualifiedName, true),
        DOMAIN_FILTER,
        { ...OWNER_FILTER, exclude: true },
      ],
      triggers: [
        { label: 'Get Schema Changes', exclude: true },
        { label: 'Get Table Metrics Updates' },
      ],
      destinations: [
        { category: 'Owners', type: 'Email' },
        { category: 'Webhook', endpoint: 'https://webhook.com' },
      ],
      saved: {
        filters: [
          ['filterByFqn', 'exclude', [TABLE.fullyQualifiedName]],
          ['filterByDomain', 'include', [DOMAIN.fullyQualifiedName]],
          ['filterByOwner', 'exclude', [OWNER.fullyQualifiedName]],
        ],
        actions: [
          ['GetTableSchemaChanges', 'exclude', []],
          ['GetTableMetricsUpdates', 'include', []],
        ],
        destinations: [
          ['Owners', 'Email'],
          ['External', 'Webhook'],
        ],
      },
    },
    {
      source: 'ingestionPipeline',
      label: 'Ingestion Pipeline',
      filters: [
        fqnFilter('Ingestion Pipeline Name', INGESTION.fullyQualifiedName),
        DOMAIN_FILTER,
        { ...OWNER_FILTER, exclude: true },
      ],
      triggers: [
        {
          label: 'Get Ingestion Pipeline Status Updates',
          values: [
            { field: 'pipeline-status-select', text: 'Que', option: 'Queued' },
          ],
        },
      ],
      destinations: [
        { category: 'Owners', type: 'Email' },
        { category: 'Email', endpoint: 'test@example.com' },
      ],
      saved: {
        filters: [
          ['filterByFqn', 'include', [INGESTION.fullyQualifiedName]],
          ['filterByDomain', 'include', [DOMAIN.fullyQualifiedName]],
          ['filterByOwner', 'exclude', [OWNER.fullyQualifiedName]],
        ],
        actions: [['GetIngestionPipelineStatusUpdates', 'include', ['queued']]],
        destinations: [
          ['Owners', 'Email'],
          ['External', 'Email'],
        ],
      },
    },
    {
      source: 'testCase',
      label: 'Test case',
      filters: [
        fqnFilter('Test Case Name', TEST_CASE.fullyQualifiedName, true),
        DOMAIN_FILTER,
        { ...OWNER_FILTER, exclude: true },
        {
          label: 'Table Name A Test Case Belongs To',
          values: [
            {
              field: 'table-name-select',
              text: OTHER_TABLE.name,
              option: OTHER_TABLE.fullyQualifiedName,
            },
          ],
        },
      ],
      triggers: [
        {
          label: 'Get Test Case Status Updates',
          values: [
            { field: 'test-result-select', text: 'Succ', option: 'Success' },
          ],
        },
        {
          label: 'Get Test Case Status Updates belonging to a Test Suite',
          values: [
            { field: 'test-status-select', text: 'Fail', option: 'Failed' },
            // Suites are listed by name and searched by FQN.
            {
              field: 'test-suite-select',
              text: TEST_SUITE.fullyQualifiedName,
              option: TEST_SUITE.displayName,
            },
          ],
        },
      ],
      destinations: [
        { category: 'Users', type: 'Email', recipient: OWNER.displayName },
        { category: 'Webhook', endpoint: 'https://webhook.com' },
      ],
      saved: {
        filters: [
          ['filterByFqn', 'exclude', [TEST_CASE.fullyQualifiedName]],
          ['filterByDomain', 'include', [DOMAIN.fullyQualifiedName]],
          ['filterByOwner', 'exclude', [OWNER.fullyQualifiedName]],
          [
            'filterByTableNameTestCaseBelongsTo',
            'include',
            [OTHER_TABLE.fullyQualifiedName],
          ],
        ],
        actions: [
          ['GetTestCaseStatusUpdates', 'include', ['Success']],
          [
            'GetTestCaseStatusUpdatesUnderSuite',
            'include',
            ['Failed', TEST_SUITE.fullyQualifiedName],
          ],
        ],
        destinations: [
          ['Users', 'Email'],
          ['External', 'Webhook'],
        ],
      },
    },
    {
      source: 'testSuite',
      label: 'Test Suite',
      filters: [
        fqnFilter('Test Suite Name', TEST_SUITE.fullyQualifiedName, true),
        DOMAIN_FILTER,
        OWNER_FILTER,
      ],
      triggers: [
        {
          label: 'Get Test Suite Status Updates',
          values: [
            { field: 'test-result-select', text: 'Fail', option: 'Failed' },
          ],
        },
      ],
      destinations: [{ category: 'Slack', endpoint: 'https://slack.com' }],
      saved: {
        filters: [
          ['filterByFqn', 'exclude', [TEST_SUITE.fullyQualifiedName]],
          ['filterByDomain', 'include', [DOMAIN.fullyQualifiedName]],
          ['filterByOwner', 'include', [OWNER.fullyQualifiedName]],
        ],
        actions: [['GetTestSuiteStatusUpdates', 'include', ['Failed']]],
        destinations: [['External', 'Slack']],
      },
    },
  ])(
    'a $label alert saves its filters, triggers and destinations and shows them',
    async ({ source, label, filters, triggers, destinations, saved }) => {
      const server = serveAlerts();
      serveCorpus();
      await renderWithToasts('/observability/alerts/add');

      await fillBasics(`pw-${source}-alert`, `${label} alert`);
      await chooseSource(source);
      for (const [index, filter] of filters.entries()) {
        await addRule('filter', index, filter);
      }
      for (const [index, trigger] of triggers.entries()) {
        await addRule('trigger', index, trigger);
      }
      for (const [index, destination] of destinations.entries()) {
        await addDestination(index, destination);
      }
      await saveAndOpenDetails(server, '/observability/alert');

      const [created] = server.created;
      const rulesOf = (
        rules: NonNullable<typeof created.input>['filters'] = []
      ) =>
        rules.map(({ name, effect, arguments: args = [] }) => [
          name,
          effect,
          args.flatMap(({ input = [] }) => input),
        ]);

      expect(created.resources).toEqual([source]);
      expect(rulesOf(created.input?.filters)).toEqual(saved.filters);
      expect(rulesOf(created.input?.actions)).toEqual(saved.actions);
      expect(
        created.destinations?.map(({ category, type }) => [category, type])
      ).toEqual(saved.destinations);

      await expect.element(byTestId('source-select')).toHaveTextContent(label);

      await expectEffects(
        'filter',
        saved.filters.map(([, effect]) => effect === 'include')
      );
      await expectEffects(
        'trigger',
        saved.actions.map(([, effect]) => effect === 'include')
      );
      for (const index of destinations.keys()) {
        await expect.element(byTestId(`destination-${index}`)).toBeVisible();
      }
    }
  );
});

const NOTIFICATION_DETAILS = '/settings/notifications/alerts';

/** Notification alerts as the server stores them. */
const notificationAlert = (
  i: number,
  resources: string[],
  overrides: Parameters<typeof makeAlert>[1] = {}
) =>
  makeAlert(i, {
    name: `pw_notification_${i}`,
    displayName: `PW notification ${i}`,
    description: 'Notification alert',
    alertType: AlertType.Notification,
    filteringRules: { resources, rules: [], actions: [] },
    destinations: [
      {
        category: SubscriptionCategory.Admins,
        type: SubscriptionType.Email,
        config: { sendToAdmins: true } as never,
        timeout: 10,
        readTimeout: 12,
      },
    ],
    ...overrides,
  });

const editNotification = async (fqn: string) => {
  await renderWithToasts(`/settings/notifications/edit-notification/${fqn}`);

  await expect
    .element(byTestId('displayName'), { timeout: scaled(60_000) })
    .not.toHaveValue('');
};

const replaceDescription = async (text: string) => {
  await userEvent.click(
    page.getByCSS('.om-block-editor[contenteditable="true"]')
  );
  await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
  if (text) {
    await userEvent.keyboard(text);
  }
};

/** The filters the Playwright helper addMultipleFilters adds, in order. */
const SIX_FILTERS: RuleChoice[] = [
  {
    label: 'Owner',
    values: [
      {
        field: 'owner-name-select',
        text: 'PW Alert',
        option: OWNER.displayName,
      },
    ],
  },
  fqnFilter('Entity FQN', DASHBOARD.fullyQualifiedName, true),
  {
    label: 'Event Type',
    values: [
      {
        field: 'event-type-select',
        text: 'entityCreated',
        option: 'Entity Created',
      },
    ],
  },
  {
    label: 'Updater Name',
    exclude: true,
    values: [
      {
        field: 'user-name-select',
        text: UPDATER.displayName,
        option: UPDATER.displayName,
      },
    ],
  },
  DOMAIN_FILTER,
  { label: 'General Metadata Events' },
];

const SIX_FILTERS_SAVED = [
  ['filterByOwnerName', 'include', [OWNER.fullyQualifiedName]],
  ['filterByFqn', 'exclude', [DASHBOARD.fullyQualifiedName]],
  ['filterByEventType', 'include', ['entityCreated']],
  ['filterByUpdaterName', 'exclude', [UPDATER.fullyQualifiedName]],
  ['filterByDomain', 'include', [DOMAIN.fullyQualifiedName]],
  ['filterByGeneralMetadataEvents', 'include', []],
];

type Rules = NonNullable<EventSubscription['input']>['filters'];

const rulesOf = (rules: Rules = []) =>
  rules.map(({ name, effect, arguments: args = [] }) => [
    name,
    effect,
    args.flatMap(({ input = [] }) => input),
  ]);

const destinationsOf = (alert: Pick<EventSubscription, 'destinations'>) =>
  alert.destinations.map(({ category, type }) => [category, type]);

describe('Notification alert form', suiteTimeout(180_000), () => {
  test('a single-filter alert on all sources is created and shown', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/settings/notifications/add-notification');

    await fillBasics('pw-single-filter', 'Single filter alert');
    await chooseSource('all');
    await addRule('filter', 0, SIX_FILTERS[0]);
    await addDestination(0, { category: 'Admins', type: 'Email' });
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [created] = server.created;

    expect(created.alertType).toBe('Notification');
    expect(created.resources).toEqual(['all']);
    expect(rulesOf(created.input?.filters)).toEqual([SIX_FILTERS_SAVED[0]]);
    expect(destinationsOf(created as EventSubscription)).toEqual([
      ['Admins', 'Email'],
    ]);
    await expect
      .element(byTestId('entity-header-display-name'))
      .toHaveTextContent('pw-single-filter');
    await expect.element(byTestId('source-select')).toHaveTextContent('All');

    await expectEffects('filter', [true]);

    await expect.element(byTestId('destination-0')).toBeVisible();
  });

  test('editing it onto dashboards resets its filters and saves six filters and three internal destinations', async () => {
    const alert = notificationAlert(1, ['all'], {
      input: {
        filters: [
          {
            name: 'filterByOwnerName',
            effect: 'include' as never,
            arguments: [
              { name: 'ownerNameList', input: [OWNER.fullyQualifiedName] },
            ],
          },
        ],
        actions: [],
      },
    });
    const server = serveAlerts([alert]);
    serveCorpus();
    await editNotification(alert.fullyQualifiedName ?? '');

    await expect.element(byTestId('filter-select-0')).toBeVisible();

    await replaceDescription('Updated alert');
    await userEvent.click(byTestId('source-select').getByRole('button'));
    await chooseSource('dashboard');

    // The rules belong to the source they were chosen for.
    await expect.element(byTestId('filter-select-0')).not.toBeInTheDocument();

    for (const [index, filter] of SIX_FILTERS.entries()) {
      await addRule('filter', index, filter);
    }
    await userEvent.fill(byTestId('connection-timeout-input'), '26');
    await userEvent.fill(byTestId('read-timeout-input'), '26');
    await addDestination(0, { category: 'Owners', type: 'G Chat' });
    await addDestination(1, {
      category: 'Teams',
      type: 'Slack',
      recipient: TEAM.displayName,
    });
    await addDestination(2, {
      category: 'Users',
      type: 'Email',
      recipient: OWNER.displayName,
    });
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [saved] = server.alerts;

    expect(saved.description).toBe('<p>Updated alert</p>');
    expect(saved.filteringRules?.resources).toEqual(['dashboard']);
    expect(rulesOf(saved.input?.filters)).toEqual(SIX_FILTERS_SAVED);
    expect(destinationsOf(saved)).toEqual([
      ['Owners', 'GChat'],
      ['Teams', 'Slack'],
      ['Users', 'Email'],
    ]);
    expect(saved.destinations.map(({ timeout }) => timeout)).toEqual([
      26, 26, 26,
    ]);
    await expect
      .element(byTestId('source-select'))
      .toHaveTextContent('Dashboard');

    await expectEffects('filter', [true, false, true, false, true, true]);

    await expect.element(byTestId('connection-timeout-input')).toHaveValue(26);
    await expect.element(byTestId('destination-2')).toBeVisible();
  });

  test('six filters and six destinations are saved, then removed down to one destination', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/settings/notifications/add-notification');

    await fillBasics('pw-multiple-filters', 'Multiple filters alert');
    await chooseSource('all');
    for (const [index, filter] of SIX_FILTERS.entries()) {
      await addRule('filter', index, filter);
    }
    const destinations: DestinationChoice[] = [
      { category: 'Followers', type: 'Email' },
      { category: 'Email', endpoint: 'test@example.com' },
      { category: 'G Chat', endpoint: 'https://gchat.com' },
      { category: 'Webhook', endpoint: 'https://webhook.com' },
      { category: 'Ms Teams', endpoint: 'https://msteams.com' },
      { category: 'Slack', endpoint: 'https://slack.com' },
    ];
    for (const [index, destination] of destinations.entries()) {
      await addDestination(index, destination);
    }
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [created] = server.created;

    expect(rulesOf(created.input?.filters)).toEqual(SIX_FILTERS_SAVED);
    expect(destinationsOf(created as EventSubscription)).toEqual([
      ['Followers', 'Email'],
      ['External', 'Email'],
      ['External', 'GChat'],
      ['External', 'Webhook'],
      ['External', 'MsTeams'],
      ['External', 'Slack'],
    ]);

    await userEvent.click(byTestId('edit-button'));

    await expect
      .element(byTestId('filter-5'), { timeout: scaled(30_000) })
      .toBeVisible();

    await replaceDescription('');
    for (let index = 5; index >= 0; index--) {
      await userEvent.click(byTestId(`remove-filter-${index}`));

      await expect.element(byTestId(`filter-${index}`)).not.toBeInTheDocument();
    }
    for (let index = 5; index > 0; index--) {
      await userEvent.click(byTestId(`remove-destination-${index}`));

      await expect
        .element(byTestId(`destination-${index}`))
        .not.toBeInTheDocument();
    }
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [saved] = server.alerts;

    expect(saved.description ?? '').toBe('');
    expect(rulesOf(saved.input?.filters)).toEqual([]);
    expect(destinationsOf(saved)).toEqual([['Followers', 'Email']]);
    await expect.element(byTestId('filter-0')).not.toBeInTheDocument();
    await expect.element(byTestId('destination-0')).toBeVisible();
    await expect.element(byTestId('destination-1')).not.toBeInTheDocument();
  });

  test('a task alert is saved with the asset its tasks are about, its mentions and assignees', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/settings/notifications/add-notification');

    await fillBasics('pw-task-alert', 'Task alert');
    await chooseSource('task');
    await addRule(
      'filter',
      0,
      fqnFilter('Entity FQN', DASHBOARD.fullyQualifiedName)
    );
    await addDestination(0, { category: 'Mentions', type: 'Email' });
    await addDestination(1, { category: 'Assignees', type: 'Email' });
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [created] = server.created;

    expect(created.resources).toEqual(['task']);
    expect(rulesOf(created.input?.filters)).toEqual([
      ['filterByFqn', 'include', [DASHBOARD.fullyQualifiedName]],
    ]);
    expect(destinationsOf(created as EventSubscription)).toEqual([
      ['Mentions', 'Email'],
      ['Assignees', 'Email'],
    ]);
    await expect.element(byTestId('source-select')).toHaveTextContent('Task');
  });

  test('a conversation alert gains a mentioned-users exclusion and a Slack destination', async () => {
    const alert = notificationAlert(2, ['conversation'], {
      destinations: [
        {
          category: SubscriptionCategory.Owners,
          type: SubscriptionType.Email,
          config: {} as never,
          timeout: 10,
          readTimeout: 12,
        },
      ],
    });
    const server = serveAlerts([alert]);
    serveCorpus();
    await editNotification(alert.fullyQualifiedName ?? '');

    await addRule('filter', 0, {
      label: 'Mentioned Users',
      exclude: true,
      values: [
        {
          field: 'user-name-select',
          text: OWNER.displayName,
          option: OWNER.displayName,
        },
      ],
    });
    await addDestination(1, { category: 'Mentions', type: 'Slack' });
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    const [saved] = server.alerts;

    expect(rulesOf(saved.input?.filters)).toEqual([
      ['filterByMentionedName', 'exclude', [OWNER.fullyQualifiedName]],
    ]);
    expect(destinationsOf(saved)).toEqual([
      ['Owners', 'Email'],
      ['Mentions', 'Slack'],
    ]);

    await expectEffects('filter', [false]);

    await expect.element(byTestId('destination-1')).toBeVisible();
  });

  test('the AI shell settings create the same single-filter alert', async () => {
    serveNoSettingsSource();
    const server = serveAlerts();
    serveCorpus();
    await renderSettings('notification/alerts/add');

    await userEvent.fill(
      byTestId('alert-name-input').getByRole('textbox'),
      'pw-single-filter'
    );
    await chooseSource('all');
    await userEvent.click(byTestId('add-filters'));
    await pick(byTestId('filters-select-0').getByRole('button'), 'Owner');
    await searchAndPick(
      'ownerNameList-autocomplete',
      'PW Alert',
      OWNER.displayName
    );
    await userEvent.click(byTestId('add-destination-button'));
    await pick(
      byTestId('destination-category-select-0').getByRole('combobox'),
      'Admins'
    );
    await pick(
      byTestId('destination-type-select-0').getByRole('button'),
      'Email'
    );
    await userEvent.click(byTestId('save-btn'));

    await expect.poll(() => server.created).toHaveLength(1);

    const [created] = server.created;

    expect(created.alertType).toBe('Notification');
    expect(created.displayName).toBe('pw-single-filter');
    expect(created.resources).toEqual(['all']);
    expect(rulesOf(created.input?.filters)).toEqual([SIX_FILTERS_SAVED[0]]);
    expect(destinationsOf(created as EventSubscription)).toEqual([
      ['Admins', 'Email'],
    ]);
  });

  test('testing destinations is for external ones, sends their advanced settings and shows each status', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/settings/notifications/add-notification');

    await fillBasics('pw-destinations', 'Destinations alert');
    await chooseSource('all');
    await expectOnlyExternalDestinationsTested(server, CLASSIC_INPUT);
  });

  test('the AI shell settings test only external destinations the same way', async () => {
    serveNoSettingsSource();
    const server = serveAlerts();
    serveCorpus();
    await renderSettings('notification/alerts/add');

    await userEvent.fill(
      byTestId('alert-name-input').getByRole('textbox'),
      'pw-destinations'
    );
    await chooseSource('all');
    await expectOnlyExternalDestinationsTested(server, AI_INPUT);
  });

  test('a saved recipient the sources no longer reach still shows and is kept on save', async () => {
    // The server no longer offers Followers for tasks; the stored alert still sends to them.
    const alert = notificationAlert(3, ['task'], {
      destinations: [
        {
          category: SubscriptionCategory.Followers,
          type: SubscriptionType.Email,
          config: {} as never,
          timeout: 10,
          readTimeout: 12,
        },
      ],
    });
    const server = serveAlerts([alert]);
    serveCorpus();
    const category = byTestId('destination-category-select-0').getByRole(
      'combobox'
    );
    await renderWithToasts(
      `${NOTIFICATION_DETAILS}/${alert.fullyQualifiedName}/configuration`
    );

    await expect
      .element(category, { timeout: scaled(30_000) })
      .toHaveValue('Followers');

    await userEvent.click(byTestId('edit-button'));

    await expect
      .element(byTestId('displayName'), { timeout: scaled(30_000) })
      .toHaveValue(alert.displayName);
    await expect.element(category).toHaveValue('Followers');

    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    expect(server.patches).toHaveLength(1);
    expect(server.alerts[0].destinations[0].category).toBe('Followers');
    await expect.element(category).toHaveValue('Followers');
  });

  test('deleting an alert from the list removes it', async () => {
    const alert = notificationAlert(4, ['all']);
    const server = serveAlerts([alert]);
    await renderWithToasts(NOTIFICATION_DETAILS);

    await userEvent.click(byTestId(`alert-delete-${alert.name}`), {
      timeout: scaled(30_000),
    });
    await userEvent.click(byTestId('confirm-button'));

    await expect
      .element(page.getByText(`"${alert.displayName}" deleted successfully!`))
      .toBeVisible();
    expect(server.deleted).toEqual([alert.id]);
    await expect
      .element(byTestId(`alert-delete-${alert.name}`))
      .not.toBeInTheDocument();
  });
});

const CONTRACT = {
  id: '0a8f0c1e-0000-4000-8000-000000000311',
  name: 'pw_orders-contract',
  fullyQualifiedName: `${TABLE.fullyQualifiedName}.pw_orders-contract`,
  entity: { id: TABLE.id, type: 'table' },
};

/** Contract names come from the contract API, not the search index. */
const serveContracts = () =>
  worker.use(
    http.get('/api/v1/dataContracts/search', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q') ?? '';
      const data = [CONTRACT].filter(({ name }) => name.includes(q));

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

const boundsOf = (locator: Locator) =>
  locator.element().getBoundingClientRect();

describe('Alerts with several sources', suiteTimeout(150_000), () => {
  test('a source of another kind cannot join, and a table and dashboard alert saves both', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/settings/notifications/add-notification');

    await fillBasics('pw-several-sources', 'Several sources');
    await chooseSource('table');
    await chooseSource('dashboard');
    const input = byTestId('source-select').getByRole('combobox');
    await userEvent.fill(input, 'conv');
    const conversation = page
      .getByRole('listbox')
      .getByRole('option')
      .filter({ has: byTestId('conversation-option') });

    await expect.element(conversation).toHaveAttribute('aria-disabled', 'true');
    await expect.element(conversation).toHaveTextContent('different kinds');
    // Sources are listed under the kind they belong to.
    await expect
      .element(page.getByRole('listbox').getByTestId('header-activity-option'))
      .toBeVisible();

    await userEvent.fill(input, '');
    await userEvent.keyboard('{Escape}');
    await addRule('filter', 0, SIX_FILTERS[0]);
    await addDestination(0, { category: 'Admins', type: 'Email' });
    await saveAndOpenDetails(server, NOTIFICATION_DETAILS);

    expect(server.created[0].resources).toEqual(['table', 'dashboard']);
    expect(rulesOf(server.created[0].input?.filters)).toEqual([
      SIX_FILTERS_SAVED[0],
    ]);
  });

  test('a trigger that never reaches one of the sources warns on that source only', async () => {
    const server = serveAlerts();
    serveCorpus();
    await renderWithToasts('/observability/alerts/add');

    await fillBasics('pw-unreached-source', 'Unreached source');
    await chooseSource('table');
    await chooseSource('topic');
    await addRule('trigger', 0, { label: 'Get Schema Changes (Table)' });

    await expect.element(byTestId('topic-warning')).toBeVisible();
    await expect.element(byTestId('table-warning')).not.toBeInTheDocument();
    expect(server.capabilities.at(-1)).toMatchObject({
      sources: ['table', 'topic'],
      input: { actions: [{ name: 'GetTableSchemaChanges' }] },
    });
  });

  test('a name filter over table and data contract searches both and fits its field', async () => {
    const server = serveAlerts();
    serveCorpus();
    serveContracts();
    await renderWithToasts('/observability/alerts/add');

    await fillBasics('pw-table-and-contract', 'Table and contract');
    await chooseSource('table');
    await chooseSource('dataContract');
    await userEvent.click(byTestId('add-filters'));
    const filterSelect = byTestId('filter-select-0').getByRole('button');
    await userEvent.click(filterSelect);

    // Tables and contracts name the filter after their own assets, so together it has its general name.
    await expect
      .element(
        page.getByRole('listbox').getByTestId('Entity FQN-filter-option')
      )
      .toBeVisible();
    await expect
      .element(
        page.getByRole('listbox').getByTestId('Table Name-filter-option')
      )
      .not.toBeInTheDocument();

    await userEvent.click(
      page.getByRole('listbox').getByTestId('Entity FQN-filter-option')
    );
    const field = byTestId('fqn-list-select');
    const names = field.getByRole('combobox');
    await userEvent.fill(names, TABLE.name);
    const found = page.getByRole('listbox');

    await expect
      .element(
        found.getByRole('option', {
          name: TABLE.fullyQualifiedName,
          exact: true,
        })
      )
      .toBeVisible();
    await expect
      .element(
        found.getByRole('option', {
          name: CONTRACT.fullyQualifiedName,
          exact: true,
        })
      )
      .toBeVisible();

    await userEvent.click(
      found.getByRole('option', { name: TABLE.fullyQualifiedName, exact: true })
    );
    await userEvent.click(names);

    await expect.element(found).toBeVisible();
    await expect
      .poll(() => {
        const fieldBounds = boundsOf(field);
        const row = boundsOf(byTestId('filter-0'));

        return (
          fieldBounds.right <= row.right &&
          Math.abs(boundsOf(found).width - fieldBounds.width) < 1
        );
      })
      .toBe(true);

    const chip = field
      .getByTestId('autocomplete-selected-item')
      .filter({ hasText: TABLE.fullyQualifiedName });
    try {
      await page.viewport(1024, 768);

      await expect.element(chip).toBeVisible();
      await expect
        .poll(() => boundsOf(chip).right <= boundsOf(field).right)
        .toBe(true);
    } finally {
      await page.viewport(1440, 900);
    }

    await userEvent.keyboard('{Escape}');
    await addDestination(0, { category: 'Admins', type: 'Email' });
    await saveAndOpenDetails(server, '/observability/alert');

    expect(server.created[0].resources).toEqual(['table', 'dataContract']);
    expect(rulesOf(server.created[0].input?.filters)).toEqual([
      ['filterByFqn', 'include', [TABLE.fullyQualifiedName]],
    ]);
  });
});
