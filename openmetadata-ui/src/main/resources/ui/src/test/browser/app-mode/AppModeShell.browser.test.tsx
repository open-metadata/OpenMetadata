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
import { beforeEach, describe, expect, onTestFinished, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { ServiceSummary } from '../../../generated/api/services/servicesOverview';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { serveAlerts } from '../fixtures/alerts';
import { many, uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveObservability, serveShellChrome } from './appMode';

const mountInAiMode = (url: string) => mountApp(url, DefaultAppMode.AI);

beforeEach(serveShellChrome);

// Explore nests the page's test id in its body as well.
const explorePage = () =>
  page.getByTestId('page-layout-v1-column').getByTestId('explore-page');
const sidebar = () => page.getByTestId('ask-sidebar');
const homeNavItem = () => page.getByTestId('ask-nav-item-home');

describe('AI app mode › URL handling', suiteTimeout(120_000), () => {
  test('/service/<cat>/<fqn> is rewritten to /connections/<cat>/<fqn>', async () => {
    worker.use(
      http.get('/api/v1/services/databaseServices/name/sampleService.foo', () =>
        HttpResponse.json(
          {
            code: 404,
            message: 'databaseService instance for sampleService.foo not found',
          },
          { status: 404 }
        )
      )
    );
    await mountInAiMode('/service/databaseServices/sampleService.foo');

    await expect.element(sidebar(), { timeout: scaled(60_000) }).toBeVisible();
    await expect
      .poll(currentUrl)
      .toBe('/connections/databaseServices/sampleService.foo');
  });

  test('/404 renders the AI not-found page, full page without the shell sidebar', async () => {
    await mountInAiMode('/404');

    await expect
      .element(page.getByTestId('ai-not-found-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    expect(currentUrl()).toBe('/404');

    await expect.element(sidebar()).not.toBeInTheDocument();
  });

  test('the classic notification alert URLs are not served', async () => {
    await mountInAiMode('/settings/notifications/alerts');

    await expect
      .element(page.getByTestId('ai-not-found-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByTestId('alerts-list-container'))
      .not.toBeInTheDocument();
  });

  test('a classic-only URL renders in the AI shell at the same URL', async () => {
    await mountInAiMode('/explore');

    await expect
      .element(explorePage(), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.element(sidebar()).toBeVisible();

    expect(currentUrl()).toBe('/explore');
  });

  test('/my-data serves the home landing page with Home highlighted', async () => {
    await mountInAiMode('/my-data');

    await expect
      .element(page.getByTestId('home-landing-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(sidebar()).toBeVisible();
    await expect.element(homeNavItem()).toHaveClass('ask-nav-item--active');

    expect(currentUrl()).toBe('/my-data');
  });

  test('the sidebar Home item opens the landing page at / and highlights it', async () => {
    await mountInAiMode('/explore');

    await expect
      .element(explorePage(), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.element(homeNavItem()).not.toHaveClass('ask-nav-item--active');

    await userEvent.click(homeNavItem());

    await expect
      .element(page.getByTestId('home-landing-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(homeNavItem()).toHaveClass('ask-nav-item--active');

    expect(currentUrl()).toBe('/');
  });
});

describe(
  'AI app mode › cold boot with the installed-apps fetch in flight',
  suiteTimeout(120_000),
  () => {
    // The route table is incomplete until `/apps/installed` answers. Holding
    // the answer keeps that window open on every run instead of by luck.
    const holdInstalledApps = () => {
      let release: () => void = () => undefined;
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      // A failed assertion must not leave the request pending for later tests.
      onTestFinished(release);
      serveObservability();
      worker.use(
        http.get('/api/v1/apps/installed', async () => {
          await held;

          return HttpResponse.json([]);
        })
      );

      return release;
    };

    const ROUTES = [
      {
        route: '/observability/data-quality',
        rendered: () => page.getByTestId('dq-filter-bar'),
      },
      {
        route: '/observability/incident-manager',
        rendered: () =>
          page.getByRole('heading', { name: 'Incident Manager', exact: true }),
      },
      {
        route: '/observability/alerts',
        serve: () => serveAlerts(),
        rendered: () => page.getByTestId('add-alert-button'),
      },
      {
        route: '/observability/test-library',
        serve: () =>
          worker.use(
            http.get('/api/v1/dataQuality/testDefinitions', () =>
              HttpResponse.json(EMPTY_LIST)
            )
          ),
        rendered: () => page.getByTestId('add-test-definition-button'),
      },
    ];

    for (const { route, serve, rendered } of ROUTES) {
      test(`keeps ${route} instead of redirecting to /404`, async () => {
        serve?.();
        const release = holdInstalledApps();
        await mountInAiMode(route);
        const content = page.getByTestId('app-shell-content');

        // The shell holds the route table behind a loader while the fetch is out.
        await expect
          .element(content.getByTestId('loader'), { timeout: scaled(60_000) })
          .toBeVisible();

        expect(currentUrl()).toBe(route);

        release();

        await expect
          .element(rendered(), { timeout: scaled(60_000) })
          .toBeVisible();
        await expect.element(sidebar()).toBeVisible();

        expect(currentUrl()).toBe(route);
      });
    }
  }
);

const service = (i: number): ServiceSummary => ({
  id: uid('svc', i),
  name: `svc_${String(i).padStart(2, '0')}`,
  fullyQualifiedName: `svc_${String(i).padStart(2, '0')}`,
  entityType: 'databaseService',
  serviceType: 'Mysql',
});

const serveConnections = (services: ServiceSummary[]) => {
  worker.use(
    http.get('/api/v1/services/overview', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const limit = Number(params.get('limit') ?? 12);
      const offset = Number(params.get('offset') ?? 0);

      return HttpResponse.json({
        counts: { databaseService: services.length },
        data: services.slice(offset, offset + limit),
        paging: { total: services.length, offset, limit },
        serviceTypeCounts: { databaseService: { Mysql: services.length } },
        total: services.length,
      });
    })
  );
};

describe('AI app mode › page size isolation', suiteTimeout(120_000), () => {
  test('a page size the grid cannot offer never becomes the grid page size', async () => {
    serveConnections(many(30, service));
    await mountInAiMode('/connections?pageSize=15');

    const results = page.getByTestId('connections-results');

    await expect
      .element(results.getByRole('button', { name: 'Records' }), {
        timeout: scaled(60_000),
      })
      .toHaveTextContent('12');

    // The grid pages in 12s, not the 15 left in the URL.
    await expect
      .element(results.getByText('svc_12', { exact: true }))
      .toBeVisible();
    await expect
      .element(results.getByText('svc_13', { exact: true }))
      .not.toBeInTheDocument();
  });
});

/**
 * Opens Data Quality, then Test Library by its sidebar link: in-app
 * navigation, so the kept-alive cache hides Data Quality instead of
 * unmounting it. The two pages share filter keys (`testPlatforms`, `tags`, …).
 */
const openDataQualityThenTestLibrary = async () => {
  const reportRequests = serveObservability();
  const definitionQueries: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/dataQuality/testDefinitions', ({ request }) => {
      definitionQueries.push(new URL(request.url).searchParams);

      return HttpResponse.json(EMPTY_LIST);
    })
  );
  await mountInAiMode('/observability/data-quality');
  const filterBar = page.getByTestId('dq-filter-bar');

  await expect.element(filterBar, { timeout: scaled(60_000) }).toBeVisible();
  await expect.poll(() => reportRequests.length).toBeGreaterThan(0);

  await userEvent.click(page.getByRole('link', { name: 'Test Library' }));

  await expect
    .element(page.getByRole('button', { name: 'Test Platforms' }), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  // Hidden, not unmounted: the precondition for this class of bug.
  await expect.element(filterBar).toBeInTheDocument();
  await expect.element(filterBar).not.toBeVisible();

  return { reportRequests, definitionQueries };
};

describe(
  'AI app mode › kept-alive route isolation',
  suiteTimeout(120_000),
  () => {
    test('a backgrounded route does not fetch when another route changes the URL', async () => {
      const { reportRequests, definitionQueries } =
        await openDataQualityThenTestLibrary();
      await networkIdle();
      const reportsBefore = reportRequests.length;

      await userEvent.click(
        page.getByRole('button', { name: 'Test Platforms' })
      );
      await userEvent.click(
        page.getByRole('option', { name: 'Deequ', exact: true })
      );

      await expect
        .poll(() => definitionQueries.some((q) => q.has('testPlatform')))
        .toBe(true);
      await expect.poll(currentUrl).toContain('testPlatforms=Deequ');

      // The batcher sends a regressed refetch late; count only once it would have landed.
      await networkIdle();

      expect(reportRequests).toHaveLength(reportsBefore);
    });

    test('returning to a backgrounded route revalidates it', async () => {
      const { reportRequests } = await openDataQualityThenTestLibrary();
      await networkIdle();
      const reportsBefore = reportRequests.length;

      await userEvent.click(page.getByRole('link', { name: 'Data Quality' }));

      await expect
        .poll(() => reportRequests.length)
        .toBeGreaterThan(reportsBefore);
      await expect.element(page.getByTestId('dq-filter-bar')).toBeVisible();
    });
  }
);

describe('AI app mode › intro video', suiteTimeout(120_000), () => {
  test('a first AI-mode visit shows the shell first, then opens the intro video, and Escape saves the dismissal to the server', async () => {
    const savedPreferences: unknown[] = [];
    worker.use(
      http.put(
        `/api/v1/users/${ADMIN_USER.id}/preferences/aiModeIntroVideo`,
        async ({ request }) => {
          const body = await request.json();
          savedPreferences.push(body);

          return HttpResponse.json({
            userId: ADMIN_USER.id,
            preferences: [body],
          });
        }
      )
    );
    await mountApp('/explore', DefaultAppMode.AI, { isFirstAiModeVisit: true });

    const dialog = page.getByRole('dialog', {
      name: 'Classic to AI Mode: Where Everything Moved',
    });

    await expect.element(sidebar(), { timeout: scaled(60_000) }).toBeVisible();

    expect(dialog.query()).toBeNull();

    await expect.element(dialog, { timeout: scaled(60_000) }).toBeVisible();
    await expect
      .element(dialog.getByText('Classic to AI Mode: Where Everything Moved'))
      .toBeVisible();

    await userEvent.keyboard('{Escape}');

    await expect.element(dialog).not.toBeInTheDocument();
    await expect.element(sidebar()).toBeVisible();
    expect(
      usePersistentStorage.getState().getUserPreference(ADMIN_USER.name)
        .hasSeenAiModeIntroVideo
    ).toBe(true);
    await expect
      .poll(() => savedPreferences)
      .toEqual([{ type: 'aiModeIntroVideo', config: { seen: true } }]);
  });
});
