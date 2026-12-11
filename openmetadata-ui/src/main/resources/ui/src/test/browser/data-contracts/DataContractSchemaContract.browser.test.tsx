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
 * A data contract on a database schema, from
 * playwright/e2e/Pages/DataContractSchemaContract.spec.ts: links to the
 * contract land on its asset's Contract tab, a table shows an inherited schema
 * contract (and, with none, offers to add one), its contract header carries
 * the APPROVED stamp only when approved, and the asset activity feeds
 * show and link the contract's events. Real pages; only the network is
 * mocked. That only an approved schema contract is inherited, and what the
 * server answers, is
 * DataContractInheritanceIT#aTableInheritsOnlyAnApprovedSchemaContract and
 * ActivityResourceIT#test_getEntityActivity_includesItsDataContractActivity.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ActivityEventType } from '../../../generated/entity/activity/activityEvent';
import {
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import {
  entityConfig,
  mountEntityPage,
  PageConfig,
} from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import { serveDataContracts } from '../fixtures/dataContracts';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { makeDatabaseSchema } from '../fixtures/services';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { openContractTab } from './dataContract';
import { serveInheritedContract } from './inheritance';

const SCHEMA = makeDatabaseSchema();
const SCHEMA_REF = {
  id: SCHEMA.id,
  type: 'databaseSchema',
  fullyQualifiedName: SCHEMA.fullyQualifiedName,
};
const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

/** As the server returns it: its entity reference carries only id and type. */
const contractOn = (
  entity: { id: string; type: string; fullyQualifiedName?: string },
  name: string,
  status: EntityStatus
): DataContract =>
  ({
    id: uid('0a8f0c1e', 300 + name.length),
    name,
    fullyQualifiedName: `${entity.fullyQualifiedName}.dataContract_${name}`,
    entity,
    entityStatus: status,
    version: 0.1,
    deleted: false,
  } as DataContract);

const SCHEMA_CONTRACT = contractOn(
  SCHEMA_REF,
  'schema_contract',
  EntityStatus.Approved
);
const SCHEMA_CONTRACT_PATH = `/databaseSchema/${SCHEMA.fullyQualifiedName}/contract`;

const title = () => page.getByTestId('contract-title');
const headerIcon = () =>
  page.getByTestId('contract-header-container').getByCSS('.inherit-icon');

const schemaPage = (url: string): PageConfig => ({
  ...serviceConfigOf('DatabaseSchema'),
  url,
});

/** `GET /dataContracts/name/{fqn}`, which the contract's own links resolve. */
const serveContractByName = (contract: DataContract) =>
  worker.use(
    http.get('/api/v1/dataContracts/name/:fqn', () =>
      HttpResponse.json(contract)
    )
  );

/** The asset's activity feed: `events`, and each request's entity path. */
const serveActivity = (events: object[]) => {
  const requests: string[] = [];
  worker.use(
    http.get('/api/v1/activity/entity/:type/name/:fqn', ({ params }) => {
      requests.push(`${params.type}:${params.fqn}`);

      return HttpResponse.json({
        data: events,
        paging: { total: events.length },
      });
    }),
    // Each card shows its actor's profile.
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN.user))
  );

  return requests;
};

const contractEvent = (
  contract: DataContract,
  summary: string,
  change: {
    eventType: ActivityEventType;
    fieldName?: string;
    newValue?: string;
  }
) => ({
  id: uid('ac71e000', summary.length),
  about: `<#E::dataContract::${contract.fullyQualifiedName}>`,
  entity: {
    id: contract.id,
    type: 'dataContract',
    name: contract.name,
    fullyQualifiedName: contract.fullyQualifiedName,
  },
  actor: { id: ADMIN.user.id, type: 'user', name: ADMIN.user.name },
  timestamp: Date.now() - 60_000,
  summary,
  ...change,
});

const feedEntry = (text: string) =>
  page
    .getByCSS('#feedData [data-testid="message-container"]')
    .filter({ hasText: text });

