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
import { expect, it, onTestFinished } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import NavBar from '../../../components/NavBar/NavBar';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { serveDomains } from '../../../test/browser/fixtures/domains';
import { named } from '../../../test/browser/fixtures/entities';
import { serveSearch } from '../../../test/browser/fixtures/paging';
import { serveConcurrentApprovalTasks } from '../../../test/browser/fixtures/registryReviewTasks';
import { ADMIN_USER } from '../../../test/browser/fixtures/user';
import { worker } from '../../../test/browser/msw';
import { renderApp } from '../../../test/browser/renderWithApp';
import { formatDate } from '../../../utils/date-time/DateTimeUtils';

const sorts = (queries: URL[]) =>
  queries.map(
    ({ searchParams }) =>
      `${searchParams.get('sort_field')}:${searchParams.get('sort_order')}`
  );

it('retains the filtered registry URL across views and opens the selected skill and its package files', async () => {
  const skill = {
    ...named('skill', 1),
    name: 'SQL Analyst',
    displayName: 'SQL Analyst',
    fullyQualifiedName: 'sales.SQL Analyst',
    entityType: 'aiSkill',
    instructions: 'Use the reporting schema.',
    entityStatus: 'Approved',
    files: [
      {
        path: 'references/guide.md',
        kind: 'Reference',
        content: 'Every report uses UTC.',
      },
    ],
  };
  const calls = serveSearch('aiSkill', [skill]);
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(skill))
  );
  await renderApp('/ai-registry?type=aiSkill&status=Approved');
  const asset = page.getByRole('link', { name: 'SQL Analyst' });

  await expect.element(asset).toBeVisible();
  expect(calls.at(-1)?.searchParams.get('index')).toBe('aiSkill');

  const filter = JSON.parse(
    calls.at(-1)?.searchParams.get('query_filter') ?? '{}'
  );

  expect(filter.query.bool.filter[0].bool.should[0].bool.should).toContainEqual(
    {
      term: { entityStatus: 'Approved' },
    }
  );

  await page.getByLabelText('Grid', { exact: true }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('view=cards');

  await page.getByLabelText('Status board', { exact: true }).click();

  await expect
    .element(page.getByRole('heading', { name: 'Approved' }))
    .toBeVisible();

  await asset.click();

  await expect
    .element(page.getByRole('heading', { name: 'SQL Analyst' }))
    .toBeVisible();
  await expect
    .element(page.getByText('Use the reporting schema.'))
    .toBeVisible();

  await page.getByRole('tab', { name: 'Files' }).click();

  await expect
    .element(page.getByRole('option', { name: /SKILL\.md/ }))
    .toHaveAttribute('aria-selected', 'true');
  await expect
    .element(page.getByText('Use the reporting schema.').last())
    .toBeVisible();

  await page.getByRole('option', { name: /guide\.md/ }).click();

  await expect
    .element(page.getByText('SQL Analyst/references/guide.md'))
    .toBeVisible();
  await expect.element(page.getByText('Every report uses UTC.')).toBeVisible();
});

it.each([DEFAULT_APP_MODE])(
  'searches only AI assets and opens a keyboard-selected result in %s mode',
  async (mode) => {
    useAppModeStore.getState().setMode(mode);
    serveDomains();
    worker.use(
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
      http.get('/api/v1/system/version', () =>
        HttpResponse.json({ version: '1.0.0' })
      ),
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    const skill = {
      ...named('reporting', 1),
      entityType: 'aiSkill',
      displayName: 'Reporting assistant',
      fullyQualifiedName: 'finance.reporting',
    };
    const queries = serveSearch('aiSkill', [skill]);
    worker.use(
      http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(skill))
    );
    await renderApp('/ai-registry/aiSkill/finance.reporting', undefined, {
      router: (
        <>
          <NavBar />
          <AuthenticatedAppRouter />
        </>
      ),
    });

    await expect
      .element(page.getByRole('heading', { name: skill.displayName }))
      .toBeVisible();

    const search = page.getByRole('combobox', {
      name: 'Search AI assets, skills, agents, models…',
    });

    await userEvent.keyboard('{ControlOrMeta>}k{/ControlOrMeta}');

    await expect.element(search).toHaveFocus();

    await search.fill('reporting');

    const option = page.getByRole('option', { name: /Reporting assistant/ });

    await expect.element(option).toBeVisible();
    await expect.element(option).toHaveTextContent('AI Skill');

    await userEvent.keyboard('{Escape}');

    await expect.element(option).not.toBeInTheDocument();

    await userEvent.keyboard('{ControlOrMeta>}k{/ControlOrMeta}');
    await search.fill('reporting');

    await expect.element(option).toBeVisible();

    const request = queries.find(
      ({ searchParams }) => searchParams.get('q') === 'reporting'
    );

    expect(request?.searchParams.get('index')?.split(',').sort()).toEqual(
      [
        'aiApplication',
        'aiSkill',
        'llmModel',
        'mcpServer',
        'promptTemplate',
      ].sort()
    );

    await userEvent.keyboard('{ArrowDown}{Enter}');

    await expect
      .element(page.getByTestId('__location'))
      .toHaveTextContent('/ai-registry/aiSkill/finance.reporting');
    await expect
      .element(page.getByRole('heading', { name: 'Reporting assistant' }))
      .toBeVisible();
  }
);

