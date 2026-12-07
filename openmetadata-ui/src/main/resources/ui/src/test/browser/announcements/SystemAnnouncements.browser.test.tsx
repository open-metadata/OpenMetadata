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
 * playwright/e2e/Features/Announcements/SystemAnnouncements.spec.ts: Settings ›
 * Notifications › Announcements, the admin's list of system announcements (no
 * entityLink): reach it, create, search, filter, edit, duplicate and delete;
 * nobody else is shown it. That the server lets only admins write them is
 * AnnouncementResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PLACEHOLDER_ROUTE_ID, ROUTES } from '../../../constants/constants';
import {
  Announcement,
  AnnouncementType,
} from '../../../generated/entity/feed/announcement';
import { pickDate } from '../entity-matrix/entityMatrix';
import { serveAnnouncements } from '../fixtures/announcements';
import { uid } from '../fixtures/entities';
import { DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DAY = 24 * 60 * 60 * 1000;

const seeded = (
  i: number,
  title: string,
  [from, to]: [number, number],
  type = AnnouncementType.Notice
): Announcement => ({
  id: uid('9f4a5b6e', i),
  name: `system_${i}`,
  displayName: title,
  description: `${title} body`,
  type,
  startTime: Date.now() + from * DAY,
  endTime: Date.now() + to * DAY,
});

const row = (name: string) => page.getByTestId(`announcement-row-${name}`);
const rowWithTitle = (title: string) =>
  page
    .getByTestId('system-announcements-list')
    .getByCSS('[data-testid^="announcement-row-"]')
    .filter({ hasText: title });

const openList = async () => {
  await renderApp(ROUTES.SETTINGS_ANNOUNCEMENTS);

  await expect
    .element(page.getByTestId('system-announcements-list'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const search = (term: string) =>
  userEvent.fill(
    page.getByTestId('announcement-search').getByRole('textbox'),
    term
  );

const rowAction = async (name: string, action: string) => {
  await userEvent.click(page.getByTestId(`announcement-actions-${name}`));
  await userEvent.click(page.getByRole('menuitem', { name: action }));
};

const titleInput = () => page.getByTestId('title').getByRole('textbox');

describe(
  'System announcements in Settings › Notifications',
  suiteTimeout(150_000),
  () => {
    test('an admin reaches the list from the Notifications card', async () => {
      const server = serveAnnouncements();
      await renderApp('/settings/notifications');
      const card = page.getByTestId('notifications.announcements');

      await expect.element(card, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(card);

      await expect.poll(currentUrl).toBe(ROUTES.SETTINGS_ANNOUNCEMENTS);
      await expect
        .poll(() => server.lists.map((params) => params.get('system')))
        .toContain('true');
    });

    test('an admin creates an announcement and sees it scheduled in the list', async () => {
      const server = serveAnnouncements();
      await openList();
      const title = 'Release notes';
      const start = new Date(Date.now() + 2 * DAY);
      const end = new Date(Date.now() + 5 * DAY);

      await userEvent.click(page.getByTestId('add-announcement'));

      await expect.poll(currentUrl).toBe(ROUTES.SETTINGS_ANNOUNCEMENT_ADD);
      await expect.element(titleInput()).toBeVisible();

      await userEvent.click(page.getByTestId('announcement-type-Deprecation'));
      await userEvent.fill(titleInput(), title);
      await pickDate(page.getByTestId('startTime').getByRole('button'), start);
      await pickDate(page.getByTestId('endTime').getByRole('button'), end);
      const description = page.getByCSS(
        '.om-block-editor[contenteditable="true"]'
      );
      await userEvent.click(description);
      await userEvent.keyboard('Glossary API v1 is retired.');

      // The live preview follows the form before anything is saved.
      await expect
        .element(page.getByTestId('announcement-preview'))
        .toHaveTextContent(new RegExp(title));
      await expect
        .element(page.getByTestId('announcement-preview-status'))
        .toHaveTextContent(/Scheduled/);

      await userEvent.click(page.getByTestId('announcement-submit'));

      await expect.poll(() => server.created).toHaveLength(1);

      expect(server.created[0]).toEqual(
        expect.objectContaining({
          displayName: title,
          type: AnnouncementType.Deprecation,
        })
      );
      expect(server.created[0].entityLink).toBeUndefined();
      expect(new Date(server.created[0].startTime).getDate()).toBe(
        start.getDate()
      );

      await expect.poll(currentUrl).toBe(ROUTES.SETTINGS_ANNOUNCEMENTS);

      const created = rowWithTitle(title);

      await expect.element(created).toHaveTextContent(/Deprecation/);
      await expect.element(created).toHaveTextContent(/Scheduled/);
    });

    test('search narrows by title; status filters on the server', async () => {
      const critical = seeded(
        1,
        'Search outage',
        [-1, 1],
        AnnouncementType.Critical
      );
      const expired = seeded(2, 'Old release', [-3, -2]);
      const server = serveAnnouncements([critical, expired]);
      await openList();

      await expect.element(row(critical.name)).toBeVisible();
      await expect.element(row(expired.name)).toBeVisible();

      await search('outage');

      await expect.element(row(expired.name)).not.toBeInTheDocument();
      await expect.element(row(critical.name)).toBeVisible();

      await search('');

      await expect.element(row(expired.name)).toBeVisible();

      await userEvent.click(page.getByTestId('announcement-status-filter'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Expired' })
      );

      await expect
        .poll(() => server.lists.at(-1)?.get('status'))
        .toBe('Expired');
      await expect.element(row(critical.name)).not.toBeInTheDocument();
      await expect.element(row(expired.name)).toBeVisible();

      await search('release');
      await userEvent.click(page.getByTestId('announcement-clear-filters'));

      await expect
        .element(page.getByTestId('announcement-search').getByRole('textbox'))
        .toHaveValue('');
      await expect.poll(() => server.lists.at(-1)?.has('status')).toBe(false);
      await expect.element(row(critical.name)).toBeVisible();
    });

    test('an admin edits, duplicates and deletes from the row menu', async () => {
      const town = seeded(1, 'Town hall', [-1, 1]);
      const server = serveAnnouncements([town]);
      await openList();

      await rowAction(town.name, 'Edit');

      await expect
        .poll(currentUrl)
        .toBe(
          ROUTES.SETTINGS_ANNOUNCEMENT_EDIT.replace(
            PLACEHOLDER_ROUTE_ID,
            town.id
          )
        );
      await expect.element(titleInput()).toHaveValue('Town hall');

      await userEvent.fill(titleInput(), 'Town hall moved');
      await userEvent.click(page.getByTestId('announcement-submit'));

      await expect.poll(() => server.patches).toHaveLength(1);

      expect(server.patches[0]).toContainEqual(
        expect.objectContaining({
          path: '/displayName',
          value: 'Town hall moved',
        })
      );
      await expect.element(row(town.name)).toHaveTextContent(/Town hall moved/);

      // Duplicate: the form opens pre-filled, and saving makes a second row.
      await rowAction(town.name, 'Duplicate');

      await expect.element(titleInput()).toHaveValue('Town hall moved (copy)');

      await userEvent.click(page.getByTestId('announcement-submit'));

      await expect.poll(() => server.created).toHaveLength(1);

      expect(server.created[0].displayName).toBe('Town hall moved (copy)');
      await expect
        .element(rowWithTitle('Town hall moved (copy)'))
        .toBeVisible();

      // Delete, behind a confirmation.
      await rowAction(town.name, 'Delete');
      const confirm = page.getByTestId('announcement-delete-confirm');

      await expect.element(confirm).toBeVisible();

      await userEvent.click(page.getByTestId('save-button'));

      await expect
        .poll(() => server.deletes)
        .toEqual([`${town.id}?hardDelete=true`]);
      await expect.element(row(town.name)).not.toBeInTheDocument();
      await expect
        .element(rowWithTitle('Town hall moved (copy)'))
        .toBeVisible();
    });

    test('a non-admin sees no Announcements card and cannot open the page', async () => {
      servePersona(DATA_CONSUMER);
      serveAnnouncements();
      const { unmount } = await renderApp(
        '/settings/notifications',
        DATA_CONSUMER.user
      );

      // The Alerts card renders once the permissions have loaded.
      await expect
        .element(page.getByTestId('notifications.alerts'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect
        .element(page.getByTestId('notifications.announcements'))
        .not.toBeInTheDocument();

      await unmount();
      await renderApp(ROUTES.SETTINGS_ANNOUNCEMENTS, DATA_CONSUMER.user);

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      await expect
        .element(page.getByTestId('system-announcements-page'))
        .not.toBeInTheDocument();
    });
  }
);