describe('Data contract on a database schema', suiteTimeout(120_000), () => {
  test.each(['/activity_feed/tasks', ''])(
    'a contract link%s lands on the schema Contract tab',
    async (subPath) => {
      serveContractByName(SCHEMA_CONTRACT);
      serveDataContracts(SCHEMA_REF, SCHEMA_CONTRACT);
      await mountEntityPage(
        schemaPage(
          `/dataContract/${SCHEMA_CONTRACT.fullyQualifiedName}${subPath}`
        ),
        ADMIN
      );

      await expect.poll(currentUrl).toBe(SCHEMA_CONTRACT_PATH);
      await expect
        .element(title(), { timeout: scaled(30_000) })
        .toHaveTextContent(SCHEMA_CONTRACT.name);
    }
  );

  test('a table shows an approved schema contract as inherited', async () => {
    const server = serveDataContracts(TABLE);
    serveInheritedContract(server, TABLE, SCHEMA_CONTRACT);
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();

    await expect
      .element(title(), { timeout: scaled(30_000) })
      .toHaveTextContent(SCHEMA_CONTRACT.name);
    await expect.element(headerIcon()).toBeVisible();
  });

  test.each([
    [EntityStatus.Approved, true],
    [EntityStatus.Draft, false],
    [EntityStatus.InReview, false],
    [EntityStatus.Rejected, false],
  ])(
    'a table contract in %s shows the APPROVED stamp: %s',
    async (status, stamped) => {
      serveDataContracts(TABLE, contractOn(TABLE, 'table_contract', status));
      await mountEntityPage(entityConfig('Table'), ADMIN);
      await openContractTab();

      await expect
        .element(page.getByTestId('contract-header-container'), {
          timeout: scaled(30_000),
        })
        .toHaveTextContent(status);

      const stamp = expect.element(page.getByTestId('contract-approved-stamp'));
      await (stamped ? stamp.toBeVisible() : stamp.not.toBeInTheDocument());
    }
  );

  test('a table with no contract offers to add one', async () => {
    serveDataContracts(TABLE);
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();

    await expect
      .element(page.getByTestId('add-contract-button'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect.element(title()).not.toBeInTheDocument();
  });

  test('the schema activity feed lists its contract and links to it', async () => {
    const summary = `Created dataContract: ${SCHEMA_CONTRACT.name}`;
    const requests = serveActivity([
      contractEvent(SCHEMA_CONTRACT, summary, {
        eventType: ActivityEventType.EntityCreated,
      }),
    ]);
    serveContractByName(SCHEMA_CONTRACT);
    serveDataContracts(SCHEMA_REF, SCHEMA_CONTRACT);
    await mountEntityPage(
      schemaPage(
        `/databaseSchema/${SCHEMA.fullyQualifiedName}/activity_feed/all`
      ),
      ADMIN
    );
    const link = feedEntry(summary)
      .getByTestId('entity-link')
      .filter({ hasText: SCHEMA_CONTRACT.name });

    await expect.element(link, { timeout: scaled(30_000) }).toBeVisible();
    expect(requests).toContain(`databaseSchema:${SCHEMA.fullyQualifiedName}`);

    await userEvent.click(link);

    await expect.poll(currentUrl).toBe(SCHEMA_CONTRACT_PATH);
    await expect.element(title()).toHaveTextContent(SCHEMA_CONTRACT.name);
  });

  test('the table activity feed shows its contract status change', async () => {
    const tableContract = contractOn(
      TABLE,
      'table_contract',
      EntityStatus.Draft
    );
    const summary = `Status of ${tableContract.name} changed to Approved`;
    const requests = serveActivity([
      contractEvent(tableContract, summary, {
        eventType: ActivityEventType.EntityUpdated,
        fieldName: 'entityStatus',
        newValue: 'Approved',
      }),
    ]);
    await mountEntityPage(
      {
        ...entityConfig('Table'),
        url: `/table/${TABLE_FQN}/activity_feed/all`,
      },
      ADMIN
    );

    await expect
      .element(feedEntry(summary), { timeout: scaled(30_000) })
      .toBeVisible();
    expect(requests).toContain(`table:${TABLE_FQN}`);
  });
});
