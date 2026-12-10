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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';

const ALEC = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0601',
  type: 'user',
  name: 'alec_kane4',
  displayName: 'Alec Kane',
};
const NOW = Date.now();
const DAY_MS = 24 * 60 * 60_000;
// Long enough to clamp, which is when the card would offer View more.
const LONG_DESCRIPTION =
  'Keeps the team in step with what changed in the catalog this week. '.repeat(
    6
  );
const ref = (type: string, name: string) => ({
  id: `7b2f0c2e-4b0e-4c55-9a51-${name.padStart(12, '0').slice(-12)}`,
  type,
  name,
  fullyQualifiedName: name,
});

/** Records each request's query string. */
const serve = (route: string, body: JsonBodyType) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json(body);
    })
  );

  return requests;
};

const openCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await userEvent.hover(page.getByRole('link', { name: fqn }));

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const expectTitle = (title: string) =>
  expect
    .element(page.getByTestId('context-card-title'))
    .toHaveTextContent(title);

/** Each entry is `Label:value`; the card draws the two in separate spans. */
const expectPills = async (pills: string[]) => {
  for (const text of pills.flatMap((pill) => pill.split(':'))) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

const expectNoPills = () =>
  expect
    .element(page.getByTestId('context-card-pills'))
    .not.toBeInTheDocument();

const expectStatus = async (text: string, status: string) => {
  await expect
    .element(page.getByTestId('context-card-status'))
    .toHaveTextContent(text);
  await expect
    .element(page.getByTestId('context-card-status-dot'))
    .toHaveAttribute('data-status', status);
};

const expectViewMore = (href: string) =>
  expect
    .element(page.getByTestId('context-card-view-more'))
    .toHaveAttribute('href', href);

// A type with no page offers no link, even under a clamped description.
const expectNoViewMore = async () => {
  await expect
    .element(page.getByTestId('context-card-description'))
    .toBeVisible();
  await expect
    .element(page.getByTestId('context-card-view-more'))
    .not.toBeInTheDocument();
};

describe('app hover cards', () => {
  const APP = {
    id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0610',
    name: 'DataInsightsApplication',
    displayName: 'Data Insights',
    fullyQualifiedName: 'DataInsightsApplication',
    description: LONG_DESCRIPTION,
    enabled: true,
    scheduleType: 'ScheduledOrManual',
    appSchedule: { scheduleTimeline: 'Custom', cronExpression: '0 0 * * *' },
    bot: {
      ...ref('bot', 'DataInsightsApplicationBot'),
      displayName: 'Data Insights bot',
    },
    developer: 'Collate Inc.',
  };

  test('an app whose last run failed: red, its schedule, agent and developer, and its settings page', async () => {
    const requests = serve('/api/v1/apps/name/:fqn', APP);
    const runRequests = serve('/api/v1/apps/name/:fqn/status', {
      data: [
        {
          appId: APP.id,
          status: 'failed',
          startTime: NOW - 40 * 60_000,
          timestamp: NOW - 40 * 60_000,
        },
      ],
      paging: { total: 14 },
    });
    await openCard(EntityType.APPLICATION, APP.name);

    await expectTitle('Data Insights');
    await expectStatus('Last run failed', 'error');

    await expect
      .element(page.getByTestId('context-card-status'))
      .toHaveTextContent('40 min. ago');

    await expectPills(['Schedule:At 12:00 AM', 'Agent:Data Insights bot']);

    await expect
      .element(page.getByTestId('context-card-row-developer'))
      .toHaveTextContent('Collate Inc.');

    await expectViewMore('/settings/apps/DataInsightsApplication');

    expect(requests).toHaveLength(1);
    expect(runRequests).toHaveLength(1);
    expect(runRequests[0].get('limit')).toBe('1');
  });

  test('an app that has never run reads Enabled; with no schedule or agent it has no pills', async () => {
    serve('/api/v1/apps/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0611',
      name: 'SearchIndexingApplication',
      fullyQualifiedName: 'SearchIndexingApplication',
      enabled: true,
    });
    serve('/api/v1/apps/name/:fqn/status', { data: [], paging: { total: 0 } });
    await openCard(EntityType.APPLICATION, 'SearchIndexingApplication');

    await expectTitle('SearchIndexingApplication');
    await expectStatus('Enabled', 'success');
    await expectNoPills();

    await expect
      .element(page.getByTestId('context-card-row-developer'))
      .not.toBeInTheDocument();
  });

  test('a disabled app reads Disabled and does not ask for its last run', async () => {
    serve('/api/v1/apps/name/:fqn', {
      ...APP,
      enabled: false,
      scheduleType: 'OnlyManual',
      appSchedule: undefined,
    });
    const runRequests = serve('/api/v1/apps/name/:fqn/status', {
      data: [{ status: 'success' }],
      paging: { total: 1 },
    });
    await openCard(EntityType.APPLICATION, APP.name);

    await expectStatus('Disabled', 'gray');
    await expectPills(['Schedule:Manual', 'Agent:Data Insights bot']);

    expect(runRequests).toHaveLength(0);
  });

  const TASK = {
    id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0620',
    taskId: 'TASK-00042',
    name: 'Update description for dim_address',
    fullyQualifiedName: 'TASK-00042',
    description: LONG_DESCRIPTION,
    category: 'MetadataUpdate',
    type: 'DescriptionUpdate',
    status: 'Open',
    priority: 'Critical',
    dueDate: NOW - 2 * DAY_MS,
    about: {
      ...ref('table', 'dim_address'),
      fullyQualifiedName: 'svc.db.shop.dim_address',
    },
    assignees: [ALEC],
    createdBy: ref('user', 'admin'),
  };

  test('an open, critical, overdue task: amber, a priority badge, when it was due, its asset, assignees and its Tasks tab', async () => {
    const requests = serve('/api/v1/tasks/name/:taskId', TASK);
    await openCard(EntityType.TASK, 'TASK-00042');

    await expectTitle('Update description for dim_address');
    await expectStatus('Open', 'warning');

    await expect
      .element(page.getByTestId('context-card-title-badge'))
      .toHaveTextContent('Critical priority');

    await expectPills(['Due:2 days ago', 'About:dim_address']);

    await expect
      .element(page.getByTestId('context-card-row-assignees'))
      .toBeVisible();

    await expectViewMore('/table/svc.db.shop.dim_address/activity_feed/tasks');

    expect(requests).toHaveLength(1);
    expect(requests[0].get('fields')).toBe('assignees,about');
    expect(requests[0].get('include')).toBe('all');
  });

  test('a completed task with no due date, asset or assignees: green, no badge and no pills', async () => {
    serve('/api/v1/tasks/name/:taskId', {
      ...TASK,
      taskId: 'TASK-00043',
      fullyQualifiedName: 'TASK-00043',
      status: 'Completed',
      priority: 'Medium',
      dueDate: undefined,
      about: undefined,
      assignees: undefined,
    });
    await openCard(EntityType.TASK, 'TASK-00043');

    await expectStatus('Completed', 'success');

    await expect
      .element(page.getByTestId('context-card-title-badge'))
      .not.toBeInTheDocument();

    await expectNoPills();

    await expect
      .element(page.getByTestId('context-card-row-assignees'))
      .not.toBeInTheDocument();
  });

  const ANNOUNCEMENT = {
    id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0630',
    name: 'snowflake_migration',
    displayName: 'Snowflake migration this weekend',
    fullyQualifiedName: 'snowflake_migration',
    description: LONG_DESCRIPTION,
    startTime: NOW - DAY_MS,
    endTime: NOW + 2 * DAY_MS,
    entityLink: '<#E::databaseService::snowflake_prod>',
  };
  const formatRun = (start: number, end: number) =>
    new Intl.DateTimeFormat(undefined, {
      day: 'numeric',
      month: 'short',
    }).formatRange(new Date(start), new Date(end));

  test('an active announcement: green, when it runs and what it is about, with no page to open', async () => {
    const requests = serve('/api/v1/announcements/name/:fqn', ANNOUNCEMENT);
    await openCard(EntityType.ANNOUNCEMENT, 'snowflake_migration');

    await expectTitle('Snowflake migration this weekend');
    await expectStatus('Active', 'success');
    await expectPills([
      `Runs:${formatRun(ANNOUNCEMENT.startTime, ANNOUNCEMENT.endTime)}`,
      'About:snowflake_prod',
    ]);
    await expectNoViewMore();

    expect(requests).toHaveLength(1);
  });

  test('a scheduled announcement about no asset: brand and no About pill', async () => {
    const startTime = NOW + DAY_MS;
    const endTime = NOW + 3 * DAY_MS;
    serve('/api/v1/announcements/name/:fqn', {
      ...ANNOUNCEMENT,
      startTime,
      endTime,
      entityLink: undefined,
    });
    await openCard(EntityType.ANNOUNCEMENT, 'snowflake_migration');

    await expectStatus('Scheduled', 'brand');
    await expectPills([`Runs:${formatRun(startTime, endTime)}`]);

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toHaveTextContent('About');
  });

  test('a knowledge page: its child pages, related assets, editors and its page', async () => {
    const requests = serve('/api/v1/contextCenter/pages/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0640',
      name: 'onboarding',
      displayName: 'Onboarding guide',
      fullyQualifiedName: 'onboarding',
      description: LONG_DESCRIPTION,
      pageType: 'Article',
      childrenCount: 6,
      relatedEntities: [
        ref('table', 'orders'),
        ref('table', 'customers'),
        ref('dashboard', 'revenue'),
      ],
      editors: [ALEC],
    });
    await openCard(EntityType.KNOWLEDGE_PAGE, 'onboarding');

    await expectTitle('Onboarding guide');
    await expectPills(['Child Pages:6', 'Related:3 assets']);

    await expect
      .element(page.getByTestId('context-card-row-editors'))
      .toBeVisible();

    await expectViewMore('/context-center/articles/onboarding');

    expect(requests).toHaveLength(1);
    expect(requests[0].get('fields')).toBe(
      'childrenCount,relatedEntities,editors'
    );
  });

  test('a sparse knowledge page: no pills and no editors', async () => {
    serve('/api/v1/contextCenter/pages/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0641',
      name: 'scratch',
      fullyQualifiedName: 'scratch',
      pageType: 'Article',
    });
    await openCard(EntityType.KNOWLEDGE_PAGE, 'scratch');

    await expectTitle('scratch');
    await expectNoPills();

    await expect
      .element(page.getByTestId('context-card-row-editors'))
      .not.toBeInTheDocument();
  });

  test('a learning resource: its difficulty, duration and source, with no page to open', async () => {
    const requests = serve('/api/v1/learning/resources/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0650',
      name: 'dq_basics',
      displayName: 'Data quality basics',
      fullyQualifiedName: 'dq_basics',
      description: LONG_DESCRIPTION,
      resourceType: 'Video',
      difficulty: 'Intro',
      estimatedDuration: 720,
      source: { provider: 'Collate Academy', url: 'https://example.com' },
      categories: ['DataQuality'],
      contexts: [],
    });
    await openCard(EntityType.LEARNING_RESOURCE, 'dq_basics');

    await expectTitle('Data quality basics');
    await expectPills([
      'Difficulty:Intro',
      'Duration:12 min',
      'Source:Collate Academy',
    ]);
    await expectNoViewMore();

    expect(requests).toHaveLength(1);
  });

  test('a sparse learning resource: no pills', async () => {
    serve('/api/v1/learning/resources/name/:fqn', {
      id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0651',
      name: 'untitled',
      fullyQualifiedName: 'untitled',
      resourceType: 'Article',
      categories: [],
      contexts: [],
    });
    await openCard(EntityType.LEARNING_RESOURCE, 'untitled');

    await expectTitle('untitled');
    await expectNoPills();
  });
});
