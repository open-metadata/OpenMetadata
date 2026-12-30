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
 * playwright/e2e/Features/LandingPageWidgets/LandingPage.spec.ts: what the
 * home page opens on for a user whose persona has no saved layout. Real page;
 * only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AnnouncementType } from '../../../generated/entity/feed/announcement';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  PERSONA,
  PERSONA_USER,
  serveDocStore,
} from '../customize-page/customizePage';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import {
  DEFAULT_LAYOUT_WIDGETS,
  openLandingPage,
  serveLandingPage,
  widgetCell,
} from './landingPage';

const topics = () => page.getByTestId('topics-to-catch-up-on');

describe('Landing page', suiteTimeout(120_000), () => {
  test('opens on the greeting when no critical announcement is live', async () => {
    serveLandingPage();
    await openLandingPage();

    await expect.element(topics()).toBeVisible();
    await expect
      .element(page.getByTestId('home-landing-page-header'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('critical-announcements'))
      .not.toBeInTheDocument();
  });

  test('a live critical announcement takes the greeting’s place', async () => {
    serveLandingPage();
    worker.use(
      http.get('/api/v1/announcements', ({ request }) => {
        const params = new URL(request.url).searchParams;
        const critical = params.get('type') === AnnouncementType.Critical;
        const data = critical
          ? [
              {
                id: '9f4a5b6c-0000-4000-8000-000000000001',
                name: 'outage',
                displayName: 'Planned outage',
                description: 'The platform is down tonight.',
                type: AnnouncementType.Critical,
                startTime: Date.now() - 60_000,
                endTime: Date.now() + 60 * 60_000,
              },
            ]
          : [];

        return HttpResponse.json({ data, paging: { total: data.length } });
      })
    );
    await openLandingPage();

    await expect
      .element(page.getByTestId('critical-announcements'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('home-landing-page-header'))
      .not.toBeInTheDocument();
  });

  test('mounts every widget in the default layout', async () => {
    serveLandingPage();
    await openLandingPage();

    for (const key of DEFAULT_LAYOUT_WIDGETS) {
      // The cell renders for every layout entry; the card inside it only
      // once its deferred slot mounts, so assert on the card's own content.
      await expect
        .element(
          widgetCell(key).getByCSS(`[data-testid="deferred-widget-${key}"] > *`)
        )
        .toBeVisible();
    }
  });

  test('offers the topics view controls', async () => {
    serveLandingPage();
    await openLandingPage();

    await expect
      .element(topics().getByTestId('toggle-all-widgets'))
      .toBeVisible();
    await expect
      .element(topics().getByTestId('topics-grid-view'))
      .toBeVisible();
    await expect
      .element(topics().getByTestId('topics-list-view'))
      .toBeVisible();
  });

  test("opens the viewer's persona in the customize page", async () => {
    serveLandingPage(PERSONA_USER);
    serveDocStore();
    useApplicationStore.setState({
      selectedPersona: PERSONA_USER.defaultPersona,
    });
    await openLandingPage(PERSONA_USER);

    await userEvent.click(topics().getByTestId('customize-home-page'));

    await expect
      .poll(() => decodeURIComponent(currentUrl()))
      .toBe(`/customize-page/${PERSONA.fullyQualifiedName}/LandingPage`);
  });

  test('does not render the recently-viewed rail', async () => {
    serveLandingPage();
    await openLandingPage();

    // Anchored on a mounted card first: the absence check alone would pass
    // on a page that had not rendered yet.
    await expect
      .element(widgetCell('KnowledgePanel.PlatformHealth'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('recently-viewed-rail'))
      .not.toBeInTheDocument();
  });
});
