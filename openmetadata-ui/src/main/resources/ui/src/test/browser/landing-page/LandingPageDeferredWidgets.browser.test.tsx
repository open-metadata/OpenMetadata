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
 * #40369: a widget below the fold waits for the user to scroll to it before
 * it fetches. Real page and grid; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { LandingPageWidgetKeys } from '../../../enums/CustomizablePage.enum';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { serveLandingPage } from './landingPage';

const kpiSlot = () =>
  page.getByTestId(`deferred-widget-${LandingPageWidgetKeys.KPI}`);

describe('Landing page deferred widgets', suiteTimeout(120_000), () => {
  test('the KPI card, last in the default layout, fetches only once scrolled to', async () => {
    serveLandingPage();
    let kpiRequests = 0;
    worker.use(
      http.get('/api/v1/kpi', () => {
        kpiRequests++;

        return HttpResponse.json(EMPTY_LIST);
      })
    );
    await page.viewport(1440, 900);
    await renderWithToasts('/my-data', ADMIN_USER);

    await expect
      .element(page.getByTestId('home-landing-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    // The first card mounting shows the deferral has run its first check.
    await expect
      .poll(
        () =>
          page
            .getByTestId(
              `deferred-widget-${LandingPageWidgetKeys.PLATFORM_HEALTH}`
            )
            .element().childElementCount,
        { timeout: scaled(30_000) }
      )
      .toBeGreaterThan(0);

    await networkIdle();

    // The grid places a card with top/left on its first render. With CSS
    // transforms it then swaps to a translate, which its transform transition
    // animates from the grid's top edge whenever the browser has styled the
    // card in between, as it does under load: the card passes through the
    // viewport and fetches. A card that keeps top/left has nothing to slide.
    const cell = kpiSlot().element().closest<HTMLElement>('.react-grid-item');

    expect(cell).toBeInstanceOf(HTMLElement);
    expect(cell?.style.transform).toBe('');
    expect(
      getComputedStyle(cell as HTMLElement).transitionProperty
    ).not.toContain('transform');
    expect(kpiSlot().element().childElementCount).toBe(0);
    expect(kpiRequests).toBe(0);

    kpiSlot().element().scrollIntoView();

    await expect.poll(() => kpiRequests).toBeGreaterThan(0);
  });
});
