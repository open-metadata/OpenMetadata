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
 * The SLA and Security tabs of the contract editor, from
 * playwright/e2e/Pages/DataContracts.spec.ts: a minute refresh frequency and
 * the interval's validation, and a security policy with row filters plus the
 * SLA, added, shown, updated and removed. Real page, real editor; only the
 * network is mocked. What the server accepts and stores is
 * DataContractResourceIT#testMinuteRefreshFrequencyCreateReadAndPatch and
 * #testInvalidRefreshIntervalIsRejectedByNativeRequests.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { pickSelect } from '../advanced-search/queryBuilder';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ContractServer, serveDataContracts } from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';
import {
  editor,
  editorTab,
  fillContractName,
  openContractTab,
  pickAction,
  pickSuggestion,
  saveButton,
  startNewContract,
} from './dataContract';

const COLUMNS = makeTable().columns.map((c) => c.name);
const slaCard = () => page.getByTestId('contract-sla-card');
const interval = () => editor().getByRole('textbox', { name: 'Interval' });
const intervalError = () =>
  editor().getByText(/enter a whole number between 1 and/i);

/** Picks `value` in the single-select autocomplete `testId`, replacing its pick. */
const pickAutocomplete = async (testId: string, value: string) => {
  const field = page.getByTestId(testId);
  const chip = field.getByTestId('autocomplete-selected-item');
  if (chip.query()) {
    await userEvent.click(chip.getByRole('button'));

    await expect.element(chip).not.toBeInTheDocument();
  }
  await pickSuggestion(field, value);

  await expect.element(chip.getByText(value, { exact: true })).toBeVisible();
};

/**
 * Picks `unit` in a unit select, then waits for its list to close: the SLA
 * tab's selects share option names, so an open list would match the next one.
 */
