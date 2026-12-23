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
import { expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import { Operation } from '../../../generated/entity/policies/policy';
import { TaskCategory, TaskType } from '../../../generated/entity/tasks/task';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { DOMAINS, serveDomains } from '../../../test/browser/fixtures/domains';
import { named } from '../../../test/browser/fixtures/entities';
import { serveSearch } from '../../../test/browser/fixtures/paging';
import {
  DATA_CONSUMER,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderAiApp, renderApp } from '../../../test/browser/renderWithApp';
import {
  serveTasks,
  taskOf,
  userRef,
} from '../../../test/browser/tasks/taskServer';

it('titles an AI-mode asset once in its own header, without the Classic registry top bar, and returns to the registry', async () => {
  const skill = { ...named('forecast', 1, 'estate'), entityType: 'aiSkill' };
  useAppModeStore.getState().setMode(AI_APP_MODE);
  serveSearch('aiSkill', [skill]);
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(skill))
  );
  await renderApp(`/ai-registry/aiSkill/${skill.fullyQualifiedName}`);

  const assetTitle = page.getByRole('heading', {
    name: skill.displayName,
    level: 2,
  });

  await expect.element(assetTitle).toBeVisible();
  expect(assetTitle.elements()).toHaveLength(1);
  await expect
    .element(page.getByRole('heading', { name: 'AI Registry', exact: true }))
    .not.toBeInTheDocument();
  await expect
    .element(
      page.getByRole('combobox', {
        name: 'Search AI assets, skills, agents, models…',
      })
    )
    .not.toBeInTheDocument();
  await expect
    .element(page.getByRole('tab', { name: 'Skill Definition' }))
    .toBeVisible();

  await expect
    .element(
      page.getByRole('heading', { level: 2, name: 'Description', exact: true })
    )
    .toBeVisible();
  await expect
    .element(page.getByTestId('KnowledgePanel.DataProducts'))
    .toHaveTextContent('Data Products');

  const searchLabel = 'Search AI assets, skills, agents, models…';
  await page.getByRole('button', { name: searchLabel }).click();

  await expect
    .element(page.getByRole('combobox', { name: searchLabel }))
    .toHaveFocus();

  await userEvent.keyboard('{Escape}');

  const breadcrumb = page.getByTestId('breadcrumb');

  await expect.element(breadcrumb.getByText(skill.displayName)).toBeVisible();
  await expect.element(breadcrumb.getByText('estate')).toBeVisible();
  await expect
    .element(breadcrumb.getByRole('link', { name: 'estate' }))
    .not.toBeInTheDocument();

  await breadcrumb.getByRole('link', { name: 'AI Registry' }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent(/^\/ai-registry$/);
});

const basicReader = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewBasic],
};

const forbidden = () =>
  HttpResponse.json(
    { code: 403, message: 'Permission denied' },
    { status: 403 }
  );

