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
 * playwright/e2e/Pages/DataMarketplaceAnnouncements.spec.ts: the Data
 * Marketplace's announcements widget carries the active announcements on
 * domains and data products, and pages through them.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ROUTES } from '../../../constants/constants';
import { Announcement } from '../../../generated/entity/feed/announcement';
import { serveAnnouncements } from '../fixtures/announcements';
import { uid } from '../fixtures/entities';
import { NO_HITS } from '../landing-page/landingPage';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DAY = 24 * 60 * 60 * 1000;

const on = (i: number, entityLink: string, title: string): Announcement => ({
  id: uid('9f4a5b70', i),
  name: `marketplace_${i}`,
  displayName: title,
  description: `${title} description`,
  entityLink,
  startTime: Date.now() - DAY,
  endTime: Date.now() + DAY,
});

describe('Data Marketplace announcements', suiteTimeout(120_000), () => {
  test('the widget pages through the domain and data product announcements', async () => {
    serveAnnouncements([
      on(1, '<#E::domain::PW_Marketing>', 'Domain Announcement'),
      on(2, '<#E::table::svc.db.schema.orders>', 'Table Announcement'),
      on(3, '<#E::dataProduct::PW_Orders>', 'Data Product Announcement'),
    ]);
    // The domain and data product rails, and the search bar: empty.
    worker.use(
      http.get('/api/v1/search/query', () => HttpResponse.json(NO_HITS)),
      http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false))
    );
    await renderApp(ROUTES.DATA_MARKETPLACE);
    const widget = page.getByTestId('announcements-widget-v2');
    const banner = widget.getByTestId('announcement-banner');
    const next = widget.getByTestId('announcement-next-btn');

    await expect
      .element(banner, { timeout: scaled(60_000) })
      .toHaveAttribute(
        'aria-label',
        expect.stringContaining('Domain Announcement')
      );

    await userEvent.click(next);

    await expect
      .element(banner)
      .toHaveAttribute(
        'aria-label',
        expect.stringContaining('Data Product Announcement')
      );
    // Only domain and data product announcements are listed: two, not three.
    await expect.element(next).toBeDisabled();
  });
});
