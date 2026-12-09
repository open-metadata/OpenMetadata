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
import { User } from '../../../generated/entity/teams/user';
import {
  TriggerObject,
  Type,
  WorkflowDefinition,
} from '../../../generated/governance/workflows/workflowDefinition';
import '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

/** What WorkflowDefinitionResource answers in place of a stored secret. */
export const SECRET_MASK = '*********';

type Node = NonNullable<WorkflowDefinition['nodes']>[number];

export const startNode = (name = 'start'): Node =>
  ({
    name,
    displayName: 'Start',
    type: 'startEvent',
    subType: 'startEvent',
  } as Node);
export const endNode = (name = 'end', displayName = 'End'): Node =>
  ({ name, displayName, type: 'endEvent', subType: 'endEvent' } as Node);

/** A workflow as `GET /governance/workflowDefinitions/name/{fqn}` returns it. */
export const workflow = (
  name: string,
  parts: Pick<WorkflowDefinition, 'nodes' | 'edges' | 'trigger'> &
    Partial<WorkflowDefinition>
): WorkflowDefinition =>
  ({
    id: uid('3f0f0f00', 1),
    name,
    fullyQualifiedName: name,
    displayName: name,
    description: '',
    config: { storeStageStatus: false },
    ...parts,
  } as WorkflowDefinition);

export const trigger = (
  type: Type,
  config?: Record<string, unknown>,
  output: string[] = []
): TriggerObject => ({ type, config, output });

/** A periodic batch that is never scheduled, so nothing it holds ever runs. */
export const UNSCHEDULED_BATCH = trigger(
  Type.PeriodicBatchEntity,
  {
    entityTypes: ['table'],
    schedule: { scheduleTimeline: 'None' },
    batchSize: 10,
    filters: '{}',
  },
  ['relatedEntity', 'updatedBy']
);

export interface WorkflowServer {
  /** Every body the builder saved (`PUT /governance/workflowDefinitions`). */
  saves: WorkflowDefinition[];
}

/**
 * The workflow builder's reads for `definition`, and its save. A save answers
 * what the server stores, so a sink token comes back masked.
 */
export const serveWorkflow = (
  definition: WorkflowDefinition,
  { instances = [] }: { instances?: unknown[] } = {}
): WorkflowServer => {
  const server: WorkflowServer = { saves: [] };
  let current = definition;

  worker.use(
    http.get('/api/v1/governance/workflowDefinitions/name/:fqn', () =>
      HttpResponse.json(current)
    ),
    http.put('/api/v1/governance/workflowDefinitions', async ({ request }) => {
      const body = (await request.json()) as WorkflowDefinition;
      server.saves.push(body);
      current = JSON.parse(
        JSON.stringify(body).replace(
          /"token":"[^"]*"/g,
          `"token":"${SECRET_MASK}"`
        )
      );

      return HttpResponse.json(current);
    }),
    http.get('/api/v1/metadata/types/fields/workflowTriggerFields', () =>
      HttpResponse.json({ common: [], entitySpecific: {} })
    ),
    // The check node's condition builder: no custom properties, no tags to suggest.
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    http.get('/api/v1/governance/workflowInstances', () =>
      HttpResponse.json({
        data: instances,
        paging: { total: instances.length },
      })
    )
  );

  return server;
};

/** Opens a workflow in the builder as `user` (the admin by default), its canvas fitted to the view. */
export const openWorkflow = async (name: string, user?: User) => {
  await renderApp(`/workflows/${encodeURIComponent(name)}/workflow`, user);
  const fit = page.getByTestId('fit-view-button');

  await expect.element(fit, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(fit);
};

export const enterEditMode = async () => {
  await userEvent.click(page.getByTestId('edit-workflow-button'));

  await expect.element(page.getByTestId('save-workflow-button')).toBeVisible();
};

export const sidebar = () => page.getByTestId('node-config-sidebar');

/** Opens the config sidebar of the canvas node labelled `label`. */
export const openNode = async (label: string) => {
  await userEvent.click(
    page.getByCSS('.react-flow__node').filter({ hasText: label })
  );

  await expect.element(sidebar()).toBeVisible();
};

/** Saves the open node, then the workflow, and returns the saved body. */
export const saveNodeAndWorkflow = async (server: WorkflowServer) => {
  await userEvent.click(
    sidebar().getByTestId('save-node-configuration-button')
  );

  await expect.element(sidebar()).not.toBeInTheDocument();

  await userEvent.click(page.getByTestId('save-workflow-button'));

  await expect.poll(() => server.saves.length).toBe(1);
  await expect.element(page.getByTestId('edit-workflow-button')).toBeVisible();

  return server.saves[0];
};