it('opens a discoverable skill after a wildcard 403 without exposing its package', async () => {
  servePersona(basicReader);
  const skill = {
    ...named('forecast', 28),
    description: 'Forecast using published sales data.',
    instructions: '********',
    version: 0.2,
  };
  const table = { ...named('revenue', 29, 'sales'), type: 'table' };
  const agent = { ...named('analyst', 30), type: 'aiApplication' };
  const reads: string[][] = [];
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', ({ request }) => {
      const fields = (
        new URL(request.url).searchParams.get('fields') ?? ''
      ).split(',');
      reads.push(fields);

      return fields.some((field) =>
        ['*', 'files', 'instructions'].includes(field)
      )
        ? forbidden()
        : HttpResponse.json({
            ...skill,
            dataSources: fields.includes('dataSources') ? [table] : undefined,
            usedByAgents: fields.includes('usedByAgents') ? [agent] : undefined,
          });
    }),
    http.get('/api/v1/aiSkills/:id/versions', () =>
      HttpResponse.json({
        entityType: 'aiSkill',
        versions: [
          JSON.stringify(skill),
          JSON.stringify({ ...skill, version: 0.1 }),
        ],
      })
    ),
    http.get('/api/v1/aiSkills/:id/versions/0.1', () =>
      HttpResponse.json({
        ...skill,
        description: 'Earlier forecast.',
        version: 0.1,
      })
    )
  );
  await renderApp(
    `/ai-registry/aiSkill/${skill.fullyQualifiedName}/files`,
    basicReader.user
  );

  await expect
    .element(page.getByRole('heading', { name: skill.displayName }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: table.displayName }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: agent.displayName }))
    .toBeVisible();
  expect(reads).toEqual([
    ['*'],
    expect.arrayContaining(['usedByAgents', 'dataSources']),
  ]);
  await expect
    .element(page.getByText('Instructions', { exact: true }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByText('Files', { exact: true }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByText(skill.instructions, { exact: true }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByRole('button', { name: /edit |submit for review/i }))
    .not.toBeInTheDocument();

  await page.getByRole('button', { name: 'Actions', exact: true }).click();

  await expect
    .element(page.getByRole('menuitem', { name: 'Version History' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('menuitem', { name: /edit|delete/i }))
    .not.toBeInTheDocument();

  await page.getByRole('menuitem', { name: 'Version History' }).click();
  await page.getByTestId('version-entry-v0.1').click();

  await expect.element(page.getByText('Earlier forecast.')).toBeVisible();
  await expect
    .element(page.getByText('Instructions', { exact: true }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByText('Files', { exact: true }))
    .not.toBeInTheDocument();
});

it('shows access denied when the basic registry read is also forbidden', async () => {
  const reads: string[] = [];
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', ({ request }) => {
      reads.push(new URL(request.url).searchParams.get('fields') ?? '');

      return forbidden();
    })
  );
  await renderApp('/ai-registry/aiSkill/private-skill');

  await expect
    .element(page.getByText('Access Denied', { exact: true }))
    .toBeVisible();
  expect(reads).toEqual(['*', expect.stringContaining('dataSources')]);
});

const privateSkill = { ...named('restricted-skill', 7), type: 'aiSkill' };
const limitedReviewer = {
  user: DATA_CONSUMER.user,
  allowed: [],
  allowedOn: { task: [Operation.ResolveTask] },
};
const reviewTask = taskOf(8, privateSkill, {
  category: TaskCategory.Approval,
  type: TaskType.RequestApproval,
  assignees: [userRef(limitedReviewer.user)],
  payload: {},
});
const privateAssetPath = `/ai-registry/aiSkill/${privateSkill.fullyQualifiedName}`;
const reviewPath = `${privateAssetPath}/activity_feed/tasks?taskId=${reviewTask.id}`;

it.each([
  ['Classic', renderApp],
  ['AI', renderAiApp],
] as const)(
  'lets a restricted reviewer decide only the linked task in %s mode',
  async (_mode, renderMode) => {
    servePersona(limitedReviewer);
    const server = serveTasks([reviewTask], userRef(limitedReviewer.user));
    const assetReads: string[] = [];
    worker.use(
      http.get('/api/v1/aiSkills/name/:fqn', ({ request }) => {
        assetReads.push(new URL(request.url).searchParams.get('fields') ?? '');

        return forbidden();
      })
    );
    await renderMode(reviewPath, limitedReviewer.user);

    const panel = page.getByTestId('task-detail-panel');

    await expect.element(panel.getByTestId('task-about-link')).toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Skill Definition' }))
      .not.toBeInTheDocument();

    await panel.getByRole('button', { name: 'Approve', exact: true }).click();

    await expect
      .poll(() => server.resolved.map(({ id }) => id))
      .toEqual([reviewTask.id]);
    expect(assetReads).toEqual(['*', expect.stringContaining('dataSources')]);
    expect(
      server.lists.filter(
        (params) => params.has('aboutEntityIds') || params.has('aboutEntity')
      )
    ).toHaveLength(0);
  }
);

it.each([
  ['task id', { ...reviewTask, id: privateSkill.id }],
  [
    'asset type',
    { ...reviewTask, about: { ...privateSkill, type: 'promptTemplate' } },
  ],
  [
    'asset name',
    {
      ...reviewTask,
      about: { ...privateSkill, fullyQualifiedName: 'another-skill' },
    },
  ],
  ['task permission', undefined],
])(
  'keeps a restricted deep link denied for a different %s',
  async (_reason, task) => {
    servePersona(DATA_CONSUMER);
    const server = serveTasks([], userRef(DATA_CONSUMER.user));
    let taskReads = 0;
    worker.use(
      http.get('/api/v1/aiSkills/name/:fqn', forbidden),
      http.get(`/api/v1/tasks/${reviewTask.id}`, () => {
        taskReads++;

        return task ? HttpResponse.json(task) : forbidden();
      })
    );
    await renderApp(reviewPath, DATA_CONSUMER.user);

    await expect
      .element(page.getByText('Access Denied', { exact: true }))
      .toBeVisible();
    expect(taskReads).toBe(1);
    await expect
      .element(page.getByTestId('task-detail-panel'))
      .not.toBeInTheDocument();

    await networkIdle();

    expect(server.created).toHaveLength(0);
    expect(server.resolved).toHaveLength(0);
  }
);

it.each([
  [`/activity_feed?taskId=${reviewTask.id}`, 403],
  ['/activity_feed/tasks?taskId=TASK-00008', 403],
  [`/activity_feed/tasks?taskId=${reviewTask.id}`, 404],
])('does not request a task for %s after an asset %i', async (path, status) => {
  let taskReads = 0;
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () =>
      HttpResponse.json({}, { status })
    ),
    http.get('/api/v1/tasks/:id', () => {
      taskReads++;

      return forbidden();
    })
  );
  await renderApp(privateAssetPath + path);

  await expect
    .element(
      page.getByText(status === 403 ? 'Access Denied' : 'Page Not Found', {
        exact: true,
      })
    )
    .toBeVisible();
  expect(taskReads).toBe(0);
});

