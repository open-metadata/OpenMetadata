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
 * A saved contract's SLA, from playwright/e2e/Pages/DataContractSLAValidation
 * and DataContractSLARoundTrip.spec.ts: the SLA card shows the latest run's
 * outcome and where the refresh time came from, and editing one SLA field
 * keeps the others as stored. Real page; only the network is mocked. How a
 * run judges the refresh is
 * DataContractResourceIT#testSLAUsesTheLastWriteWhenTheNewestSystemProfileIsADelete.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
    DataContract,
    EntityStatus,
    RefreshFrequencyUnit,
    RetentionUnit
} from '../../../generated/entity/data/dataContract';
import {
    ContractExecutionStatus,
    RefreshedAtSource
} from '../../../generated/entity/datacontract/dataContractResult';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
    contractResult,
    CONTRACT_ID,
    serveDataContracts
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';
import {
    editorTab,
    openContractTab,
    pickAction,
    saveButton
} from './dataContract';

const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};
const FQN = `${TABLE_FQN}.dataContract_sla_contract`;

const saved = (sla: DataContract['sla'], extra: Partial<DataContract> = {}) =>
  ({
    id: CONTRACT_ID,
    name: 'sla_contract',
    fullyQualifiedName: FQN,
    entity: TABLE,
    entityStatus: EntityStatus.Draft,
    sla,
    version: 0.1,
    deleted: false,
    ...extra,
  } as DataContract);

const slaCard = () => page.getByTestId('contract-sla-card');

describe('Contract SLA results and edits', suiteTimeout(120_000), () => {
  test('the SLA card shows the outcome of the latest validation', async () => {
    const result = contractResult(FQN, ContractExecutionStatus.Success);
    const server = serveDataContracts(
      TABLE,
      saved(
        { refreshFrequency: { interval: 1, unit: RefreshFrequencyUnit.Day } },
        {
          latestResult: {
            resultId: result.id,
            status: ContractExecutionStatus.Success,
            timestamp: result.timestamp,
          },
        }
      )
    );
    server.setLatestResult({
      ...result,
      slaValidation: {
        refreshFrequencyMet: true,
        lastRefreshedAt: Date.now() - 60 * 60 * 1000,
        refreshedAtSource: RefreshedAtSource.SystemProfile,
      },
    });
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();

    await expect
      .element(slaCard().getByTestId('sla-refresh_frequency-passed'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect
      .element(slaCard().getByTestId('contract-status-card-item-sla-status'))
      .toHaveTextContent('Passed');
    await expect
      .element(slaCard().getByTestId('sla-last-refreshed'))
      .toHaveTextContent('System Metrics');
  });

  test('editing an unrelated SLA field keeps minute freshness and the other saved fields', async () => {
    const server = serveDataContracts(
      TABLE,
      saved({
        refreshFrequency: { interval: 15, unit: RefreshFrequencyUnit.Minute },
        retention: { period: 30, unit: RetentionUnit.Day },
        availabilityTime: '09:00 UTC',
        // Not a column of the table: kept as stored, not dropped.
        columnName: 'UPDATED_AT',
      })
    );
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();
    await pickAction('contract-edit-button');
    await userEvent.click(editorTab('SLA'));
    const retention = page.getByCSS(
      '[data-testid="retention-period-input"] input'
    );

    // Compared as text: a number box reports its value as a number.
    await expect
      .poll(() => (retention.element() as HTMLInputElement).value)
      .toBe('30');

    await userEvent.fill(retention, '45');
    await userEvent.click(saveButton());

    await expect.poll(() => server.patches.length).toBe(1);

    const sla = server.current()?.sla;

    expect(sla?.retention).toEqual({ period: 45, unit: 'day' });
    expect(sla?.refreshFrequency).toEqual({ interval: 15, unit: 'minute' });
    expect(sla?.columnName).toBe('UPDATED_AT');
    expect(sla?.availabilityTime).toMatch(/^09:00/);
  });
});
