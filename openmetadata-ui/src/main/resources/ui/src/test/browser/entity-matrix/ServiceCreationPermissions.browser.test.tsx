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
 * playwright/e2e/Flow/ServiceCreationPermissions.spec.ts: what a non-admin is
 * offered on database services under `isOwner()` rules. A role with Create on
 * databaseService gets Add Service; on a service someone else owns the manage
 * menu has no rename or delete, while the owner can delete it and edit its
 * connection (and, like any user, its description). On the Agents tab, a deny on
 * ingestionPipeline EditAll leaves Run and Delete, and a deny on Trigger
 * leaves Edit and Re-deploy but no Run. Real pages, real permission-driven
 * rendering; only the network is mocked. Each persona mirrors the policy the
 * spec created. That the server lets the owner create, delete, describe and
 * trigger under these rules has no Java IT yet, so those spec tests stay in
 * Playwright.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { EntityReference } from '../../../generated/type/entityReference';
import { uid } from '../fixtures/entities';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { makeDatabaseService } from '../fixtures/services';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { mountEntityPage, PageConfig, updateDescription } from './entityMatrix';
import { serviceConfigOf } from './serviceEntity.contract';

const ME: EntityReference = {
  id: DATA_CONSUMER.user.id,
  type: 'user',
  name: DATA_CONSUMER.user.name,
};
const SOMEONE_ELSE: EntityReference = {
  id: ADMIN.user.id,
  type: 'user',
  name: ADMIN.user.name,
};

/**
 * Every user is in Organization, so has its DataConsumer role and
 * OrganizationPolicy (all of it on what they own). The spec's service creator
 * adds a role with Create and ViewAll on databaseService.
 */
const SERVICE_CREATOR: Persona = {
  ...DATA_CONSUMER,
  allowedOn: {
    ...DATA_CONSUMER.allowedOn,
    databaseService: [Operation.Create, Operation.ViewAll],
  },
};

/** The spec's pipeline users own the service; a deny rule takes one operation away. */
const denyOnPipelines = (operation: Operation): Persona => ({
  ...DATA_CONSUMER,
  deniedOn: { ingestionPipeline: [operation] },
});

const DATABASE_SERVICE = serviceConfigOf('DatabaseService');

/** The database service page, owned by `owners`. */
const serviceOwnedBy = (
  owners: EntityReference[],
  overrides: Partial<PageConfig> = {}
): PageConfig => ({
  ...DATABASE_SERVICE,
  make: () => ({ ...makeDatabaseService(), owners }),
  ...overrides,
});

/** The spec's Mysql connection. */
const MYSQL_CONNECTION = {
  type: 'Mysql',
  scheme: 'mysql+pymysql',
  username: 'test_user',
  hostPort: 'localhost:3306',
};

const manageMenu = () => page.getByTestId('manage-dropdown-list-container');

const openManageMenu = async () => {
  await userEvent.click(page.getByTestId('manage-button'));

  await expect.element(manageMenu()).toBeVisible();
};