it('keeps permitted catalog edits available without opening the masked skill package', async () => {
  servePersona({
    ...basicReader,
    allowed: [Operation.ViewBasic, Operation.EditDisplayName],
  });
  let skill = {
    ...named('forecast', 31),
    instructions: '********',
    version: 0.2,
  };
  const writes: unknown[] = [];
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', ({ request }) =>
      new URL(request.url).searchParams.get('fields') === '*'
        ? forbidden()
        : HttpResponse.json(skill)
    ),
    http.patch('/api/v1/aiSkills/:id', async ({ request }) => {
      writes.push(await request.json());
      skill = { ...skill, displayName: 'Seasonal forecast', version: 0.3 };

      return HttpResponse.json(skill);
    })
  );
  await renderApp(
    `/ai-registry/aiSkill/${skill.fullyQualifiedName}`,
    basicReader.user
  );
  await page.getByRole('button', { name: 'Actions', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Edit', exact: true }).click();
  const dialog = page.getByRole('dialog');

  await expect
    .element(dialog.getByRole('button', { name: /Asset Type/i }))
    .toHaveTextContent(/AI Skill/);

  await dialog
    .getByRole('textbox', { name: 'Name', exact: true })
    .fill('Seasonal forecast');
  await dialog.getByRole('button', { name: 'Continue' }).click();

  await expect.element(dialog.getByText('Seasonal forecast')).toBeVisible();
  await expect
    .element(dialog.getByText(skill.instructions, { exact: true }))
    .not.toBeInTheDocument();

  await dialog.getByRole('button', { name: 'Save', exact: true }).click();

  await expect
    .element(page.getByRole('heading', { name: 'Seasonal forecast', level: 2 }))
    .toBeVisible();
  expect(writes).toEqual([
    [{ op: 'replace', path: '/displayName', value: 'Seasonal forecast' }],
  ]);
  await expect
    .element(page.getByText(skill.instructions, { exact: true }))
    .not.toBeInTheDocument();
});

