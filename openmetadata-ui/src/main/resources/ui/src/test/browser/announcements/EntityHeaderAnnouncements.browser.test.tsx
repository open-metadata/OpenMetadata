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
 * playwright/e2e/Features/Announcements/EntityHeaderAnnouncements.spec.ts:
 * a data asset's header shows its active announcements one at a time, pages
 * through them, and opens the announcement drawer from the title.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Announcement,
  AnnouncementStatus,
} from '../../../generated/entity/feed/announcement';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { serveAnnouncements } from '../fixtures/announcements';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';

const TABLE = entityConfig('Table');
const { fullyQualifiedName } = TABLE.make() as { fullyQualifiedName?: string };
const entityLink = `<#E::table::${fullyQualifiedName}>`;
const DAY = 24 * 60 * 60 * 1000;

const announcement = (i: number, title: string): Announcement => ({
  id: uid('9f4a5b6d', i),
  name: `carousel-${i}`,
  displayName: title,
  description: `${title} description`,
  entityLink,
  startTime: Date.now() - DAY,
  endTime: Date.now() + 5 * DAY,
  status: AnnouncementStatus.Active,
});

const open = async (seed: Announcement[]) => {
  serveAnnouncements(seed);
  await mountEntityPage(TABLE, ADMIN);

  const widget = page.getByTestId('entity-header-announcements');

  await expect.element(widget).toBeVisible();

  return widget;
};

describe('Entity header announcements', suiteTimeout(120_000), () => {
  test('shows announcements one at a time and pages through them', async () => {
    const widget = await open([
      announcement(1, 'Carousel Announcement One'),
      announcement(2, 'Carousel Announcement Two'),
      announcement(3, 'Carousel Announcement Three'),
    ]);
    const banner = widget.getByTestId('announcement-banner');
    const prev = page.getByTestId('announcement-prev-btn');
    const next = page.getByTestId('announcement-next-btn');
    const dots = widget.getByTestId('announcement-dots');

    await expect.element(banner).toHaveTextContent(/Carousel Announcement One/);
    expect(banner.elements()).toHaveLength(1);
    await expect.element(prev).toBeDisabled();
    await expect.element(next).toBeEnabled();

    await userEvent.click(next);

    await expect.element(banner).toHaveTextContent(/Carousel Announcement Two/);
    await expect.element(prev).toBeEnabled();
    await expect.element(next).toBeEnabled();

    await userEvent.click(next);

    await expect
      .element(banner)
      .toHaveTextContent(/Carousel Announcement Three/);
    await expect.element(next).toBeDisabled();

    await userEvent.click(prev);

    await expect.element(banner).toHaveTextContent(/Carousel Announcement Two/);
    await expect
      .element(dots.getByLabelText('Page 2', { exact: true }))
      .toHaveAttribute('aria-current', 'page');

    await userEvent.click(dots.getByLabelText('Page 3', { exact: true }));

    await expect
      .element(banner)
      .toHaveTextContent(/Carousel Announcement Three/);
    await expect.element(next).toBeDisabled();
  });

  test('hides the counter when a single announcement is active', async () => {
    const widget = await open([announcement(1, 'Single Header Announcement')]);

    await expect
      .element(widget)
      .toHaveTextContent(/Single Header Announcement/);
    await expect
      .element(page.getByTestId('announcement-prev-btn'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('announcement-next-btn'))
      .not.toBeInTheDocument();
    await expect
      .element(widget.getByTestId('announcement-dots'))
      .not.toBeInTheDocument();
  });

  test('opens the announcement drawer from the banner title', async () => {
    const widget = await open([
      announcement(1, 'Drawer Announcement One'),
      announcement(2, 'Drawer Announcement Two'),
    ]);

    await userEvent.click(widget.getByTestId('announcement-title-btn'));

    const drawer = page.getByTestId('announcement-drawer');

    await expect.element(drawer).toBeVisible();
    await expect
      .element(
        drawer
          .getByTestId('announcement-card')
          .filter({ hasText: 'Drawer Announcement One' })
      )
      .toBeVisible();
  });
});
