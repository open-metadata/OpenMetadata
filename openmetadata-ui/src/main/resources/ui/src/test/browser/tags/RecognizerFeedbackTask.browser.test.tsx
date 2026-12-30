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
 * A recognizer feedback task on a tag's Tasks tab, seen by someone who does
 * not review it: the approve action is disabled, and the panel's feedback
 * links to the column the feedback is about. Filing, approving and rejecting
 * the task on the server is TagRecognizerFeedbackIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TaskCategory, TaskType } from '../../../generated/entity/tasks/task';
import { FeedbackType } from '../../../generated/type/recognizerFeedback';
import { entityConfig, EntityLike } from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, Persona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { serveTasks, taskOf } from '../tasks/taskServer';
import { personaOf, refOf, taskCard, taskPanel } from '../tasks/tasksTab';
import { scaled, suiteTimeout } from '../timeouts';
import { classificationOf, openTagPage, serveTagPage, tagOf } from './tagPage';

const CLASSIFICATION = classificationOf('PII', 1);
const TAG = tagOf(CLASSIFICATION, 'Sensitive', 1);
const REVIEWER = personaOf('pw_feedback_reviewer', 5);
const OUTSIDER = personaOf('pw_feedback_outsider', 6);

const TABLE = entityConfig('Table');
const ORDERS = TABLE.make() as EntityLike & { fullyQualifiedName: string };
const COLUMN_FQN = `${ORDERS.fullyQualifiedName}.created_at`;

const FEEDBACK_TASK = taskOf(
  1,
  {
    id: TAG.id,
    type: 'tag',
    name: TAG.name,
    fullyQualifiedName: TAG.fullyQualifiedName,
  },
  {
    name: `Recognizer feedback for ${TAG.name}`,
    category: TaskCategory.Review,
    type: TaskType.RecognizerFeedbackApproval,
    assignees: [refOf(REVIEWER)],
    createdBy: refOf(OUTSIDER),
    payload: {
      feedback: {
        entityLink: `<#E::table::${ORDERS.fullyQualifiedName}::columns::created_at>`,
        feedbackType: FeedbackType.FalsePositive,
        userComments: 'Created dates are not sensitive',
        createdAt: Date.UTC(2026, 0, 1),
      },
      recognizer: { recognizerName: 'pw_date_recognizer' },
    },
  }
);

const openTagTasks = async (persona: Persona) => {
  serveTagPage(TAG, CLASSIFICATION, persona);
  serveTasks([FEEDBACK_TASK], refOf(persona));
  await openTagPage(TAG, persona);
  await userEvent.click(page.getByTestId('activity_feed'));
  const tasksButton = page
    .getByTestId('global-setting-left-panel')
    .getByRole('button', { name: /tasks/i });

  await expect.element(tasksButton, { timeout: scaled(30_000) }).toBeVisible();

  await userEvent.click(tasksButton);
  await networkIdle();
};

describe(
  'Recognizer feedback on a tag’s Tasks tab',
  suiteTimeout(150_000),
  () => {
    test.each([
      ['an admin', ADMIN],
      ['a user it is not assigned to', OUTSIDER],
    ])('%s cannot approve it', async (_, persona) => {
      await openTagTasks(persona);

      await expect.element(taskCard(FEEDBACK_TASK)).toBeVisible();

      await userEvent.click(taskCard(FEEDBACK_TASK));

      await expect
        .element(taskPanel().getByTestId('glossary-task-action-primary'))
        .toBeDisabled();
    });

    test('the feedback links to the column it is about', async () => {
      await openTagTasks(ADMIN);
      const table = serveEntity<EntityLike>('tables', ORDERS);
      TABLE.serveExtras(table);
      await userEvent.click(taskCard(FEEDBACK_TASK));

      const feedback = taskPanel().getByTestId('feedback-approval-task');

      await expect.element(feedback).toHaveTextContent('Entity Link');
      await expect.element(feedback).toHaveTextContent('pw_date_recognizer');

      await userEvent.click(feedback.getByRole('link', { name: COLUMN_FQN }));

      await expect.poll(currentUrl).toBe(`/table/${ORDERS.fullyQualifiedName}`);
      await expect
        .element(page.getByTestId('entity-header-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(ORDERS.name);
    });
  }
);