it('opens the catalog metadata of a restricted application from its runs deep link', async () => {
  servePersona(basicReader);
  const app = {
    ...named('assistant', 32),
    applicationType: 'Agent',
    description: 'Sales assistant',
  };
  worker.use(
    http.get('/api/v1/aiApplications/name/:fqn', ({ request }) =>
      new URL(request.url).searchParams.get('fields') === '*'
        ? forbidden()
        : HttpResponse.json(app)
    )
  );
  await renderApp(
    `/ai-registry/aiApplication/${app.fullyQualifiedName}/runs`,
    basicReader.user
  );

  await expect.element(page.getByText(app.description)).toBeVisible();
  await expect
    .element(page.getByRole('tab', { name: 'Overview' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('tab', { name: 'Runs' }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByRole('tab', { name: 'Performance' }))
    .not.toBeInTheDocument();
});

it('shows only the skill relationships returned for the reader and selected revision', async () => {
  servePersona(DATA_CONSUMER);
  const agent = {
    id: 'agent',
    name: 'Analyst',
    fullyQualifiedName: 'estate.Analyst',
    type: 'aiApplication',
  };
  const table = {
    id: 'table',
    name: 'warehouse.sales.Revenue',
    fullyQualifiedName: 'warehouse.sales.Revenue',
    type: 'table',
  };
  const latest = {
    ...named('forecast', 1),
    instructions: 'Current instructions',
    files: [{ path: 'queries/report.sql', kind: 'Script' }],
    source: {
      type: 'Git',
      repo: 'https://github.com/acme/skills',
      path: 'forecast/',
      ref: 'release-2',
      license: 'Internal',
    },
    usedByAgents: [agent],
    dataSources: [table],
    version: 0.2,
  };
  const old = {
    ...latest,
    instructions: 'Old instructions',
    source: { type: 'Managed' },
    usedByAgents: null,
    dataSources: null,
    files: null,
    version: 0.1,
  };
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(latest)),
    http.get('/api/v1/aiSkills/:id/versions', () =>
      HttpResponse.json({
        entityType: 'aiSkill',
        versions: [latest, old].map((v) => JSON.stringify(v)),
      })
    ),
    http.get('/api/v1/aiSkills/:id/versions/0.1', () => HttpResponse.json(old))
  );
  await renderApp('/ai-registry/aiSkill/forecast', DATA_CONSUMER.user);

  await expect
    .element(page.getByRole('link', { name: 'warehouse.sales.Revenue' }))
    .toHaveAttribute('href', '/table/warehouse.sales.Revenue');

  await expect
    .element(
      page.getByText(
        'What the skill is, when agents load it, and what it can touch'
      )
    )
    .toBeVisible();
  await expect
    .element(page.getByText('https://github.com/acme/skills/forecast/'))
    .toBeVisible();
  expect(
    page
      .getByRole('link', { name: 'https://github.com/acme/skills/forecast/' })
      .query()
  ).toBeNull();
  await expect
    .element(page.getByText('release-2', { exact: true }))
    .toBeVisible();
  await expect.element(page.getByText(/2 files · SKILL.md/i)).toBeVisible();

  await page.getByRole('tab', { name: /^Files/i }).click();

  await expect
    .element(page.getByRole('heading', { name: 'SKILL.md' }))
    .toBeVisible();
  await expect.element(page.getByText(latest.instructions)).toBeVisible();

  await page.getByRole('tab', { name: 'Skill Definition' }).click();

  const consumer = page.getByRole('link', { name: 'Analyst' });

  await expect
    .element(consumer)
    .toHaveAttribute('href', '/ai-registry/aiApplication/estate.Analyst');

  await page.getByRole('tab', { name: /Used by/i }).click();

  await expect.element(consumer).toBeVisible();
  await expect
    .element(
      page.getByRole('gridcell', { name: 'AI Application', exact: true })
    )
    .toBeVisible();

  await page.getByRole('button', { name: 'Version history' }).click();
  await page.getByTestId('version-entry-v0.1').click();

  await expect
    .element(page.getByText('Read-only', { exact: true }))
    .toBeVisible();
  await expect.element(consumer).not.toBeInTheDocument();

  await page.getByRole('tab', { name: 'Skill Definition' }).click();

  await expect.element(page.getByText(old.instructions)).toBeVisible();
  expect(
    page.getByText('Source', { exact: true }).element().closest('dt')
      ?.nextElementSibling?.textContent
  ).toBe('AI Registry');
  await expect
    .element(page.getByRole('link', { name: 'warehouse.sales.Revenue' }))
    .not.toBeInTheDocument();

  await page.getByRole('button', { name: 'Back to latest' }).click();

  await expect.element(consumer).toBeVisible();
});

it('patches just the description with the version opened in the editor', async () => {
  const skill = {
    ...named('forecast', 1),
    fullyQualifiedName: 'forecast',
    instructions: 'Use the warehouse.',
    description: 'Previous description',
    version: 1.2,
  };
  let saved = skill;
  const writes: Array<{ version: string | null; body: unknown }> = [];
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(saved)),
    http.patch('/api/v1/aiSkills/:id', async ({ request }) => {
      writes.push({
        version: request.headers.get('If-Match'),
        body: await request.json(),
      });
      saved = { ...skill, description: 'Revised forecast', version: 1.3 };

      return HttpResponse.json(saved);
    })
  );
  await renderApp('/ai-registry/aiSkill/forecast');
  await page
    .getByRole('button', { name: 'Edit Description', exact: true })
    .click();
  await page
    .getByRole('textbox', { name: 'Description' })
    .fill('Revised forecast');
  await page.getByRole('button', { name: 'Save', exact: true }).click();

  await expect
    .element(page.getByText('Revised forecast', { exact: true }))
    .toBeVisible();
  await expect
    .poll(() => writes)
    .toEqual([
      {
        version: 'W/"1.2"',
        body: [
          { op: 'replace', path: '/description', value: 'Revised forecast' },
        ],
      },
    ]);
});