it('titles the AI-mode registry once in its page header with search, Add and sort, without the Classic top bar', async () => {
  useAppModeStore.getState().setMode(AI_APP_MODE);
  const skill = {
    ...named('forecast', 1),
    entityType: 'aiSkill',
    displayName: 'Forecast skill',
  };
  const queries = serveSearch('aiSkill', [skill]);
  await renderApp('/ai-registry');

  const title = page.getByRole('heading', { name: 'AI Registry', exact: true });

  await expect.element(title).toBeVisible();
  expect(title.elements()).toHaveLength(1);
  await expect
    .element(
      page.getByText(
        'Register, discover and govern every AI asset in one place.'
      )
    )
    .toBeVisible();
  await expect.poll(() => sorts(queries)).toContain('updatedAt:desc');
  await expect
    .element(
      page.getByRole('combobox', {
        name: 'Search AI assets, skills, agents, models…',
      })
    )
    .not.toBeInTheDocument();
  await expect
    .element(page.getByRole('link', { name: skill.displayName }))
    .toBeVisible();
  await expect.element(page.getByText('1', { exact: true })).toBeVisible();

  await page.getByRole('button', { name: 'Add', exact: true }).click();

  await expect
    .poll(() =>
      page
        .getByRole('menuitem')
        .elements()
        .map((item) => item.textContent)
    )
    .toEqual([
      'AI agent',
      'AI Application',
      'LLM Model',
      'MCP Server',
      'Prompt Template',
      'AI Skill',
    ]);

  await page.getByRole('menuitem', { name: 'AI agent' }).click();

  const form = page.getByTestId('registry-asset-form');

  await expect
    .element(form.getByRole('button', { name: /Asset type/i }))
    .toHaveTextContent(/Agent/);

  await form.getByRole('button', { name: 'Close', exact: true }).click();

  await page.getByPlaceholder('Search Assets').fill('forecast');

  await expect
    .poll(() => queries.at(-1)?.searchParams.get('q'))
    .toBe('forecast');

  await page.getByRole('button', { name: 'Last Updated' }).click();
  await page.getByRole('menuitemradio', { name: 'Name' }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('sort=name');
  await expect.poll(() => sorts(queries)).toContain('displayName.keyword:asc');

  await page.getByLabelText('Status board', { exact: true }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('view=board');
});

it('filters by several statuses and asset types at once', async () => {
  const skill = { ...named('triage', 1), entityType: 'aiSkill' };
  const queries = serveSearch('aiSkill', [skill]);
  await renderApp('/ai-registry');

  await page.getByRole('button', { name: 'All Statuses' }).click();
  await page.getByRole('menuitemcheckbox', { name: 'Draft' }).click();
  await page.getByRole('menuitemcheckbox', { name: 'Rejected' }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('status=Draft&status=Rejected');
  await expect
    .poll(() => queries.at(-1)?.searchParams.get('query_filter') ?? '')
    .toMatch(/Draft.*Rejected/);

  await userEvent.keyboard('{Escape}');
  await page.getByRole('button', { name: 'All Asset Types' }).click();
  await page.getByRole('menuitemcheckbox', { name: 'AI Skill' }).click();
  await page.getByRole('menuitemcheckbox', { name: 'LLM Model' }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('type=aiSkill&type=llmModel');
  await expect
    .element(page.getByRole('button', { name: '2 selected' }).first())
    .toBeVisible();
});

it('keeps the search, filters, view controls and card links usable on a phone', async () => {
  const { innerWidth, innerHeight } = window;
  onTestFinished(() => page.viewport(innerWidth, innerHeight));
  await page.viewport(320, 800);
  useAppModeStore.getState().setMode(AI_APP_MODE);
  const asset = {
    ...named('contract-review', 1),
    entityType: 'aiSkill',
    displayName: 'Contract review assistant',
  };
  serveSearch('aiSkill', [asset]);
  await renderApp('/ai-registry?view=cards');

  await expect
    .element(page.getByRole('link', { name: asset.displayName }))
    .toBeVisible();

  await expect
    .element(page.getByRole('button', { name: 'All Statuses' }))
    .toBeVisible();

  await page.getByLabelText('Status board', { exact: true }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('view=board');
  expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(
    window.innerWidth
  );
});

it.each(['', '/files'])(
  'keeps the app navbar, not a registry top bar, on an asset detail route ending in "%s"',
  async (suffix) => {
    const skill = {
      ...named('example', 1),
      displayName: 'Example skill',
      entityType: 'aiSkill',
    };
    serveDomains();
    worker.use(
      http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(skill)),
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
      http.get('/api/v1/system/version', () =>
        HttpResponse.json({ version: '1.0.0' })
      ),
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    await renderApp(`/ai-registry/aiSkill/example${suffix}`, undefined, {
      router: (
        <>
          <NavBar />
          <AuthenticatedAppRouter />
        </>
      ),
    });

    await expect
      .element(page.getByRole('heading', { name: skill.displayName }))
      .toBeVisible();

    expect(document.querySelectorAll('.app-navbar-header')).toHaveLength(1);
    await expect
      .element(page.getByRole('heading', { name: 'AI Registry', exact: true }))
      .not.toBeInTheDocument();
  }
);

it('shows the registry filters and clears the query without changing the view', async () => {
  serveSearch('aiSkill', [
    { ...named('registry-skill', 1), entityType: 'aiSkill' },
  ]);
  await renderApp(
    '/ai-registry?type=aiSkill&status=Approved&q=registry&view=cards'
  );

  await expect
    .element(page.getByRole('button', { name: 'All Domains' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('button', { name: 'All Data Products' }))
    .toBeVisible();

  await page.getByRole('button', { name: 'Clear all' }).click();

  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent('/ai-registry?view=cards');
  await expect
    .element(page.getByRole('button', { name: 'All Statuses' }))
    .toBeVisible();
});

it('queries the next page of all five indexes and shows the server total', async () => {
  const skills = Array.from({ length: 26 }, (_, i) => ({
    ...named('registry_skill', i + 1),
    entityType: 'aiSkill',
  }));
  const calls = serveSearch('aiSkill', skills);
  await renderApp('/ai-registry?page=2');

  await expect
    .element(page.getByRole('link', { name: skills[25].displayName }))
    .toBeVisible();
  expect(calls.at(-1)?.searchParams.get('from')).toBe('25');
  expect(calls.at(-1)?.searchParams.get('index')?.split(',').sort()).toEqual([
    'aiApplication',
    'aiSkill',
    'llmModel',
    'mcpServer',
    'promptTemplate',
  ]);
  await expect.element(page.getByText('26', { exact: true })).toBeVisible();
});

it('shows the saved instructions, applications and data for each skill version', async () => {
  const application = (name: string) => ({
    id: name,
    name,
    fullyQualifiedName: name,
    type: 'aiApplication',
  });
  const table = (name: string) => ({
    id: name,
    name,
    fullyQualifiedName: 'warehouse.sales.' + name,
    type: 'table',
  });
  const latest = {
    ...named('versioned_skill', 1),
    instructions: 'Use the new process.',
    version: 0.2,
    usedByAgents: [application('Current app')],
    dataSources: [table('current_table')],
  };
  const prior = {
    ...latest,
    version: 0.1,
    usedByAgents: [application('Archived app')],
    dataSources: [table('archived_table')],
    instructions: 'Use the original process.',
  };
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', () => HttpResponse.json(latest)),
    http.get('/api/v1/aiSkills/:id/versions', () =>
      HttpResponse.json({
        entityType: 'aiSkill',
        versions: [latest, prior].map((v) => JSON.stringify(v)),
      })
    ),
    http.get('/api/v1/aiSkills/:id/versions/0.1', () =>
      HttpResponse.json(prior)
    )
  );
  await renderApp('/ai-registry/aiSkill/versioned_skill/used-by');

  await expect
    .element(page.getByRole('link', { name: 'Current app' }))
    .toBeVisible();

  await page.getByRole('button', { name: 'Version history' }).click();
  await page.getByTestId('version-entry-v0.1').click();

  await expect
    .element(page.getByRole('link', { name: 'Archived app' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: 'Current app' }))
    .not.toBeInTheDocument();

  await page.getByRole('tab', { name: 'Skill Definition' }).click();

  await expect.element(page.getByText(prior.instructions)).toBeVisible();
  await expect
    .element(page.getByRole('link', { name: 'archived_table' }))
    .toHaveAttribute('href', '/table/warehouse.sales.archived_table');
  await expect
    .element(page.getByRole('link', { name: 'Archived app' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: 'current_table' }))
    .not.toBeInTheDocument();
  await expect
    .element(page.getByText('Read-only', { exact: true }))
    .toBeVisible();
  await expect
    .element(page.getByRole('button', { name: 'Edit', exact: true }))
    .not.toBeInTheDocument();

  await page.getByRole('button', { name: 'Back to latest' }).click();

  await expect
    .element(page.getByRole('link', { name: 'current_table' }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: 'Current app' }))
    .toBeVisible();
  await expect.element(page.getByText(latest.instructions)).toBeVisible();
});

it('shows legacy registration and deployment context in the registry', async () => {
  const app = {
    ...named('legacy-app', 1),
    entityType: 'aiApplication',
    developmentStage: 'Production',
    governanceMetadata: {
      registrationStatus: 'Registered',
      aiCompliance: {
        complianceRecords: [
          { scopeAndDeployment: { deploymentRegions: ['EU', 'US'] } },
          { scopeAndDeployment: { deploymentRegions: ['EU'] } },
        ],
      },
    },
  };
  const model = {
    ...named('legacy-model', 2),
    entityType: 'llmModel',
    entityStatus: 'Unprocessed',
    governanceStatus: 'Unauthorized',
    deploymentInfo: { deploymentType: 'SelfHosted', region: 'eu-west-1' },
  };
  const server = {
    ...named('legacy-server', 3),
    entityType: 'mcpServer',
    governanceMetadata: { registrationStatus: 'PendingApproval' },
    extension: { environment: 'Staging', region: 'APAC' },
  };
  serveSearch('aiApplication', [app, model, server]);
  await renderApp('/ai-registry');
  const row = (name: string) =>
    page.getByRole('row').filter({ has: page.getByRole('link', { name }) });

  await expect
    .element(row(app.displayName).getByText('Registered', { exact: true }))
    .toBeVisible();
  await expect
    .element(row(app.displayName).getByText('Production · EU, US'))
    .toBeVisible();
  await expect
    .element(row(model.displayName).getByText('Shadow AI'))
    .toBeVisible();
  await expect
    .element(row(model.displayName).getByText('SelfHosted · eu-west-1'))
    .toBeVisible();
  await expect
    .element(row(server.displayName).getByText('In Review'))
    .toBeVisible();
  await expect
    .element(row(server.displayName).getByText('Staging · APAC'))
    .toBeVisible();
});

it('shows the prototype columns, recorded weekly usage and a link to the matching open review', async () => {
  const app = {
    ...named('under-review', 1),
    owners: [
      { ...named('owner', 9), type: 'user', displayName: 'Olivia Rhye' },
    ],
    entityType: 'aiApplication',
    entityStatus: 'In Review',
    performanceMetrics: { totalExecutions: 9001 },
    usageSummary: { weeklyStats: { count: 0 } },
    governanceMetadata: {
      registrationStatus: 'PendingApproval',
      dataClassification: { accessesPII: true },
    },
  };
  const server = {
    ...named('without-task', 2),
    entityType: 'mcpServer',
    entityStatus: 'In Review',
    usageMetrics: { totalInvocations: 8123 },
    updatedAt: Date.UTC(2025, 7, 4),
  };
  const model = {
    ...named('detected-model', 3),
    entityType: 'llmModel',
    governanceStatus: 'Unauthorized',
    detection: { volume7d: '~261 calls / 7d' },
  };
  const registered = {
    ...named('registered', 4),
    entityType: 'aiApplication',
    governanceMetadata: {
      registrationStatus: 'Registered',
      registeredAt: Date.UTC(2024, 5, 2),
    },
  };
  serveSearch('aiApplication', [app, server, model, registered]);
  const { registryTask, requests } = serveConcurrentApprovalTasks({
    id: app.id,
    type: app.entityType,
  });
  await renderApp('/ai-registry');
  const review = page.getByRole('link', { name: 'Review', exact: true });

  await expect
    .element(review)
    .toHaveAttribute(
      'href',
      `/ai-registry/aiApplication/${app.fullyQualifiedName}/activity_feed/tasks?taskId=${registryTask.id}`
    );
  expect(requests).toHaveLength(1);
  expect(requests[0].get('fields')?.split(',')).toContain('assignees');
  expect(requests[0].get('aboutEntityIds')?.split(',').sort()).toEqual(
    [app.id, server.id].sort()
  );

  const headers = page.getByRole('columnheader');

  expect(
    headers
      .elements()
      .map((h) => h.getAttribute('aria-label') || h.textContent?.trim())
  ).toEqual([
    'Asset',
    'Type',
    'Owner',
    'Domain',
    'Data Products',
    'Status',
    'Stage',
    'Usage · 7d',
    'PII',
    'Registered',
    'Actions',
  ]);

  const row = (name: string) =>
    page.getByRole('row').filter({ has: page.getByRole('link', { name }) });
  const cells = (name: string) =>
    Array.from(row(name).element().querySelectorAll('td')).map((cell) =>
      cell.textContent?.trim()
    );

  await expect
    .element(row(app.displayName).getByText('Sara Chen · May 15, 2024'))
    .toBeVisible();
  await expect
    .element(row(app.displayName).getByText('OR', { exact: true }))
    .toBeVisible();
  expect(cells(app.displayName).slice(-4)).toEqual(['0', 'PII', '—', 'Review']);
  expect(cells(registered.displayName).at(-2)).toBe(
    formatDate(registered.governanceMetadata.registeredAt)
  );
  expect(cells(server.displayName).slice(-4)).toEqual(['—', '—', '—', '']);
  expect(cells(model.displayName).at(-4)).toBe('~261 calls / 7d');

  for (const view of ['Grid', 'Status board']) {
    await page.getByLabelText(view, { exact: true }).click();

    await expect
      .element(review)
      .toHaveAttribute(
        'href',
        `/ai-registry/aiApplication/${app.fullyQualifiedName}/activity_feed/tasks?taskId=${registryTask.id}`
      );
    await expect.element(page.getByText('OR', { exact: true })).toBeVisible();
  }
});

it('shows referenced assets in the skill definition and consuming applications in Used By', async () => {
  const skill = {
    id: 'sql-skill',
    name: 'SQL Analyst',
    fullyQualifiedName: 'SQL Analyst',
    instructions: 'Use governed tables.',
    type: 'aiSkill',
  };
  const table = {
    id: 'sales',
    name: 'orders',
    fullyQualifiedName: 'warehouse.sales.orders',
    type: 'table',
  };
  const agent = {
    id: 'agent',
    name: 'Forecast Agent',
    fullyQualifiedName: 'Forecast Agent',
    type: 'aiApplication',
  };
  let lineageRequests = 0;
  worker.use(
    http.get('/api/v1/aiSkills/name/:fqn', ({ params }) =>
      HttpResponse.json(
        params.fqn === 'empty-skill'
          ? skill
          : { ...skill, usedByAgents: [agent], dataSources: [table] }
      )
    ),
    http.get('/api/v1/lineage/getLineage', () => {
      lineageRequests++;

      return HttpResponse.json({});
    })
  );
  const view = await renderApp('/ai-registry/aiSkill/SQL%20Analyst/used-by');
  const consumer = page.getByRole('link', {
    name: 'Forecast Agent',
    exact: true,
  });

  await expect.element(consumer).toBeVisible();

  const consumers = page.getByRole('grid', { name: 'Used By' });

  await expect
    .element(consumers.getByRole('columnheader', { name: 'Pinned version' }))
    .toBeVisible();
  await expect
    .element(consumers.getByRole('columnheader', { name: 'Calls' }))
    .toBeVisible();
  await expect
    .element(consumers.getByText('AI Application', { exact: true }).first())
    .toBeVisible();
  expect(consumer.elements()).toHaveLength(1);
  expect(consumer.element().getAttribute('href')).toContain(
    '/ai-registry/aiApplication/'
  );
  await expect
    .element(page.getByRole('link', { name: 'orders', exact: true }))
    .not.toBeInTheDocument();

  await expect
    .element(page.getByRole('tab', { name: 'Custom Properties' }))
    .not.toBeInTheDocument();
  expect(
    page
      .getByRole('tab')
      .elements()
      .map((tab) => tab.textContent?.replace(/\d+$/, '').trim())
  ).toEqual(['Skill Definition', 'Files', 'Used By', 'Activity Feeds & Tasks']);

  await page.getByRole('tab', { name: 'Skill Definition' }).click();

  await expect
    .element(page.getByText('Data referenced', { exact: true }))
    .toBeVisible();
  await expect
    .element(page.getByRole('link', { name: table.name, exact: true }))
    .toHaveAttribute('href', '/table/warehouse.sales.orders');
  await expect
    .element(page.getByText('Loaded by', { exact: true }))
    .toBeVisible();
  await expect.element(consumer).toBeVisible();

  await view.unmount();
  await renderApp('/ai-registry/aiSkill/empty-skill/definition');

  for (const label of ['Data referenced', 'Loaded by']) {
    const field = page.getByText(label, { exact: true });

    await expect.element(field).toBeVisible();
    expect(field.element().closest('dt')?.nextElementSibling?.textContent).toBe(
      'Add'
    );
  }
  await page.getByRole('button', { name: 'Add Data referenced' }).click();

  await expect.element(page.getByRole('dialog')).toBeVisible();

  await page.getByRole('button', { name: 'Cancel' }).click();
  await page.getByRole('tab', { name: 'Used By' }).click();

  await expect
    .element(page.getByText('No data', { exact: true }))
    .toBeVisible();
  expect(lineageRequests).toBe(0);
});

it('puts board columns with assets first, keeps status order otherwise and flags risky assets on cards', async () => {
  useAppModeStore.getState().setMode(AI_APP_MODE);
  const risky = {
    ...named('claims', 1),
    displayName: 'Claims Reviewer',
    entityType: 'aiApplication',
    applicationType: 'Chatbot',
    entityStatus: 'In Review',
    developmentStage: 'Unauthorized',
    description: '<p>Reviews insurance claims.</p>',
    governanceMetadata: {
      riskAssessment: { riskLevel: 'High' },
      dataClassification: { accessesPII: true },
    },
  };
  const quiet = {
    ...named('notes', 2),
    displayName: 'Meeting Notes',
    entityType: 'aiApplication',
    entityStatus: 'Approved',
  };
  serveSearch('aiApplication', [risky, quiet]);
  await renderApp('/ai-registry?type=aiApplication&view=board');

  await expect
    .element(page.getByRole('region', { name: 'In Review, 1' }))
    .toBeVisible();

  const columns = Array.from(
    document.querySelectorAll(
      'section[aria-label$=", 0"], section[aria-label$=", 1"]'
    )
  ).map((column) => column.getAttribute('aria-label'));

  expect(columns).toEqual([
    'In Review, 1',
    'Approved, 1',
    'Unprocessed, 0',
    'Draft, 0',
    'Registered, 0',
    'Rejected, 0',
    'Shadow AI, 0',
  ]);

  await expect
    .element(
      page.getByRole('region', { name: 'Draft, 0' }).getByText('No assets')
    )
    .toBeVisible();

  const card = page.getByRole('region', { name: 'In Review, 1' });

  await expect
    .element(card.getByText('AI Application · Chatbot'))
    .toBeVisible();
  await expect.element(card.getByText('High', { exact: true })).toBeVisible();
  await expect.element(card.getByText('Yes', { exact: true })).toBeVisible();

  await page.getByLabelText('Grid', { exact: true }).click();

  await expect
    .element(page.getByText('Reviews insurance claims.'))
    .toBeVisible();
  await expect.element(page.getByText('No description')).toBeVisible();
  await expect
    .element(page.getByText('High risk'))
    .toHaveClass('tw:text-error-primary');
  await expect.element(page.getByText('Uses PII')).toBeVisible();
  await expect
    .element(page.getByText('Unauthorized', { exact: true }))
    .toHaveClass('tw:text-error-primary');
});
