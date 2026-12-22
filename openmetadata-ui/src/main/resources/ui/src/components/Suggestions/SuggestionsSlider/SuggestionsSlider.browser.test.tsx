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
 * The bulk accept and reject on a table's suggestions slider, by what the
 * user may edit: playwright/e2e/Features/SuggestionsSliderPermissions.spec.ts.
 * A user sees them only when it may edit every field the selected
 * suggester's suggestions touch. Real Table page; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { Task } from '../../../rest/tasksAPI';
import {
  entityConfig,
  mountEntityPage,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { uid } from '../../../test/browser/fixtures/entities';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
} from '../../../test/browser/fixtures/personas';
import { TABLE_FQN } from '../../../test/browser/fixtures/table';
import { worker } from '../../../test/browser/msw';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const SUGGESTER = {
  id: uid('a7000005', 1),
  name: 'pw_suggester',
  type: 'user',
};

const suggestion = (index: number, payload: Record<string, unknown>): Task =>
  ({
    id: uid('a7000006', index),
    type: 'Suggestion',
    category: 'MetadataUpdate',
    status: 'Open',
    about: {
      id: uid('a7000007', 1),
      type: 'table',
      fullyQualifiedName: TABLE_FQN,
    },
    payload: { source: 'Agent', ...payload },
    createdBy: SUGGESTER,
  } as unknown as Task);

const DESCRIPTION = suggestion(1, {
  suggestionType: 'Description',
  fieldPath: 'description',
  suggestedValue: 'Suggested description for the table',
});

const TAG = suggestion(2, {
  suggestionType: 'Tag',
  fieldPath: 'tags',
  suggestedValue: JSON.stringify([
    {
      tagFQN: 'PersonalData.Personal',
      source: 'Classification',
      labelType: 'Manual',
      state: 'Suggested',
    },
  ]),
});

const VIEWER: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
};

const DESCRIPTION_EDITOR: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll, Operation.EditDescription],
  denied: [Operation.EditTags],
};

/** Serves `tasks` as the table's open suggestions. */
const serveSuggestions = (tasks: Task[]) =>
  worker.use(
    // The carousel avatar loads the suggester's profile picture.
    http.get(`/api/v1/users/name/${SUGGESTER.name}`, () =>
      HttpResponse.json({
        ...SUGGESTER,
        fullyQualifiedName: SUGGESTER.name,
        email: `${SUGGESTER.name}@open-metadata.org`,
      })
    ),
    http.get('/api/v1/tasks', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const data =
        params.get('type') === 'Suggestion' &&
        params.get('aboutEntity') === TABLE_FQN
          ? tasks
          : [];

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

/** Opens the table page as `persona` and selects the suggester's suggestions. */
const openSuggestions = async (persona: Persona, tasks: Task[]) => {
  serveSuggestions(tasks);
  await mountEntityPage(entityConfig('Table'), persona);
  const avatar = page.getByTestId(`avatar-carousel-item-${SUGGESTER.id}`);

  await expect.element(avatar, { timeout: scaled(30_000) }).toBeVisible();

  await userEvent.click(avatar);

  await expect.element(page.getByTestId('close-suggestion')).toBeVisible();

  return avatar;
};

const acceptAll = () => page.getByTestId('accept-all-suggestions');
const rejectAll = () => page.getByTestId('reject-all-suggestions');

describe('Suggestions slider bulk actions', suiteTimeout(90_000), () => {
  test(
    'an admin is offered bulk accept and reject for every suggestion type',
    async () => {
      await openSuggestions(ADMIN, [DESCRIPTION, TAG]);

      await expect.element(acceptAll()).toBeEnabled();
      await expect.element(rejectAll()).toBeEnabled();
    },
    scaled(90_000)
  );

  test(
    'a user who may edit nothing keeps the read-only view',
    async () => {
      const avatar = await openSuggestions(VIEWER, [DESCRIPTION, TAG]);

      await expect.element(acceptAll()).not.toBeInTheDocument();
      await expect.element(rejectAll()).not.toBeInTheDocument();
      await expect.element(avatar).toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'a user who may edit descriptions only cannot act on a mix with tags',
    async () => {
      await openSuggestions(DESCRIPTION_EDITOR, [DESCRIPTION, TAG]);

      await expect.element(acceptAll()).not.toBeInTheDocument();
      await expect.element(rejectAll()).not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'a user who may edit descriptions acts on description suggestions in bulk',
    async () => {
      await openSuggestions(DESCRIPTION_EDITOR, [DESCRIPTION]);

      await expect.element(acceptAll()).toBeVisible();
      await expect.element(rejectAll()).toBeVisible();
    },
    scaled(90_000)
  );
});