it('opens the selected run’s data and checks, performance and current contract', async () => {
  const app = {
    ...named('copilot', 1),
    applicationType: 'Copilot',
    modelConfigurations: [],
    performanceMetrics: { totalExecutions: 128 },
  };
  const runs = ['first', 'second'].map((id, index) => ({
    id,
    agentId: app.id,
    timestamp: 1700000000000 + index,
    status: 'Success',
    dataAccessed: [
      {
        accessType: 'Read',
        dataSource: {
          id: 'table',
          type: 'table',
          name: id + '-orders',
          fullyQualifiedName: 'sales.' + id + '-orders',
        },
      },
    ],
    complianceChecks: [{ checkName: id + ' audit', passed: true }],
  }));
  worker.use(
    http.get('/api/v1/aiApplications/name/:fqn', () => HttpResponse.json(app)),
    http.get('/api/v1/agentExecutions', ({ request }) =>
      HttpResponse.json({
        data:
          new URL(request.url).searchParams.get('agentId') === app.id
            ? runs
            : [],
      })
    ),
    http.get('/api/v1/dataContracts/entity', () =>
      HttpResponse.json({
        ...named('retention', 2),
        displayName: 'Retention agreement',
      })
    )
  );
  await renderApp('/ai-registry/aiApplication/copilot/runs');
  await page.getByRole('button', { name: 'Actions', exact: true }).click();

  await expect
    .element(
      page.getByRole('menuitem', { name: 'Compliance in AI Governance' })
    )
    .not.toBeInTheDocument();

  await userEvent.keyboard('{Escape}');

  // Newest run first, so the later "second" run opens on arrival.
  await expect
    .element(page.getByRole('link', { name: 'second-orders' }))
    .toBeVisible();

  await page.getByRole('option', { name: /first/ }).click();

  await expect
    .element(page.getByRole('link', { name: 'first-orders' }))
    .toHaveAttribute('href', '/table/sales.first-orders');
  await expect.element(page.getByText('first audit')).toBeVisible();

  await page.getByRole('button', { name: 'Previous run' }).click();

  await expect
    .element(page.getByRole('option', { name: /second/ }))
    .toHaveAttribute('aria-selected', 'true');

  await page.getByRole('tab', { name: 'Performance' }).click();

  await expect.element(page.getByText('128', { exact: true })).toBeVisible();

  await page.getByRole('tab', { name: 'Contract' }).click();

  await expect.element(page.getByText('Retention agreement')).toBeVisible();
});

it('votes on a prompt template', async () => {
  const prompt = { ...named('forecast', 1), templateContent: 'Forecast' };
  let votes = { upVotes: 0, downVotes: 0, upVoters: [], downVoters: [] };
  const requests: unknown[] = [];
  serveSearch('promptTemplate', []);
  worker.use(
    http.get('/api/v1/promptTemplates/name/:fqn', () =>
      HttpResponse.json({ ...prompt, votes })
    ),
    http.put('/api/v1/promptTemplates/:id/vote', async ({ request }) => {
      requests.push(await request.json());
      votes = { ...votes, upVotes: 1 };

      return HttpResponse.json({});
    })
  );
  await renderApp('/ai-registry/promptTemplate/forecast');
  const upVote = page.getByTestId('up-vote-btn');

  await expect.element(upVote).toHaveTextContent('0');

  await upVote.click();

  await expect.element(upVote).toHaveTextContent('1');
  expect(requests).toEqual([{ updatedVoteType: 'votedUp' }]);
});