const pickUnit = async (testId: string, unit: string) => {
  await pickSelect(page.getByTestId(testId), unit);

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

/** Adds each of `values` to a free-text tag box (typed, then Enter). */
const addTags = async (box: Locator, values: string[]) => {
  for (const value of values) {
    await userEvent.fill(box, value);
    await userEvent.keyboard('{Enter}');
  }
};

/** The input of field `testId`: the test id sits on its wrapper or on the input. */
const textInput = (testId: string) =>
  page.getByCSS(
    `[data-testid="${testId}"] input, input[data-testid="${testId}"]`
  );

interface SecuritySla {
  classification: string;
  policy: string;
  identities: string[];
  /** Per row filter: its column and values. */
  filters: { column: string; values: string[] }[];
  refresh: [string, string];
  latency: [string, string];
  retention: [string, string];
  availability: string;
  timezone: string;
  column: string;
}

const FIRST: SecuritySla = {
  classification: 'PII',
  policy: 'Test Policy Security',
  identities: ['test_1', 'test_2'],
  filters: [
    { column: COLUMNS[0], values: ['value_1', 'value_2'] },
    { column: COLUMNS[1], values: ['value_3', 'value_4'] },
  ],
  refresh: ['10', 'Day'],
  latency: ['20', 'Hour'],
  retention: ['30', 'Week'],
  availability: '12:15',
  timezone: 'GMT+09:00 (Asia/Tokyo)',
  column: COLUMNS[0],
};

/** The spec's update: values are added to the ones the policy holds. */
const SECOND: SecuritySla = {
  classification: 'PersonalData',
  policy: 'Updated Policy Security',
  identities: ['test_3', 'test_4'],
  filters: [
    { column: COLUMNS[0], values: ['value_5', 'value_6'] },
    { column: COLUMNS[1], values: ['value_7', 'value_8'] },
  ],
  refresh: ['50', 'Hour'],
  latency: ['60', 'Minute'],
  retention: ['70', 'Year'],
  availability: '05:34',
  timezone: 'GMT+02:00 (Europe/Athens)',
  column: COLUMNS[1],
};

/** Fills the Security tab's first policy and the SLA tab with `data`. */
const fillSecurityAndSla = async (data: SecuritySla, isNew: boolean) => {
  await userEvent.click(editorTab('Security'));
  await userEvent.fill(
    textInput('data-classification-input'),
    data.classification
  );
  await userEvent.fill(textInput('access-policy-input-0'), data.policy);
  await addTags(page.getByCSS('#identities-input-0'), data.identities);
  for (const [index, filter] of data.filters.entries()) {
    if (isNew) {
      await pickAutocomplete(`columnName-input-0-${index}`, filter.column);
    }
    await addTags(page.getByCSS(`#values-0-${index}`), filter.values);
    if (isNew && index === 0) {
      await userEvent.click(page.getByTestId('add-row-filter-button-0'));
    }
  }
  await userEvent.click(page.getByTestId('save-policy-button'));

  await expect.element(page.getByTestId('edit-policy-0')).toBeVisible();

  await userEvent.click(editorTab('SLA'));
  await userEvent.fill(
    textInput('refresh-frequency-interval-input'),
    data.refresh[0]
  );
  await userEvent.fill(textInput('max-latency-value-input'), data.latency[0]);
  await userEvent.fill(textInput('retention-period-input'), data.retention[0]);
  await userEvent.click(
    page.getByTestId('availability').getByCSS('[data-type="hour"]')
  );
  await userEvent.keyboard(data.availability.replace(':', ''));
  await pickAutocomplete('timezone-select', data.timezone);
  await pickUnit('refresh-frequency-unit-select', data.refresh[1]);
  await pickUnit('max-latency-unit-select', data.latency[1]);
  await pickUnit('retention-unit-select', data.retention[1]);
  await pickAutocomplete('columnName-select', data.column);
};

/** What the contract page shows for `data` once saved. */
const expectShown = async (data: SecuritySla, filterValues: string[][]) => {
  await expect.element(page.getByTestId('security-card')).toBeVisible();
  await expect
    .element(page.getByTestId('contract-security-classification'))
    .toHaveTextContent(data.classification);
  await expect
    .element(page.getByTestId('contract-security-access-policy-0'))
    .toHaveTextContent(data.policy);

  for (const [index, values] of filterValues.entries()) {
    await expect
      .element(page.getByTestId(`contract-security-rowFilter-0-${index}`))
      .toHaveTextContent(`${data.filters[index].column} = ${values.join(',')}`);
  }
  const unit = (u: string) => u.toLowerCase();
  for (const text of [
    `Freshness: Data must be updated within the last ${data.refresh[0]} ${unit(
      data.refresh[1]
    )}`,
    `Completeness: Data availability is scheduled for ${data.availability} each day`,
    `Latency: Query response must be under ${data.latency[0]} ${unit(
      data.latency[1]
    )}`,
    `Retention: Data should be retained for ${data.retention[0]} ${unit(
      data.retention[1]
    )}`,
    `Column: Represents data refresh time corresponding to ${data.column}`,
  ]) {
    await expect.element(slaCard().getByText(text)).toBeVisible();
  }
};

describe('Contract SLA and security', suiteTimeout(120_000), () => {
  let server: ContractServer;
  let reload: () => Promise<void>;

  beforeEach(async () => {
    server = serveDataContracts({
      id: makeTable().id,
      type: 'table',
      fullyQualifiedName: TABLE_FQN,
    });
    ({ reload } = await mountEntityPage(entityConfig('Table'), ADMIN));
    await openContractTab();
    await startNewContract();
  }, scaled(90_000));

  test('creates, edits, and reloads a minute refresh frequency', async () => {
    await fillContractName('Minute freshness');
    await userEvent.click(editorTab('SLA'));
    await userEvent.fill(interval(), '15');
    await pickUnit('refresh-frequency-unit-select', 'Minute');
    await userEvent.click(saveButton());

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0].sla?.refreshFrequency).toEqual({
      interval: 15,
      unit: 'minute',
    });
    await expect.element(slaCard()).toHaveTextContent(/15 minutes/i);

    await pickAction('contract-edit-button');
    await userEvent.click(editorTab('SLA'));

    await expect.element(interval()).toHaveValue('15');

    await userEvent.fill(interval(), '0');

    await expect.element(intervalError()).toBeVisible();
    await expect.element(saveButton()).toBeDisabled();

    await pickUnit('refresh-frequency-unit-select', 'Hour');
    await userEvent.fill(interval(), '0.25');

    await expect.element(intervalError()).toBeVisible();
    await expect.element(saveButton()).toBeDisabled();

    await pickUnit('refresh-frequency-unit-select', 'Minute');
    await userEvent.fill(interval(), '15e');

    await expect.element(interval()).toHaveValue('15e');
    await expect.element(intervalError()).toBeVisible();

    await userEvent.click(editorTab('Contract Details'));
    await fillContractName('Updated minute freshness');

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.click(editorTab('SLA'));
    await userEvent.fill(interval(), '1');

    await expect.element(saveButton()).toBeEnabled();

    await userEvent.click(saveButton());

    await expect.poll(() => server.patches.length).toBe(1);
    expect(server.current()?.sla?.refreshFrequency).toEqual({
      interval: 1,
      unit: 'minute',
    });
    await expect.element(slaCard()).toHaveTextContent(/1 minute\b/i);

    await reload();
    await openContractTab();

    await expect.element(slaCard()).toHaveTextContent(/1 minute\b/i);
  });

  test('Add and update Security and SLA tabs', async () => {
    await fillContractName('secured_contract');
    await fillSecurityAndSla(FIRST, true);
    await userEvent.click(saveButton());

    await expect.poll(() => server.creates.length).toBe(1);
    expect(server.creates[0].security).toMatchObject({
      dataClassification: FIRST.classification,
      policies: [
        {
          accessPolicy: FIRST.policy,
          identities: FIRST.identities,
          // A row filter names its column by FQN.
          rowFilters: FIRST.filters.map((f) => ({
            columnName: `${TABLE_FQN}.${f.column}`,
            values: f.values,
          })),
        },
      ],
    });
    await expect
      .element(page.getByTestId('contract-title'))
      .toHaveTextContent('secured_contract');

    await expectShown(
      FIRST,
      FIRST.filters.map((f) => f.values)
    );

    // Reopened, the editor holds what was saved.
    await pickAction('contract-edit-button');
    await userEvent.click(editorTab('Security'));

    await expect
      .element(textInput('data-classification-input'))
      .toHaveValue(FIRST.classification);
    await expect
      .element(textInput('access-policy-input-0'))
      .toHaveValue(FIRST.policy);

    await userEvent.click(editorTab('SLA'));

    await expect
      .element(textInput('refresh-frequency-interval-input'))
      .toHaveValue(FIRST.refresh[0]);
    await expect
      .element(page.getByTestId('timezone-select'))
      .toHaveTextContent(FIRST.timezone);

    await fillSecurityAndSla(SECOND, false);
    await userEvent.click(saveButton());

    await expect.poll(() => server.patches.length).toBe(1);

    const merged = FIRST.filters.map((f, i) => [
      ...f.values,
      ...SECOND.filters[i].values,
    ]);

    expect(server.current()?.security?.policies?.[0]).toMatchObject({
      accessPolicy: SECOND.policy,
      identities: [...FIRST.identities, ...SECOND.identities],
    });

    await expectShown(SECOND, merged);

    // Removing the only policy leaves none, and a new one can be added.
    await pickAction('contract-edit-button');
    await userEvent.click(editorTab('Security'));
    // The editor opens on the first policy; leave it to delete it.
    await userEvent.click(page.getByTestId('cancel-policy-button'));
    await userEvent.click(page.getByTestId('delete-policy-0'));
    await userEvent.click(saveButton());

    await expect.poll(() => server.patches.length).toBe(2);
    await expect
      .element(page.getByTestId('contract-security-policy-container'))
      .not.toBeInTheDocument();

    await pickAction('contract-edit-button');
    await userEvent.click(editorTab('Security'));
    await userEvent.click(page.getByTestId('add-policy-button'));

    await expect
      .element(page.getByTestId('access-policy-input-0'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('columnName-input-0-0'))
      .toBeVisible();
  });
});
