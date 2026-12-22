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
 * The data contract version page: the version timeline, the contract view
 * with what changed since the previous version marked, the YAML diff, the
 * first version, and a version that only recorded a validation run. Real page
 * and children; only the network is mocked. The versions the server returns
 * are DataContractResourceIT's to check.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Constraint,
  DataContract,
  DataType,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import { Operation } from '../../../generated/entity/policies/policy';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  header,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { CONTRACT_ID, serveDataContracts } from '../fixtures/dataContracts';
import { serveEntity } from '../fixtures/entityPage';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { TABLE_FQN } from '../fixtures/table';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const CONTRACT_FQN = `${TABLE_FQN}.dataContract_orders_contract`;
const versionUrl = (version: string) =>
  `/dataContract/${encodeURIComponent(CONTRACT_FQN)}/versions/${version}`;

const column = (
  name: string,
  constraint: Constraint
): NonNullable<DataContract['schema']>[number] => ({
  name,
  dataType: DataType.Varchar,
  constraint,
});

const V1: DataContract = {
  id: CONTRACT_ID,
  name: 'orders_contract',
  fullyQualifiedName: CONTRACT_FQN,
  version: 0.1,
  updatedAt: 1765170000000,
  updatedBy: 'admin',
  entityStatus: EntityStatus.Approved,
  entity: {
    id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a11',
    type: 'table',
    name: 'orders',
    fullyQualifiedName: TABLE_FQN,
  },
  description: 'Contract for downstream consumers (Finance, Analytics).',
  termsOfUse: { content: 'Breaking changes are announced 14 days ahead.' },
  sla: { availabilityTime: '09:00' },
  schema: [
    column('order_id', Constraint.NotNull),
    column('country', Constraint.Null),
    column('product_name', Constraint.Null),
  ],
  changeDescription: {
    fieldsAdded: [],
    fieldsUpdated: [],
    fieldsDeleted: [],
    previousVersion: 0.1,
  },
};

const V2: DataContract = {
  ...V1,
  version: 0.2,
  updatedAt: 1765170360000,
  description:
    'Contract for downstream consumers (Finance, Analytics, Marketing).',
  termsOfUse: { content: 'Breaking changes are announced 30 days ahead.' },
  sla: { availabilityTime: '08:00' },
  schema: [
    column('order_id', Constraint.NotNull),
    column('product_name', Constraint.NotNull),
  ],
  changeDescription: {
    fieldsAdded: [],
    fieldsUpdated: [
      { name: 'description' },
      { name: 'termsOfUse' },
      { name: 'sla' },
    ],
    fieldsDeleted: [{ name: 'schema' }],
    previousVersion: 0.1,
  },
};

const V3: DataContract = {
  ...V2,
  version: 0.3,
  updatedAt: 1765256760000,
  changeDescription: {
    fieldsAdded: [],
    fieldsUpdated: [{ name: 'latestResult' }],
    fieldsDeleted: [],
    previousVersion: 0.2,
  },
};

/** GET /dataContracts/{id}/versions: newest first, each version as its JSON. */
const serveContractVersions = () => {
  // The timeline author's hover card can query asset counts when it opens.
  serveSearch({});
  const requests = { versions: 0 };
  worker.use(
    http.get('/api/v1/dataContracts/name/:fqn', () => HttpResponse.json(V3)),
    // The timeline's author link resolves each version's `updatedBy`.
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
    http.get(`/api/v1/dataContracts/${CONTRACT_ID}/versions`, () => {
      requests.versions += 1;

      return HttpResponse.json({
        entityType: 'dataContract',
        versions: [V3, V2, V1].map((version) => JSON.stringify(version)),
      });
    })
  );

  return requests;
};

/** Views everything except data contracts: the deny on ViewAll also closes ViewBasic. */
const NO_CONTRACT_VIEW: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
  deniedOn: { dataContract: [Operation.ViewAll] },
};

const versionCard = () => page.getByTestId('contract-version-card');

