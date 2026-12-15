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
 * Who reaches the workflow pages and which controls they get: a non-admin
 * role with View on workflowDefinition opens them read-only, one with EditAll
 * also gets Edit and Run, and a role with neither gets the permission
 * placeholder. Whether the server allows each call is
 * WorkflowDefinitionResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation } from '../../../generated/entity/policies/policy';
import { DATA_CONSUMER, Persona, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  endNode,
  enterEditMode,
  openWorkflow,
  serveWorkflow,
  startNode,
  UNSCHEDULED_BATCH,
  workflow,
} from './workflowBuilder';

const WORKFLOW_VIEW = [Operation.ViewBasic, Operation.ViewAll];

const roleOnWorkflows = (operations: Operation[]): Persona => ({
  user: DATA_CONSUMER.user,
  allowed: [],
  allowedOn: { [ResourceEntity.WORKFLOW_DEFINITION]: operations },
});

const VIEWER = roleOnWorkflows(WORKFLOW_VIEW);
const EDITOR = roleOnWorkflows([...WORKFLOW_VIEW, Operation.EditAll]);
const NO_WORKFLOW_ACCESS = roleOnWorkflows([]);

// On demand (unscheduled batch), so an editor also gets Run.
const ON_DEMAND = workflow('pw-on-demand-workflow', {
  displayName: 'On Demand Workflow',
  trigger: UNSCHEDULED_BATCH,
  nodes: [startNode(), endNode()],
  edges: [{ from: 'start', to: 'end' }],
});

const openAs = async (persona: Persona, url?: string) => {
  servePersona(persona);
  serveWorkflow(ON_DEMAND);
  if (url) {
    await renderApp(url, persona.user);
  } else {
    await openWorkflow(ON_DEMAND.name, persona.user);
  }
  await networkIdle();
};

describe('Workflow page permissions', suiteTimeout(150_000), () => {
  test('a role with View opens a workflow read-only', async () => {
    await openAs(VIEWER);

    await expect.element(page.getByTestId('workflow-title')).toBeVisible();
    await expect
      .element(page.getByTestId('edit-workflow-button'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('run-workflow-button'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('workflow-manage-button'))
      .not.toBeInTheDocument();
  });

  test('?mode=edit does not unlock the builder without Edit', async () => {
    await openAs(VIEWER, `/workflows/${ON_DEMAND.name}/workflow?mode=edit`);

    await expect
      .element(page.getByTestId('workflow-title'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect
      .element(page.getByTestId('save-workflow-button'))
      .not.toBeInTheDocument();
  });

  test('a role with EditAll gets Edit and Run', async () => {
    await openAs(EDITOR);

    await expect.element(page.getByTestId('run-workflow-button')).toBeVisible();

    await enterEditMode();
  });

  test('a role without View gets the permission placeholder', async () => {
    let listRequests = 0;
    servePersona(NO_WORKFLOW_ACCESS);
    worker.use(
      http.get('/api/v1/governance/workflowDefinitions', () => {
        listRequests += 1;

        return HttpResponse.json({ data: [], paging: { total: 0 } });
      })
    );
    await renderApp('/workflows', NO_WORKFLOW_ACCESS.user);

    await expect
      .element(page.getByText('Access Denied'), { timeout: scaled(60_000) })
      .toBeVisible();

    await networkIdle();

    expect(listRequests).toBe(0);
  });
});
