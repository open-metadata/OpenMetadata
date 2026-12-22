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
 * Notification alerts in the AI shell's settings modal
 * (`/my-data#notification/alerts`): opening one from the list, the read-only
 * system alert, and the breadcrumb back out of the form.
 */
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import {
  AlertType,
  EventSubscription,
} from '../../../generated/events/eventSubscription';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { makeAlert, serveAlerts } from '../fixtures/alerts';
import { ADMIN, servePersona } from '../fixtures/personas';
import { currentUrl } from '../renderWithApp';
import { serveNoSettingsSource } from '../settings/platformSettings';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { isDark, surfaceLuminance } from '../theme';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const ALERT = makeAlert(1, {
  name: 'pw_ai_notification',
  displayName: 'PW AI notification',
  description: 'Notification alert',
  alertType: AlertType.Notification,
  filteringRules: { resources: ['all'], rules: [], actions: [] },
});

const SYSTEM_ALERT = makeAlert(2, {
  name: 'ActivityFeedAlert',
  displayName: 'Activity Feed Alerts',
  description: 'Alerts on activity feed',
  alertType: AlertType.Notification,
  provider: 'system' as EventSubscription['provider'],
  filteringRules: { resources: ['all'], rules: [], actions: [] },
});

const byTestId = (id: string) => page.getByTestId(id);
const rowOf = (alert: EventSubscription) =>
  byTestId(`alert-${alert.displayName}`);

const openList = async () => {
  await renderSettings('notification/alerts');

  await expect
    .element(byTestId('alerts-list-container'), { timeout: scaled(30_000) })
    .toBeVisible();
};

/** Opens `alert` from its list row; the header actions render once its permissions resolve. */
const openDetails = async (alert: EventSubscription) => {
  await userEvent.click(rowOf(alert).getByTestId('alert-name'));

  await expect.element(byTestId('sync-alert-btn')).toBeVisible();
};

describe(
  'AI mode › notification alerts in the settings modal',
  suiteTimeout(120_000),
  () => {
    beforeEach(() => {
      serveNoSettingsSource();
      servePersona(ADMIN);
    });

    afterEach(() => {
      document.documentElement.classList.remove('dark-mode');
    });

    test.each(['light', 'dark'] as const)(
      'a notification alert opens from the modal list (%s)',
      async (theme) => {
        localStorage.setItem('ui-theme', theme);
        useAppModeStore.setState({ currentMode: AI_APP_MODE });
        const server = serveAlerts([ALERT]);
        await openList();

        await expect.element(rowOf(ALERT)).toBeVisible();
        await expect
          .element(byTestId(`alert-delete-${ALERT.displayName}`))
          .toBeEnabled();

        await openDetails(ALERT);

        await expect
          .poll(() => window.location.hash)
          .toMatch(new RegExp(`^#notification/alerts/.+`));
        await expect.element(byTestId('edit-alert-btn')).toBeVisible();
        await expect.element(byTestId('delete-alert-btn')).toBeVisible();

        expect(isDark()).toBe(theme === 'dark');

        const luminance = () =>
          surfaceLuminance(byTestId('ai-profile-page').element()) ?? Number.NaN;

        if (theme === 'dark') {
          await expect.poll(luminance).toBeLessThan(0.3);
        } else {
          await expect.poll(luminance).toBeGreaterThan(0.7);
        }

        // Opening is read-only.
        expect(server.patches).toEqual([]);
        expect(server.deleted).toEqual([]);
      }
    );

    test('a system alert is read-only in the list and its details', async () => {
      serveAlerts([ALERT, SYSTEM_ALERT]);
      await openList();

      // The user alert's actions mark the row permissions as resolved.
      await expect
        .element(byTestId(`alert-edit-${ALERT.displayName}`))
        .toBeVisible();
      await expect
        .element(byTestId(`alert-edit-${SYSTEM_ALERT.displayName}`))
        .not.toBeInTheDocument();
      await expect
        .element(byTestId(`alert-delete-${SYSTEM_ALERT.displayName}`))
        .not.toBeInTheDocument();

      await openDetails(SYSTEM_ALERT);

      await expect.element(byTestId('edit-alert-btn')).not.toBeInTheDocument();
      await expect
        .element(byTestId('delete-alert-btn'))
        .not.toBeInTheDocument();
    });

    test('the breadcrumb leads from the add form back to the list and the landing page', async () => {
      serveAlerts([ALERT]);
      await openList();

      await userEvent.click(byTestId('add-alert'));

      await expect.element(byTestId('alert-name-input')).toBeVisible();

      await userEvent.click(
        page.getByRole('link', { name: 'Alerts', exact: true })
      );

      await expect.element(byTestId('alerts-list-container')).toBeVisible();

      await userEvent.click(
        page.getByRole('link', { name: 'Alerts & Notifications' })
      );

      await expect.element(byTestId('notification-landing')).toBeVisible();
      expect(currentUrl()).toBe('/my-data');
    });
  }
);