describe('Data contract version page', () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test(
    'marks what changed since the previous version in the contract view',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      serveContractVersions();
      renderApp(versionUrl('0.2'));

      await expect
        .element(page.getByTestId('contract-version-badge'))
        .toHaveTextContent('0.2');

      const description = page.getByTestId('contract-description-card');

      await expect
        .element(description.getByTestId('diff-added').first())
        .toHaveTextContent('Marketing');
      await expect
        .element(
          page
            .getByTestId('contract-terms-of-service-card')
            .getByTestId('diff-removed')
        )
        .toHaveTextContent('14');

      const sla = page.getByTestId('contract-sla-card');

      await expect
        .element(sla.getByTestId('diff-removed').first())
        .toHaveTextContent('09:00');
      await expect
        .element(sla.getByTestId('diff-added').first())
        .toHaveTextContent('08:00');

      const schema = page.getByTestId('schema-table-card');

      await expect
        .element(schema.getByTestId('diff-removed').getByText('country'))
        .toBeVisible();
      await expect
        .element(schema.getByTestId('diff-added').getByText('NOT_NULL'))
        .toBeVisible();
    }
  );

  test(
    'shows the YAML diff with unchanged lines hidden',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      serveContractVersions();
      renderApp(versionUrl('0.2'));

      await expect.element(versionCard()).toBeVisible();

      await userEvent.click(page.getByTestId('contract-view-switch-tab-yaml'));

      const diff = page.getByTestId('contract-yaml-diff');

      await expect
        .element(diff.getByTestId('contract-yaml-diff-versions'))
        .toHaveTextContent('v0.1 → v0.2');
      await expect
        .element(diff.getByTestId('contract-yaml-hunk-description'))
        .toBeVisible();
      await expect
        .element(diff.getByTestId('contract-yaml-hunk-schema'))
        .toHaveTextContent(/schema · country/);
      await expect
        .element(diff.getByText('Unchanged lines hidden'))
        .toBeVisible();
    }
  );

  test(
    'says the first version has nothing to compare with',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      serveContractVersions();
      renderApp(versionUrl('0.1'));

      await expect.element(versionCard()).toBeVisible();

      await userEvent.click(page.getByTestId('contract-view-switch-tab-yaml'));

      await expect
        .element(page.getByTestId('contract-yaml-diff-empty'))
        .toHaveTextContent(/v0.1 is the first version of this contract/);
    }
  );

  test(
    'labels a version that only recorded a validation run',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      serveContractVersions();
      renderApp(versionUrl('0.3'));

      await expect
        .element(page.getByTestId('contract-version-validation-only'))
        .toHaveTextContent('Validation result updated, no contract changes.');

      await userEvent.click(page.getByTestId('contract-view-switch-tab-yaml'));

      await expect
        .element(page.getByTestId('contract-version-validation-only'))
        .toBeVisible();
      // A validation-only version has no YAML change to show, not even the "no change" message.
      await expect
        .element(versionCard().getByTestId('contract-yaml-diff-empty'))
        .not.toBeInTheDocument();
    }
  );

  test(
    'offers a reload when the versions fail to load',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      serveContractVersions();
      let failNextLoad = true;
      worker.use(
        http.get('/api/v1/dataContracts/name/:fqn', () => {
          if (failNextLoad) {
            failNextLoad = false;

            return HttpResponse.json(
              { code: 500, message: 'Internal error' },
              { status: 500 }
            );
          }

          return HttpResponse.json(V3);
        })
      );
      renderApp(versionUrl('0.2'));

      const loadError = page.getByTestId('contract-version-load-error');

      await expect.element(loadError).toBeVisible();

      await userEvent.click(loadError.getByRole('button', { name: 'Reload' }));

      await expect
        .element(page.getByTestId('contract-version-badge'))
        .toHaveTextContent('0.2');
    }
  );

  test(
    'opens another version from the timeline and goes back to the contract tab',
    suiteTimeout(90_000),
    async () => {
      servePersona(ADMIN);
      const requests = serveContractVersions();
      renderApp(versionUrl('0.3'));

      const timeline = page.getByTestId('versions-list-container');

      await expect.element(timeline.getByText('v0.1')).toBeVisible();

      await userEvent.click(timeline.getByText('v0.2'));

      await expect
        .element(page.getByTestId('contract-version-badge'))
        .toHaveTextContent('0.2');
      expect(currentUrl()).toBe(versionUrl('0.2'));
      expect(requests.versions).toBe(1);

      // Close opens the table's contract tab; serve that page and wait for it,
      // so its requests finish inside this test.
      const table = entityConfig('Table');
      servePickers();
      table.serveExtras(
        serveEntity(table.endpoint, table.make(), {
          ...ADMIN.user,
          type: 'user',
        })
      );
      serveDataContracts(V3.entity, V3);

      await userEvent.click(timeline.getByRole('button', { name: 'Close' }));

      await expect
        .poll(currentUrl, { timeout: scaled(10_000) })
        .toBe(`/table/${TABLE_FQN}/contract`);
      await expect.element(header(), { timeout: scaled(30_000) }).toBeVisible();
    }
  );

  test(
    'shows no versions to a user without view access',
    suiteTimeout(90_000),
    async () => {
      servePersona(NO_CONTRACT_VIEW);
      const requests = serveContractVersions();
      renderApp(versionUrl('0.2'), NO_CONTRACT_VIEW.user);

      await expect
        .element(page.getByTestId('contract-version-permission-placeholder'))
        .toBeVisible();
      expect(requests.versions).toBe(0);
    }
  );
});
