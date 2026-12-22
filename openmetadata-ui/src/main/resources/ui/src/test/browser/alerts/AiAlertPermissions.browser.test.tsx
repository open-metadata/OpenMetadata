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
 * AI mode alert pages grant the same controls as the classic ones: the
 * observability alerts list and detail page in the AI shell, and the
 * notification alerts in the settings modal. Personas are the alert roles of
 * playwright/constant/alert.ts, built from their rules.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AlertType } from '../../../generated/events/eventSubscription';
import {
  makeAlert,
  serveAlerts,
  WITHOUT_PERMISSION,
  WITH_PERMISSION,
} from '../fixtures/alerts';
import { Persona, servePersona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { EMPTY_LIST, worker } from '../msw';
import { renderAiApp } from '../renderWithApp';
import { serveNoSettingsSource } from '../settings/platformSettings';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const OBSERVABILITY_ALERT = makeAlert(1, {
  name: 'pw_ai_perm_observability',
  displayName: 'PW AI perm observability',
  alertType: AlertType.Observability,
});

const NOTIFICATION_ALERT = makeAlert(2, {
  name: 'pw_ai_perm_notification',
  displayName: 'PW AI perm notification',
  // A description keeps `--` to the actions cell.
  description: 'Notification alert',
  alertType: AlertType.Notification,
  filteringRules: { resources: ['all'], rules: [], actions: [] },
});

const byTestId = (id: string) => page.getByTestId(id);

const serveAs = (persona: Persona) => {
  servePersona(persona);
  serveSearch({ user: [], team: [] });
  worker.use(
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
  );

  return serveAlerts([OBSERVABILITY_ALERT, NOTIFICATION_ALERT]);
};

const openObservabilityList = async (persona: Persona) => {
  serveAs(persona);
  await renderAiApp('/observability/alerts', persona.user);

  await expect
    .element(
      page.getByRole('link', { name: OBSERVABILITY_ALERT.displayName }),
      {
        timeout: scaled(60_000),
      }
    )
    .toBeVisible();
};

const openObservabilityDetails = async () => {
  await userEvent.click(
    page.getByRole('link', { name: OBSERVABILITY_ALERT.displayName })
  );

  // The page swaps its loader for the body only once permissions resolve.
  await expect
    .element(byTestId('alert-details-ai-page'), { timeout: scaled(30_000) })
    .toBeVisible();
  await expect.element(byTestId('alert-description')).toBeVisible();
};

const openNotificationList = async (persona: Persona) => {
  serveAs(persona);
  await renderSettings('notification/alerts', persona.user);

  await expect
    .element(byTestId(`alert-${NOTIFICATION_ALERT.displayName}`), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

const openNotificationDetails = async () => {
  await userEvent.click(
    byTestId(`alert-${NOTIFICATION_ALERT.displayName}`).getByTestId(
      'alert-name'
    )
  );

  // Rendered once the alert's permissions resolve.
  await expect.element(byTestId('sync-alert-btn')).toBeVisible();
};

describe('AI mode › alert permissions', suiteTimeout(150_000), () => {
  beforeEach(() => {
    serveNoSettingsSource();
  });

  test('Observability: a view-only user gets no create, edit or delete control', async () => {
    await openObservabilityList(WITHOUT_PERMISSION);

    await expect.element(byTestId('add-alert-button')).not.toBeInTheDocument();
    await expect
      .element(byTestId(`alert-edit-${OBSERVABILITY_ALERT.name}`))
      .not.toBeInTheDocument();
    await expect
      .element(byTestId(`alert-delete-${OBSERVABILITY_ALERT.name}`))
      .not.toBeInTheDocument();

    await openObservabilityDetails();

    // Sync stays available to viewers, as in classic.
    await expect.element(byTestId('sync-button')).toBeVisible();
    await expect.element(byTestId('edit-button')).not.toBeInTheDocument();
    await expect.element(byTestId('delete-button')).not.toBeInTheDocument();
    await expect.element(byTestId('edit-owner')).not.toBeInTheDocument();
    await expect.element(byTestId('edit-description')).not.toBeInTheDocument();
  });

  test('Observability: a user with alert permissions gets create, edit and delete controls', async () => {
    await openObservabilityList(WITH_PERMISSION);

    await expect.element(byTestId('add-alert-button')).toBeVisible();
    await expect
      .element(byTestId(`alert-edit-${OBSERVABILITY_ALERT.name}`))
      .toBeEnabled();
    await expect
      .element(byTestId(`alert-delete-${OBSERVABILITY_ALERT.name}`))
      .toBeEnabled();

    await openObservabilityDetails();

    await expect.element(byTestId('edit-button')).toBeVisible();
    await expect.element(byTestId('delete-button')).toBeVisible();
  });

  test('Notification: a view-only user gets no create, edit or delete control', async () => {
    await openNotificationList(WITHOUT_PERMISSION);
    const row = byTestId(`alert-${NOTIFICATION_ALERT.displayName}`);

    // The actions cell shows `--` only once the row's permissions resolve.
    await expect.element(row.getByText('--', { exact: true })).toBeVisible();
    await expect.element(byTestId('add-alert')).not.toBeInTheDocument();
    await expect
      .element(byTestId(`alert-edit-${NOTIFICATION_ALERT.displayName}`))
      .not.toBeInTheDocument();
    await expect
      .element(byTestId(`alert-delete-${NOTIFICATION_ALERT.displayName}`))
      .not.toBeInTheDocument();

    await openNotificationDetails();

    await expect.element(byTestId('edit-alert-btn')).not.toBeInTheDocument();
    await expect.element(byTestId('delete-alert-btn')).not.toBeInTheDocument();
  });

  test('Notification: a user with alert permissions gets create, edit and delete controls', async () => {
    await openNotificationList(WITH_PERMISSION);

    await expect.element(byTestId('add-alert')).toBeVisible();
    await expect
      .element(byTestId(`alert-edit-${NOTIFICATION_ALERT.displayName}`))
      .toBeEnabled();
    await expect
      .element(byTestId(`alert-delete-${NOTIFICATION_ALERT.displayName}`))
      .toBeEnabled();

    await openNotificationDetails();

    await expect.element(byTestId('edit-alert-btn')).toBeVisible();
    await expect.element(byTestId('delete-alert-btn')).toBeVisible();
  });
});
