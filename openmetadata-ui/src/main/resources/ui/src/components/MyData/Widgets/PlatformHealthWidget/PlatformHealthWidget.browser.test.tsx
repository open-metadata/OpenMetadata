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
import { ReactNode } from 'react';
import { Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ServiceHealth,
  ServiceSummary,
} from '../../../../generated/api/services/servicesOverview';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  IngestionPipeline,
  PipelineState,
  PipelineType,
} from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { queryClient } from '../../../../queryClient';
import { uid } from '../../../../test/browser/fixtures/entities';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { currentUrl, renderApp } from '../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';
import AuthenticatedAppRouter from '../../../AppRouter/AuthenticatedAppRouter';
import PlatformHealthWidget from './PlatformHealthWidget';

const TOPIC = 'platformHealth';
const LANDING = '/my-data';
const MINUTE = 60_000;

interface SeededService {
  index: number;
  summary: ServiceSummary;
  /** The latest run of the service's one ingestion pipeline, if it ran. */
  run?: { state: PipelineState; timestamp: number; error?: string };
}

const service = (
  index: number,
  name: string,
  health: ServiceHealth,
  entityType = 'databaseService',
  run?: SeededService['run']
): SeededService => ({
  index,
  summary: {
    id: uid('0a8f0c1e', index),
    name,
    displayName: name,
    fullyQualifiedName: name.includes('.') ? `"${name}"` : name,
    entityType,
    serviceType: entityType === 'databaseService' ? 'Mysql' : 'Kafka',
    health,
  },
  run,
});

const pipelineOf = ({
  index,
  summary,
  run,
}: SeededService): IngestionPipeline[] =>
  run
    ? [
        {
          id: uid('1b9e0c1e', index),
          name: `${summary.name}_metadata`,
          fullyQualifiedName: `${summary.name}.${summary.name}_metadata`,
          pipelineType: PipelineType.Metadata,
          sourceConfig: { config: {} },
          airflowConfig: {},
          pipelineStatuses: [
            {
              runId: `${summary.name}-run`,
              pipelineState: run.state,
              startDate: run.timestamp - MINUTE,
              endDate: run.timestamp,
              timestamp: run.timestamp,
              ...(run.error && {
                status: [
                  {
                    name: 'Source',
                    records: 0,
                    errors: 1,
                    warnings: 0,
                    filtered: 0,
                    failures: [{ name: 'Source', error: run.error }],
                  },
                ],
              }),
            },
          ],
        } as IngestionPipeline,
      ]
    : [];

/**
 * `GET /v1/services/overview` and the per-service pipeline lookup, the way
 * ServicesOverviewResource answers them: counts and health counts tally the
 * whole estate whatever `health` asks for; `health` narrows only the
 * name-ordered page. Records every overview request.
 */
