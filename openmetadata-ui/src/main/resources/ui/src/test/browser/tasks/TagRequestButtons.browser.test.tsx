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
 * #39893: a user who may view an asset and create tasks, but not edit its
 * tags, can still ask for tags. The Tags section shows Request tags and the
 * conversation button without the edit button, and Request tags opens the
 * Create Task form. A soft-deleted asset and a version page show none of them.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
} from '../entity-matrix/entityMatrix';
import { DATA_CONSUMER, Persona, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveTasks } from './taskServer';

const TABLE = entityConfig('Table');
const base = TABLE.make() as EntityLike & {
  fullyQualifiedName: string;
  version?: number;
};

/** May view everything and create tasks, but has no EditTags. */
const TAG_REQUESTER: Persona = {
  user: {
    ...DATA_CONSUMER.user,
    id: '0a8f0c1e-0000-4000-8000-0000000000f7',
    name: 'pw_tag_requester',
    displayName: 'PW Tag Requester',
    fullyQualifiedName: 'pw_tag_requester',
    email: 'pw_tag_requester@open-metadata.org',
  },
  allowed: [Operation.ViewAll, Operation.CreateTask],
  allowedOn: {
    task: [Operation.Create],
    conversation: [Operation.Create],
  },
};

const tagsSection = () =>
  page.getByTestId('KnowledgePanel.Tags').getByTestId('tags-container');

const openTable = (patch: Partial<EntityLike> = {}) =>
  mountEntityPage(
    { ...TABLE, make: () => ({ ...base, ...patch } as EntityLike) },
    TAG_REQUESTER
  );

describe('Tag request buttons without EditTags', suiteTimeout(150_000), () => {
  test('the Tags section offers Request tags and the conversation, not edit', async () => {
    await openTable();

    await expect
      .element(tagsSection().getByTestId('request-entity-tags'))
      .toBeVisible();
    await expect.element(tagsSection().getByTestId('tag-thread')).toBeVisible();
    await expect
      .element(tagsSection().getByTestId('edit-button'))
      .not.toBeInTheDocument();
  });

  test('Request tags opens the Create Task page', async () => {
    serveTasks([]);
    await openTable();

    await userEvent.click(tagsSection().getByTestId('request-entity-tags'));

    await expect
      .element(page.getByTestId('form-container'), { timeout: scaled(30_000) })
      .toBeVisible();
    await expect
      .element(page.getByTestId('title').getByRole('textbox'))
      .toHaveValue(`Request tags for table ${base.name}`);
  });

  test('a soft-deleted table shows none of the buttons', async () => {
    await openTable({ deleted: true });

    await expect.element(page.getByTestId('deleted-badge')).toBeVisible();
    await expect.element(tagsSection()).toBeVisible();

    await networkIdle();

    for (const testId of ['request-entity-tags', 'tag-thread', 'edit-button']) {
      await expect
        .element(tagsSection().getByTestId(testId))
        .not.toBeInTheDocument();
    }
  });

  test('a version page shows none of the buttons', async () => {
    const version = { ...base, version: 0.1 };
    worker.use(
      http.get('/api/v1/tables/name/:fqn', () => HttpResponse.json(version)),
      http.get('/api/v1/tables/:id/versions', () =>
        HttpResponse.json({
          entityType: 'table',
          versions: [JSON.stringify(version)],
        })
      ),
      http.get('/api/v1/tables/:id/versions/:version', () =>
        HttpResponse.json(version)
      )
    );
    servePersona(TAG_REQUESTER, () => version);

    await renderApp(
      `/table/${base.fullyQualifiedName}/versions/0.1`,
      TAG_REQUESTER.user
    );

    // The version page has its own right panel, with no widget grid.
    const rightPanel = page.getByTestId('entity-right-panel');

    await expect
      .element(rightPanel.getByTestId('tags-container'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await networkIdle();

    for (const testId of ['request-entity-tags', 'tag-thread', 'edit-button']) {
      await expect
        .element(rightPanel.getByTestId(testId))
        .not.toBeInTheDocument();
    }
  });
});
