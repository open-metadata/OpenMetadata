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
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateWorkflow } from '../../../generated/api/automations/createWorkflow';
import {
  TestConnectionStepResult,
  Workflow,
  WorkflowStatus,
  WorkflowType,
} from '../../../generated/entity/automations/workflow';
import { TestConnectionStep } from '../../../generated/entity/services/connections/testConnectionDefinition';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { EMPTY_LIST, worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

export const WORKFLOW_ID = '7a1f6c2e-0000-4000-8000-000000000001';

export interface TestConnectionServer {
  /** Each `POST /automations/workflows` body, in order. */
  created: CreateWorkflow[];
  /** Each workflow id the page triggered. */
  triggered: string[];
  /** Each DELETE's query string, in order. */
  deletes: string[];
}

/**
 * The test-connection round trip as the server runs it: the connector's step
 * definitions, a created workflow, its trigger, and every poll answering the
 * finished workflow with `steps` as its result. The page deletes the workflow
 * once it is done.
 */
export const serveTestConnection = (
  definitionSteps: TestConnectionStep[],
  resultSteps: TestConnectionStepResult[],
  status: WorkflowStatus = WorkflowStatus.Successful
): TestConnectionServer => {
  const server: TestConnectionServer = {
    created: [],
    triggered: [],
    deletes: [],
  };
  let workflow: Workflow;

  worker.use(
    http.get(
      '/api/v1/services/testConnectionDefinitions/name/:name',
      ({ params }) =>
        HttpResponse.json({
          id: '7a1f6c2e-0000-4000-8000-000000000002',
          name: String(params.name),
          fullyQualifiedName: String(params.name),
          steps: definitionSteps,
        })
    ),
    http.post('/api/v1/automations/workflows', async ({ request }) => {
      const body = (await request.json()) as CreateWorkflow;
      server.created.push(body);
      workflow = {
        id: WORKFLOW_ID,
        name: body.name,
        fullyQualifiedName: body.name,
        workflowType: WorkflowType.TestConnection,
        status: WorkflowStatus.Pending,
        request: body.request,
      } as Workflow;

      return HttpResponse.json(workflow, { status: 201 });
    }),
    http.post('/api/v1/automations/workflows/trigger/:id', ({ params }) => {
      server.triggered.push(String(params.id));

      return new HttpResponse(null, { status: 200 });
    }),
    http.get('/api/v1/automations/workflows/:id', () =>
      HttpResponse.json({
        ...workflow,
        status,
        response: { status, steps: resultSteps },
      })
    ),
    http.delete('/api/v1/automations/workflows/:id', ({ request }) => {
      server.deletes.push(new URL(request.url).search);

      return HttpResponse.json(workflow);
    })
  );

  return server;
};

/** A new service name is free: the uniqueness check finds no service. */
export const serveNoServiceNamed = (category = 'databaseServices') =>
  worker.use(
    http.get(`/api/v1/services/${category}/name/:name`, ({ params }) =>
      HttpResponse.json(
        {
          code: 404,
          message: `${category.replace(/s$/, '')} instance for ${
            params.name
          } not found`,
        },
        { status: 404 }
      )
    )
  );

/** Opens Add Service for `category` and picks `connector`; resolves once its form shows. */
export const openAddService = async (category: string, connector: string) => {
  await renderApp(`/${category}/add-service`);
  await expect
    .element(page.getByTestId(connector), { timeout: scaled(60_000) })
    .toBeVisible();
  await userEvent.click(page.getByTestId(connector));
  await expect
    .element(page.getByTestId('connection-grouped-form'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

/** Opens Add Database Service and picks `connector`; resolves once its form shows. */
export const openAddDatabaseService = (connector: string) =>
  openAddService('databaseServices', connector);

/** An RJSF field by its id, e.g. `root/hostPort`. */
export const field = (id: string) => page.getByCSS(`[id="${id}"]`);

/** The open test-connection dialog. */
export const connectionDialog = () =>
  page.getByTestId('test-connection-status-modal');

/** Waits for a react-aria overlay to finish its entry animation. */
export const overlaySettled = () =>
  expect.poll(() => document.querySelector('[data-entering]')).toBeNull();

/**
 * What the service page loads once Save lands on it: no children, no
 * insight charts, no search hits.
 */
export const serveServicePage = (children: readonly string[]) =>
  worker.use(
    ...children.map((list) =>
      http.get(`/api/v1/${list}`, () => HttpResponse.json(EMPTY_LIST))
    ),
    http.get('/api/v1/analytics/dataInsights/system/charts/listChartData', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {},
      })
    )
  );

export const openEditConnection = async (
  category: string,
  name: string,
  children: readonly string[]
) => {
  serveServicePage(children);
  await renderApp(`/service/${category}/${name}/connection/edit-connection`);

  await expect
    .element(page.getByTestId('next-button'), { timeout: scaled(60_000) })
    .toBeVisible();
};

/** Next on the connection step, then Save on the filters step; lands on the service page. */
export const save = async (category: string, name: string) => {
  await userEvent.click(page.getByTestId('next-button'));

  // The filters step loads lazily; Save before it mounts submits nothing.
  await expect
    .element(page.getByTestId('filters-config-form'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  await userEvent.click(page.getByRole('button', { name: 'Save' }));

  await expect
    .poll(currentUrl, { timeout: scaled(30_000) })
    .toMatch(new RegExp(`^/service/${category}/${name}(/|$)`));
};