const serveEstate = (estate: SeededService[]) => {
  const overviewCalls: URL[] = [];
  const summaries = estate
    .map(({ summary }) => summary)
    .sort((a, b) => a.name.localeCompare(b.name));
  const healthCounts: Record<string, Record<string, number>> = {};
  const counts: Record<string, number> = {};
  for (const { entityType, health } of summaries) {
    counts[entityType] = (counts[entityType] ?? 0) + 1;
    healthCounts[entityType] ??= {};
    healthCounts[entityType][health ?? ServiceHealth.NotRun] =
      (healthCounts[entityType][health ?? ServiceHealth.NotRun] ?? 0) + 1;
  }

  worker.use(
    http.get('/api/v1/services/overview', ({ request }) => {
      const url = new URL(request.url);
      overviewCalls.push(url);
      const wanted = url.searchParams.getAll('health');
      const rows = wanted.length
        ? summaries.filter((s) => wanted.includes(s.health ?? ''))
        : summaries;
      const limit = Number(url.searchParams.get('limit') ?? 10);

      return HttpResponse.json({
        counts,
        healthCounts,
        serviceTypeCounts: {},
        total: summaries.length,
        data: rows.slice(0, limit),
        paging: { total: rows.length },
      });
    }),
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      const owner = estate.find(
        ({ summary }) =>
          summary.fullyQualifiedName === url.searchParams.get('service') &&
          summary.entityType === url.searchParams.get('serviceType')
      );
      const data = owner ? pipelineOf(owner) : [];

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return overviewCalls;
};

/**
 * The widget on the landing route; every other route is the real app router,
 * so a link out of the card renders its real destination.
 */
const mountWidget = async (
  persona: Persona = ADMIN,
  elsewhere: ReactNode = <AuthenticatedAppRouter />
) => {
  servePersona(persona);
  const screen = await renderApp(LANDING, persona.user, {
    router: (
      <Routes>
        <Route
          element={
            <PlatformHealthWidget widgetKey="KnowledgePanel.PlatformHealth" />
          }
          path={LANDING}
        />
        <Route element={elsewhere} path="*" />
      </Routes>
    ),
  });

  await expect
    .element(page.getByTestId(`topic-card-${TOPIC}`), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return screen;
};

/**
 * The estate, with run times taken from the clock when a test seeds it, so a
 * long suite never compares a late test against an early timestamp.
 */
const seedEstate = () => {
  const now = Date.now();
  const failing = Array.from({ length: 4 }, (_, index) =>
    service(
      index + 1,
      // The newest failure's name needs quoting and encoding in its link.
      index === 3 ? '0-failing.prod 3' : `0-failing-${index}`,
      ServiceHealth.Failed,
      'databaseService',
      {
        state: PipelineState.Failed,
        // A minute apart, the last one newest.
        timestamp: now - (4 - index) * MINUTE,
        error: `Seeded failure ${index}`,
      }
    )
  );
  const partial = service(
    5,
    '1-partial',
    ServiceHealth.PartialSuccess,
    'messagingService',
    { state: PipelineState.PartialSuccess, timestamp: now }
  );
  const healthy = service(
    6,
    '2-healthy',
    ServiceHealth.Success,
    'databaseService',
    { state: PipelineState.Success, timestamp: now }
  );
  const healthyTopic = service(
    7,
    '2-healthy-topic',
    ServiceHealth.Success,
    'messagingService',
    { state: PipelineState.Success, timestamp: now }
  );
  const notRun = service(8, '3-not-run', ServiceHealth.NotRun);

  return {
    failing,
    target: failing[3],
    healthy,
    notRun,
    all: [...failing, partial, healthy, healthyTopic, notRun],
  };
};

describe('Landing page › Platform health', suiteTimeout(150_000), () => {
  afterEach(() => {
    // Permissions are cached in the shared query client across mounts.
    queryClient.clear();
  });

  test('summarises every health bucket from the overview tally', async () => {
    const calls = serveEstate(seedEstate().all);
    await mountWidget();
    const card = page.getByTestId(`topic-card-${TOPIC}`);

    await expect
      .element(card.getByTestId(`topic-status-${TOPIC}`))
      .toBeVisible();
    // Failed and partially failed both count as failing, summed across the
    // service types the overview tallies separately.
    await expect
      .element(card.getByTestId('topic-stat-failing'))
      .toHaveTextContent('5 of 8 failing');
    await expect
      .element(card.getByTestId('topic-stat-healthy'))
      .toHaveTextContent('2 healthy');
    await expect
      .element(card.getByTestId('topic-stat-not-run'))
      .toHaveTextContent('1 not run yet');
    await expect.element(card.getByTestId('topic-stat-failing')).toBeEnabled();
    await expect.element(card.getByTestId('topic-stat-healthy')).toBeEnabled();
    await expect.element(card.getByTestId('topic-stat-not-run')).toBeEnabled();

    const sent = calls[0].searchParams;

    expect(sent.get('includeHealth')).toBe('true');
    expect(sent.getAll('health')).toEqual(['failed']);
    expect(sent.get('excludeProvider')).toBe('system');
  });

  test('an empty bucket cannot be picked', async () => {
    const { failing, healthy } = seedEstate();
    serveEstate([...failing, healthy]);
    await mountWidget();
    const card = page.getByTestId(`topic-card-${TOPIC}`);

    await expect.element(card.getByTestId('topic-stat-healthy')).toBeEnabled();
    await expect
      .element(card.getByTestId('topic-stat-not-run'))
      .toHaveTextContent('0 not run yet');
    await expect.element(card.getByTestId('topic-stat-not-run')).toBeDisabled();
  });

  test('lists the newest failure with its own error and offers the rest', async () => {
    const { all, failing, target } = seedEstate();
    serveEstate(all);
    await mountWidget();
    const rows = page.getByTestId('platform-health-rows');
    const targetRow = rows.getByTestId(`failing-service-${target.summary.id}`);

    await expect.element(targetRow).toHaveTextContent(target.summary.name);
    await expect.element(targetRow).toHaveTextContent('Seeded failure 3');
    // Newest first, so the oldest failure falls off the three rows.
    await expect.poll(() => rows.getByRole('listitem').all().length).toBe(3);
    await expect
      .element(rows.getByTestId(`failing-service-${failing[0].summary.id}`))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('view-all-failing-services'))
      .toHaveTextContent('View all 5 failing services');
  });

  test("a failing row opens that service's Agents tab", async () => {
    const { all, target } = seedEstate();
    serveEstate(all);
    // Only the URL the row opens is asserted, not the service page itself.
    await mountWidget(ADMIN, null);

    await userEvent.click(
      page.getByTestId(`failing-service-${target.summary.id}`)
    );

    await expect
      .poll(currentUrl)
      .toBe('/service/databaseServices/%220-failing.prod%203%22/agents');
  });

  for (const link of [
    { name: 'View all', testId: 'view-all-failing-services' },
    { name: 'the footer', testId: `topic-action-${TOPIC}` },
  ]) {
    test(`${link.name} opens the unfiltered services list`, async () => {
      serveEstate(seedEstate().all);
      await mountWidget();

      await userEvent.click(page.getByTestId(link.testId));

      await expect
        .element(page.getByRole('heading', { name: 'Services' }), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      expect(currentUrl()).toBe('/settings/services');
    });
  }

  for (const chip of [
    { id: 'healthy', bucket: 'healthy' },
    { id: 'not-run', bucket: 'notRun' },
  ] as const) {
    test(`the ${chip.id} chip lists its services in the card`, async () => {
      const estate = seedEstate();
      const { target } = estate;
      const seeded = estate[chip.bucket];
      const calls = serveEstate(estate.all);
      await mountWidget();
      const card = page.getByTestId(`topic-card-${TOPIC}`);
      const chipButton = card.getByTestId(`topic-stat-${chip.id}`);
      const targetRow = card.getByTestId(
        `failing-service-${target.summary.id}`
      );

      await expect.element(targetRow).toBeVisible();

      await userEvent.click(chipButton);

      await expect.element(chipButton).toHaveAttribute('aria-pressed', 'true');
      await expect
        .element(card.getByTestId(`bucket-service-${seeded.summary.id}`))
        .toBeVisible();
      await expect.element(targetRow).not.toBeInTheDocument();
      expect(currentUrl()).toBe(LANDING);
      expect(calls.at(-1)?.searchParams.getAll('health')).toEqual([
        seeded.summary.health,
      ]);

      await userEvent.click(card.getByTestId('topic-stat-failing'));

      await expect.element(targetRow).toBeVisible();
    });
  }

  test('a viewer denied ingestion pipelines sees no health data and sends no health request', async () => {
    const calls = serveEstate(seedEstate().all);
    // The admin's card shows the chips and the footer, so their absence below
    // is the permission at work.
    const admin = await mountWidget();
    const adminCard = page.getByTestId(`topic-card-${TOPIC}`);

    await expect
      .element(adminCard.getByTestId('topic-stat-failing'))
      .toBeVisible();
    await expect
      .element(adminCard.getByTestId(`topic-action-${TOPIC}`))
      .toBeVisible();
    expect(calls.length).toBeGreaterThan(0);

    await admin.unmount();
    queryClient.clear();
    calls.length = 0;
    await mountWidget({
      ...DATA_CONSUMER,
      deniedOn: {
        ingestionPipeline: [Operation.ViewAll, Operation.ViewBasic],
      },
    });
    const card = page.getByTestId(`topic-card-${TOPIC}`);

    await expect
      .element(card)
      .toHaveTextContent(
        'You do not have the necessary permissions to view this data.'
      );
    await expect
      .element(card.getByTestId('topic-stat-failing'))
      .not.toBeInTheDocument();
    await expect
      .element(card.getByTestId(`topic-action-${TOPIC}`))
      .not.toBeInTheDocument();

    await networkIdle();

    expect(calls).toEqual([]);
  });
});