it('follows a skill and soft deletes it only after confirmation', async () => {
  const skill = {
    ...named('forecast', 1),
    instructions: 'Review the forecast',
  };
  let followers: Array<{ id: string; type: string }> = [];
  const deletes: string[] = [];
  serveSearch('aiSkill', []);
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () =>
      HttpResponse.json({ ...skill, followers })
    ),
    http.put('/api/v1/aiSkills/:id/followers', async ({ request }) => {
      const id = await request.json();
      followers = [{ id: String(id), type: 'user' }];

      return HttpResponse.json({});
    }),
    http.delete('/api/v1/aiSkills/:id', ({ request }) => {
      deletes.push(new URL(request.url).search);

      return HttpResponse.json({ version: 1.3 });
    })
  );
  await renderApp('/ai-registry/aiSkill/forecast');
  await page.getByRole('button', { name: 'Follow', exact: true }).click();

  await expect
    .element(page.getByRole('button', { pressed: true, name: /un.?follow/i }))
    .toBeVisible();

  await page.getByRole('button', { name: 'Actions', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Delete', exact: true }).click();

  await expect.element(page.getByTestId('delete-modal')).toBeVisible();
  expect(deletes).toHaveLength(0);

  await page.getByTestId('confirm-button').click();

  await expect.poll(() => deletes.length).toBe(1);
  expect(new URLSearchParams(deletes[0]).get('hardDelete')).toBe('false');
  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent(/^\/ai-registry$/);
});

it('adds a domain from the header picker with one versioned patch', async () => {
  const skill = {
    ...named('forecast', 1),
    fullyQualifiedName: 'forecast',
    instructions: 'Use the warehouse.',
    version: 1.2,
  };
  let saved: Record<string, unknown> = skill;
  const writes: Array<{ version: string | null; body: unknown }> = [];
  serveDomains();
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(saved)),
    http.patch('/api/v1/aiSkills/:id', async ({ request }) => {
      writes.push({
        version: request.headers.get('If-Match'),
        body: await request.json(),
      });
      saved = { ...skill, domains: [DOMAINS[0]], version: 1.3 };

      return HttpResponse.json(saved);
    })
  );
  await renderApp('/ai-registry/aiSkill/forecast');
  await page.getByRole('button', { name: 'Add Domains' }).click();
  await page.getByText(DOMAINS[0].displayName ?? '').click();
  await page.getByRole('button', { name: /^Apply/ }).click();

  await expect
    .element(
      page
        .getByTestId('header-property-domains')
        .getByText(DOMAINS[0].displayName ?? '')
    )
    .toBeVisible();
  expect(writes).toHaveLength(1);
  expect(writes[0].version).toBe('W/"1.2"');
  expect(writes[0].body).toEqual([
    {
      op: 'add',
      path: '/domains',
      value: [
        expect.objectContaining({
          id: DOMAINS[0].id,
          type: 'domain',
          fullyQualifiedName: DOMAINS[0].fullyQualifiedName,
        }),
      ],
    },
  ]);
});

it('lists an MCP server’s tools with their category, risk and calls', async () => {
  const server = {
    ...named('tickets', 1),
    serverType: 'Custom',
    tools: [
      {
        name: 'classify_ticket',
        displayName: 'Classify ticket',
        description: 'Sorts a support ticket by topic.',
        toolCategory: 'DataOperation',
        riskLevel: 'High',
        usageCount: 1812,
      },
      { name: 'draft_reply' },
    ],
  };
  worker.use(
    http.get('/api/v1/mcpServers/name/:fqn', () => HttpResponse.json(server))
  );
  await renderApp('/ai-registry/mcpServer/tickets/tools');
  const tools = page.getByRole('grid', { name: 'Tools' });
  const classify = tools.getByRole('row', { name: /Classify ticket/ });

  await expect.element(classify).toHaveTextContent('Sorts a support ticket');
  await expect.element(classify).toHaveTextContent('Data');
  await expect.element(classify).toHaveTextContent('High');
  await expect.element(classify).toHaveTextContent('1,812');
  await expect
    .element(tools.getByRole('row', { name: /draft_reply/ }))
    .toHaveTextContent('—');
});