describe(
  'Database service permissions under isOwner()',
  suiteTimeout(120_000),
  () => {
    /** Opens the database services list as `persona`, with no services. */
    const openServicesList = async (persona: Persona) => {
      servePersona(persona);
      worker.use(
        http.get('/api/v1/services/databaseServices', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      await renderApp('/settings/services/databases', persona.user);

      await expect
        .element(page.getByTestId('services-container'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
    };

    test('a role with Create on databaseService: Add Service opens add-service', async () => {
      await openServicesList(SERVICE_CREATOR);

      await userEvent.click(page.getByTestId('add-service-button'));

      await expect.poll(currentUrl).toMatch(/\/databaseServices\/add-service/);
      await expect
        .element(page.getByTestId('Mysql'), { timeout: scaled(60_000) })
        .toBeVisible();
    });

    test('a role with only ViewAll: no Add Service button', async () => {
      await openServicesList(DATA_CONSUMER);

      // The header shows a skeleton in the button's place while it fetches
      // the pipeline service status; the button's permission check renders
      // only once that is done.
      await expect
        .poll(() =>
          page.getByTestId('header').element().querySelector('.button-skeleton')
        )
        .toBeNull();

      await networkIdle();

      await expect
        .element(page.getByTestId('add-service-button'))
        .not.toBeInTheDocument();
    });

    test.each([
      ['the service creator', SERVICE_CREATOR],
      ['a viewer', DATA_CONSUMER],
    ] as const)(
      '%s, on a service someone else owns, gets no rename or delete',
      async (_, persona) => {
        await mountEntityPage(serviceOwnedBy([SOMEONE_ELSE]), persona);
        await openManageMenu();

        await expect
          .element(manageMenu().getByTestId('rename-button'))
          .not.toBeInTheDocument();
        await expect
          .element(manageMenu().getByTestId('delete-button'))
          .not.toBeInTheDocument();
      }
    );

    test('the owner gets rename and delete, and deleting sends the DELETE', async () => {
      const { server } = await mountEntityPage(
        serviceOwnedBy([ME]),
        SERVICE_CREATOR
      );
      await openManageMenu();

      await expect
        .element(manageMenu().getByTestId('rename-button'))
        .toBeVisible();

      await userEvent.click(manageMenu().getByTestId('delete-button'));
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect
        .poll(() => server.deletes)
        .toEqual(['?hardDelete=false&recursive=true']);
    });

    // Not an ownership check: the DataConsumer role every user inherits grants
    // EditDescription on everything. The spec's owner edits it; so does this.
    test('the owner edits the description, as any user may', async () => {
      const { server } = await mountEntityPage(
        serviceOwnedBy([ME]),
        SERVICE_CREATOR
      );

      await updateDescription(server);
    });

    test('the owner edits the connection, and saving patches it', async () => {
      const { server } = await mountEntityPage(
        serviceOwnedBy([ME], {
          make: () => ({
            ...makeDatabaseService(),
            owners: [ME],
            connection: { config: MYSQL_CONNECTION },
          }),
          afterMount: () =>
            userEvent.click(page.getByRole('tab', { name: 'Connection' })),
        }),
        SERVICE_CREATOR
      );
      await userEvent.click(page.getByTestId('edit-connection-button'));

      const username = page.getByCSS('[id="root/username"]');

      await expect.element(username, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.fill(username, 'updated_user');
      await userEvent.click(page.getByTestId('next-button'));

      // The filters step loads lazily; Save before it mounts submits nothing.
      await expect
        .element(page.getByTestId('filters-config-form'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      await userEvent.click(page.getByRole('button', { name: 'Save' }));

      await expect
        .poll(() => server.patches.flat())
        .toContainEqual(
          expect.objectContaining({
            path: '/connection/config/username',
            value: 'updated_user',
          })
        );
    });

    test('someone who does not own the service gets no Connection tab', async () => {
      await mountEntityPage(serviceOwnedBy([SOMEONE_ELSE]), SERVICE_CREATOR);
      await networkIdle();

      // The page shows a skeleton until the service permission arrives and
      // builds every tab from it in one render, so once Databases shows, the
      // permission-gated tabs have already been decided.
      await expect
        .element(page.getByRole('tab', { name: /Databases/ }))
        .toBeVisible();
      await expect
        .element(page.getByRole('tab', { name: 'Connection' }))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByRole('tab', { name: /Agents/ }))
        .not.toBeInTheDocument();
    });
  }
);

const PIPELINE: IngestionPipeline = {
  id: uid('ingestion-pipeline', 1),
  name: 'pw-ingestion',
  fullyQualifiedName: `${makeDatabaseService().name}.pw-ingestion`,
  pipelineType: PipelineType.Metadata,
  sourceConfig: { config: {} },
  airflowConfig: {},
  enabled: true,
  deployed: true,
  owners: [ME],
  service: {
    id: makeDatabaseService().id,
    type: 'databaseService',
    name: makeDatabaseService().name,
  },
};

/** The service's one agent, and every trigger the page sends for it. */
const servePipeline = () => {
  const triggered: string[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', () =>
      HttpResponse.json({ data: [PIPELINE], paging: { total: 1 } })
    ),
    http.get('/api/v1/services/ingestionPipelines/status', () =>
      HttpResponse.json({ code: 200, platform: 'airflow' })
    ),
    http.get(
      '/api/v1/services/ingestionPipelines/progress/service/:type/:fqn/stream',
      () => new HttpResponse(null, { status: 204 })
    ),
    http.get('/api/v1/governance/workflowInstances', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.post(
      '/api/v1/services/ingestionPipelines/trigger/:id',
      ({ params }) => {
        triggered.push(String(params.id));

        return HttpResponse.json(PIPELINE);
      }
    )
  );

  return triggered;
};

const agentCard = () =>
  page.getByTestId(`agent-card-${PIPELINE.fullyQualifiedName}`);

const actions = () => page.getByTestId('actions-dropdown');

/** Opens the owned service's Agents tab as `persona`. */
const openAgents = async (persona: Persona) => {
  const triggered = servePipeline();
  await mountEntityPage(
    serviceOwnedBy([ME], {
      afterMount: () => userEvent.click(page.getByTestId('agents')),
    }),
    persona
  );

  await expect.element(agentCard(), { timeout: scaled(30_000) }).toBeVisible();

  await networkIdle();

  return triggered;
};

describe(
  'Agent actions under ingestionPipeline deny rules',
  suiteTimeout(120_000),
  () => {
    test('a deny on EditAll leaves Run and Delete, and Run triggers the pipeline', async () => {
      const triggered = await openAgents(denyOnPipelines(Operation.EditAll));

      await expect
        .element(agentCard().getByTestId('run-agent-button'))
        .toBeVisible();

      await userEvent.click(agentCard().getByTestId('more-actions'));

      await expect
        .element(actions().getByTestId('delete-button'))
        .toBeVisible();

      // The menu's items come from the pipeline permission in one render, so
      // with Delete shown the EditAll items have already been left out.
      for (const hidden of [
        'edit-button',
        're-deploy-button',
        // The agent is enabled, so Pause is the item EditAll would show.
        'pause-button',
      ]) {
        await expect
          .element(actions().getByTestId(hidden))
          .not.toBeInTheDocument();
      }

      await userEvent.keyboard('{Escape}');

      await expect.element(actions()).not.toBeInTheDocument();

      await userEvent.click(agentCard().getByTestId('run-agent-button'));

      await expect.poll(() => triggered).toEqual([PIPELINE.id]);
    });

    test('a deny on Trigger leaves Edit and Re-deploy but no Run', async () => {
      await openAgents(denyOnPipelines(Operation.Trigger));

      await userEvent.click(agentCard().getByTestId('more-actions'));

      await expect.element(actions().getByTestId('edit-button')).toBeVisible();
      await expect
        .element(actions().getByTestId('re-deploy-button'))
        .toBeVisible();
      // Run and the menu's items come from the same pipeline permission, so
      // with Edit shown the Run button has already been decided.
      await expect
        .element(agentCard().getByTestId('run-agent-button'))
        .not.toBeInTheDocument();
    });
  }
);
