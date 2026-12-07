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
 * playwright/e2e/Features/LandingPageWidgets/LandingPageCriticalAnnouncements.spec.ts:
 * live critical system announcements lead the home page as a carousel, newest
 * first; every other system announcement is in the rail below; a dismissal is
 * kept for that user across reloads, and only for them.
 */
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  Announcement,
  AnnouncementType,
} from '../../../generated/entity/feed/announcement';
import { User } from '../../../generated/entity/teams/user';
import { serveAnnouncements } from '../fixtures/announcements';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { openLandingPage, serveLandingPage } from '../landing-page/landingPage';
import { suiteTimeout } from '../timeouts';

const MINUTE = 60 * 1000;

const system = (
  i: number,
  displayName: string,
  type: AnnouncementType,
  startedMinutesAgo: number
): Announcement => ({
  id: uid('9f4a5b6f', i),
  name: `critical_${i}`,
  displayName,
  description: `${displayName} body`,
  type,
  startTime: Date.now() - startedMinutesAgo * MINUTE,
  endTime: Date.now() + 60 * MINUTE,
});

// Seeded oldest first: the page, not the server, puts the newest in front.
const OLDER = system(1, 'Search reindex', AnnouncementType.Critical, 2);
const NEWEST = system(2, 'Ingestion outage', AnnouncementType.Critical, 1);
const NOTICE = system(3, 'Governance review', AnnouncementType.Notice, 1);

const OTHER_USER: User = {
  ...ADMIN_USER,
  id: '0a8f0c1e-0000-4000-8000-0000000003a1',
  name: 'pw_other_reader',
  fullyQualifiedName: 'pw_other_reader',
  displayName: 'pw_other_reader',
};

const titleOf = (title: string) =>
  page
    .getByTestId('critical-announcement-title')
    .filter({ hasText: title });

const openHome = async (user: User = ADMIN_USER) => {
  serveLandingPage(user);
  await openLandingPage(user);

  await expect.element(page.getByTestId('critical-announcements')).toBeVisible();
  // A live critical takes the greeting's slot rather than stacking under it.
  await expect
    .element(page.getByTestId('home-landing-page-header'))
    .not.toBeInTheDocument();
};

describe('Landing page critical announcements', suiteTimeout(150_000), () => {
  test('live criticals are a carousel, other system announcements are in the rail', async () => {
    serveAnnouncements([OLDER, NEWEST, NOTICE]);
    await openHome();

    await expect.element(titleOf(NEWEST.displayName ?? '')).toBeInViewport();
    await expect
      .element(titleOf(OLDER.displayName ?? ''))
      .not.toBeInViewport();

    await userEvent.click(page.getByTestId('critical-announcement-next'));

    await expect.element(titleOf(OLDER.displayName ?? '')).toBeInViewport();
    await expect
      .element(titleOf(NEWEST.displayName ?? ''))
      .not.toBeInViewport();

    await userEvent.click(page.getByTestId('critical-announcement-previous'));

    await expect.element(titleOf(NEWEST.displayName ?? '')).toBeInViewport();

    // The dots page the same rail: the second is the older critical.
    const dots = page.getByTestId('critical-announcement-dots');
    await userEvent.click(dots.getByLabelText('Page 2', { exact: true }));

    await expect.element(titleOf(OLDER.displayName ?? '')).toBeInViewport();
    await expect
      .element(dots.getByLabelText('Page 2', { exact: true }))
      .toHaveAttribute('aria-current', 'page');

    await userEvent.click(dots.getByLabelText('Page 1', { exact: true }));

    await expect.element(titleOf(NEWEST.displayName ?? '')).toBeInViewport();

    // The rail never repeats a critical the banner already shows.
    const rail = page.getByTestId('announcement-rail');

    await expect
      .element(rail.getByTestId(`announcement-card-${NOTICE.id}`))
      .toBeVisible();
    await expect
      .element(rail.getByTestId(`announcement-card-${NEWEST.id}`))
      .not.toBeInTheDocument();
    await expect
      .element(rail.getByTestId(`announcement-card-${OLDER.id}`))
      .not.toBeInTheDocument();
  });

  test('a dismissal holds across reloads, for that user only', async () => {
    serveAnnouncements([OLDER, NEWEST]);
    await openHome();

    await expect.element(titleOf(NEWEST.displayName ?? '')).toBeInViewport();

    await userEvent.click(
      page
        .getByTestId('critical-announcement-banner')
        .filter({ hasText: NEWEST.displayName })
        .getByTestId('critical-announcement-dismiss')
    );

    await expect.element(titleOf(OLDER.displayName ?? '')).toBeInViewport();
    await expect
      .element(titleOf(NEWEST.displayName ?? ''))
      .not.toBeInTheDocument();

    await cleanup();
    await openHome();

    await expect.element(titleOf(OLDER.displayName ?? '')).toBeInViewport();
    await expect
      .element(titleOf(NEWEST.displayName ?? ''))
      .not.toBeInTheDocument();

    await cleanup();
    await openHome(OTHER_USER);

    await expect.element(titleOf(NEWEST.displayName ?? '')).toBeInViewport();
  });
});
