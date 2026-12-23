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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { LabelType, State, TagSource } from '../../generated/type/tagLabel';
import {
  openPicker,
  saveDescription,
} from '../../test/browser/entity-matrix/entityMatrix';
import { many, named } from '../../test/browser/fixtures/entities';
import { serveEntity } from '../../test/browser/fixtures/entityPage';
import { worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { describeClientPagedTable } from '../../test/browser/paginationContract';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const PIPELINE_FQN = 'pw_airflow.pw_pipeline';
const tasks = many(20, (i) => ({
  name: `pw_task_${String(i).padStart(2, '0')}`,
  displayName: `PW Task ${String(i).padStart(2, '0')}`,
  fullyQualifiedName: `${PIPELINE_FQN}.pw_task_${i}`,
}));
const pipeline = {
  ...named('pipeline', 1),
  name: 'pw_pipeline',
  fullyQualifiedName: PIPELINE_FQN,
  service: {
    id: '00000000-0000-4000-8000-0000000000d1',
    type: 'pipelineService',
    name: 'pw_airflow',
    fullyQualifiedName: 'pw_airflow',
  },
  serviceType: 'Airflow',
  tasks,
  owners: [],
  tags: [],
  domains: [],
  dataProducts: [],
  followers: [],
  version: 0.1,
};

// Replaces Pagination.spec.ts › "Pipeline Tasks normal pagination" and
// "should display at most pageSize rows on each page and total matches".
describeClientPagedTable({
  name: 'Pipeline › Tasks',
  url: `/pipeline/${PIPELINE_FQN}?pageSize=15`,
  tableTestId: 'task-table',
  totalRows: 20,
  rowLabel: (i) => tasks[i].displayName,
  setup: () =>
    worker.use(
      http.get('/api/v1/pipelines/name/:fqn', () => HttpResponse.json(pipeline))
    ),
});

const SENSITIVE = {
  tagFQN: 'PII.Sensitive',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};
// Stored out of name order, so sorting by Name moves every row.
const unsortedTasks = ['task_c', 'task_a', 'task_b'].map((name) => ({
  name,
  displayName: name,
  fullyQualifiedName: `${PIPELINE_FQN}.${name}`,
  description: `${name} description`,
  tags: name === 'task_c' ? [] : [SENSITIVE],
}));

const taskTable = () => page.getByTestId('task-table');
const taskRow = (name: string) =>
  taskTable().getByCSS(`tbody > tr[data-row-key="${name}"]`);
const editDescription = (name: string) =>
  taskRow(name).getByTestId('description').first().getByTestId('edit-button');
const rowNames = () =>
  Array.from(
    taskTable()
      .element()
      .querySelectorAll<HTMLElement>('tbody > tr[data-row-key]')
  )
    .filter((row) => row.offsetParent !== null)
    .map((row) => row.dataset.rowKey);

const openTasks = async () => {
  const server = serveEntity('pipelines', {
    ...pipeline,
    tasks: unsortedTasks,
  });
  await renderApp(`/pipeline/${PIPELINE_FQN}`);

  await expect
    .element(taskRow('task_c'), { timeout: scaled(90_000) })
    .toBeVisible();

  await networkIdle();

  return server;
};

// Issue 39905: the table's sort and tag filter reorder rows, and a save must
// still land on the task that was edited.
describe('Pipeline › Tasks description edit', suiteTimeout(150_000), () => {
  test('after sorting by name, saves to the edited task', async () => {
    const server = await openTasks();

    await userEvent.click(page.getByRole('columnheader', { name: 'Name' }));

    await expect.poll(rowNames).toEqual(['task_a', 'task_b', 'task_c']);

    await saveDescription(editDescription('task_a'), 'Edited');

    await expect
      .poll(() => server.patches)
      .toEqual([
        [
          {
            op: 'replace',
            path: '/tasks/1/description',
            value: '<p>Edited</p>',
          },
        ],
      ]);
  });

  test('under a tag filter, saves only the description of the edited task', async () => {
    const server = await openTasks();

    await openPicker(
      page
        .getByRole('columnheader', { name: 'Tags' })
        .getByTestId('filter-trigger'),
      page.getByTestId('drop-down-menu')
    );
    await userEvent.click(
      page.getByTestId('drop-down-menu').getByText('PII Sensitive')
    );
    await userEvent.keyboard('{Escape}');

    await expect.poll(rowNames).toEqual(['task_a', 'task_b']);

    await saveDescription(editDescription('task_b'), 'Edited');

    // A filtered row carries `children`, which the server rejects on a task.
    await expect
      .poll(() => server.patches)
      .toEqual([
        [
          {
            op: 'replace',
            path: '/tasks/2/description',
            value: '<p>Edited</p>',
          },
        ],
      ]);
  });
});
