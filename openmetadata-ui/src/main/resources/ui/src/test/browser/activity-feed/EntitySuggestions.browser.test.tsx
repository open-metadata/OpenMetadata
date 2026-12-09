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
 * playwright/e2e/Features/EntitySuggestions.spec.ts: an agent's description
 * suggestion on an asset shows in the header's suggestion carousel, and
 * accepting it resolves the task with the suggested text and shows the new
 * description without a reload, on every asset page with the data assets
 * header (the data product and glossary term pages have their own and stay in
 * Playwright). That approving a
 * description suggestion writes it to each entity type is
 * TaskEntityTypeResolutionIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ResolveTask } from '../../../generated/api/tasks/resolveTask';
import { TaskStatus, TaskType } from '../../../generated/entity/tasks/task';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  EntityLike,
  ENTITY_LABELS,
  mountEntityPage,
  PageConfig,
} from '../entity-matrix/entityMatrix';
import {
  API_COLLECTION,
  DATABASE,
  SCHEMA,
  serveEmptyLists,
} from '../fixtures/hierarchy';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { scaled, suiteTimeout } from '../timeouts';

/** Container pages the entity matrix does not cover; their lists are empty. */
const CONTAINERS: Record<string, PageConfig> = {
  Database: {
    url: `/database/${DATABASE.fullyQualifiedName}`,
    endpoint: 'databases',
    make: () => DATABASE as EntityLike,
    serveExtras: () => serveEmptyLists(['/api/v1/databaseSchemas']),
  },
  DatabaseSchema: {
    url: `/databaseSchema/${SCHEMA.fullyQualifiedName}`,
    endpoint: 'databaseSchemas',
    make: () => SCHEMA as EntityLike,
    serveExtras: () =>
      serveEmptyLists(['/api/v1/tables', '/api/v1/storedProcedures']),
  },
  ApiCollection: {
    url: `/apiCollection/${API_COLLECTION.fullyQualifiedName}`,
    endpoint: 'apiCollections',
    make: () => API_COLLECTION as EntityLike,
    serveExtras: () => serveEmptyLists(['/api/v1/apiEndpoints']),
  },
};

const PAGES: [string, PageConfig][] = [
  ...ENTITY_LABELS.map((label): [string, PageConfig] => [
    label,
    entityConfig(label),
  ]),
  ...Object.entries(CONTAINERS),
];

describe('Accepting a description suggestion', suiteTimeout(300_000), () => {
  test.each(PAGES)(
    'on a %s updates the page without a reload',
    async (label, config) => {
      const entity = config.make() as EntityLike & {
        fullyQualifiedName?: string;
      };
      const suggested = `Suggested ${label} description`;
      const suggestion = taskOf(
        1,
        {
          id: entity.id,
          // The page's route is `/<entityType>/<fqn>`.
          type: config.url.split('/')[1],
          name: entity.name,
          fullyQualifiedName: entity.fullyQualifiedName,
        },
        {
          type: TaskType.Suggestion,
          assignees: [userRef(ADMIN.user)],
          payload: {
            source: 'Agent',
            suggestionType: 'Description',
            fieldPath: 'description',
            suggestedValue: suggested,
          },
        }
      );
      queryClient.clear();
      const tasks = serveTasks([suggestion]);
      const { server } = await mountEntityPage(config, ADMIN);
      // The server applies an approved suggestion to the entity.
      worker.use(
        http.post('/api/v1/tasks/:id/resolve', async ({ request, params }) => {
          const body = (await request.json()) as ResolveTask;
          tasks.resolved.push({ id: String(params.id), body });
          server.replace({ ...server.current(), description: body.newValue });

          return HttpResponse.json({
            ...suggestion,
            status: TaskStatus.Approved,
          });
        })
      );
      const card = page.getByTestId('suggested-SuggestDescription-card');

      await expect
        .element(page.getByTestId(/^avatar-carousel-item-/), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      await userEvent.click(page.getByTestId(/^avatar-carousel-item-/));

      await expect.element(card).toBeVisible();

      await userEvent.click(page.getByTestId('accept-suggestion'));

      await expect.element(card).not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('asset-description-container'))
        .toHaveTextContent(suggested);

      expect(tasks.resolved).toEqual([
        {
          id: suggestion.id,
          body: expect.objectContaining({
            resolutionType: 'Approved',
            newValue: suggested,
          }),
        },
      ]);
    }
  );
});
