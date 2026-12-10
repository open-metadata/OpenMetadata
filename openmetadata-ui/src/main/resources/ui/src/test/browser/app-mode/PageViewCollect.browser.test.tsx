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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  WebAnalyticEventData,
  WebAnalyticEventType,
} from '../../../generated/analytics/webAnalyticEventData';
import { PageViewEvent } from '../../../generated/analytics/webAnalyticEventType/pageViewEvent';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveObservability, serveShellChrome } from './appMode';

/**
 * `PUT /analytics/web/events/collect`, answered as the server does: the
 * stored event, i.e. the posted one plus its `eventId`.
 */
const serveCollect = () => {
  const events: WebAnalyticEventData[] = [];
  worker.use(
    http.put('/api/v1/analytics/web/events/collect', async ({ request }) => {
      const event = (await request.json()) as WebAnalyticEventData;
      events.push(event);

      return HttpResponse.json({ ...event, eventId: crypto.randomUUID() });
    })
  );

  return events;
};

const pageViews = (events: WebAnalyticEventData[]) =>
  events.map(({ eventData }) => (eventData as PageViewEvent).url);

const expectPageView = (event: WebAnalyticEventData, path: string) => {
  const view = event.eventData as PageViewEvent;

  expect(event.eventType).toBe(WebAnalyticEventType.PageView);
  expect(event.timestamp).toBeGreaterThan(0);
  expect(view).toEqual({
    fullUrl: `${globalThis.location.origin}${path}`,
    url: path,
    userId: ADMIN_USER.id,
    sessionId: expect.any(String),
  });
};

const navLink = (name: string) =>
  page.getByRole('navigation').getByRole('link', { name, exact: true });

/** The nav items each shell's user clicks, in order. */
const SHELLS = [
  {
    mode: DefaultAppMode.AI,
    from: '/observability/data-quality',
    clicks: [
      () =>
        page
          .getByTestId('app-shell-sidebar')
          .getByRole('link', { name: 'Incidents', exact: true }),
    ],
    to: '/observability/incident-manager',
  },
  {
    mode: DefaultAppMode.Classic,
    from: '/my-data',
    // The Observability group opens from a <summary>, which has no role.
    clicks: [
      () =>
        page.getByTestId('side-bar-observability').getByTestId('observability'),
      () => navLink('Data Quality'),
    ],
    to: '/data-quality',
  },
];

describe('Page views', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveShellChrome();
    serveObservability();
  });

  for (const { mode, from, clicks, to } of SHELLS) {
    test(`the ${mode} shell sends one page view per page the user opens`, async () => {
      const events = serveCollect();
      await mountApp(from, mode);

      await expect
        .poll(() => pageViews(events), { timeout: scaled(90_000) })
        .toEqual([from]);

      for (const navItem of clicks) {
        const item = navItem();

        await expect.element(item).toBeVisible();

        await userEvent.click(item);
      }

      await expect.poll(() => pageViews(events)).toEqual([from, to]);

      expectPageView(events[0], from);
      expectPageView(events[1], to);

      // One browser session for both views.
      expect((events[1].eventData as PageViewEvent).sessionId).toBe(
        (events[0].eventData as PageViewEvent).sessionId
      );
    });
  }
});
