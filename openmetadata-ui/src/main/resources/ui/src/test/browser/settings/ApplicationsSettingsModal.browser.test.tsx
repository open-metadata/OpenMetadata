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
import { DateTime } from 'luxon';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { pickDate } from '../entity-matrix/entityMatrix';
import { scaled, suiteTimeout } from '../timeouts';
import {
  APP_NAME,
  dataInsightsReportApp,
  dataRetentionApp,
  DATA_INSIGHTS_DEFINITION,
  DATA_INSIGHTS_REPORT_DEFINITION,
  DATA_RETENTION_DEFINITION,
  serveApps,
} from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const APP_CARD = 'data-retention-application-card';

const toast = (text: string) =>
  expect.element(page.getByText(text).first()).toBeVisible();

const openApplications = async () => {
  await renderSettings('applications');

  await expect
    .element(page.getByTestId(APP_CARD), { timeout: scaled(30_000) })
    .toBeVisible();
};

const openAppDetail = async () => {
  await userEvent.click(page.getByTestId(APP_CARD).getByTestId('config-btn'));

  await expect.element(page.getByTestId('app-detail')).toBeVisible();
};

/**
 * From the installed list, opens `card` in the marketplace and walks the
 * install wizard up to its Configure step.
 */
const startInstall = async (card: string) => {
  await userEvent.click(page.getByTestId('browse-apps'));
  await userEvent.click(page.getByTestId(card));
  await userEvent.click(page.getByTestId('install-application'));

  await expect.element(page.getByTestId('authorize-card')).toBeVisible();

  await userEvent.click(page.getByTestId('next-button'));
};

const installFooter = () =>
  page.getByTestId('app-install-footer').getByTestId('next-button');

const configFooter = () =>
  page.getByTestId('app-config-footer').getByTestId('save-button');

/** A boolean config field's card, by field name. */
const configToggle = (field: string) =>
  page.getByTestId(`toggle-card-${field}`);

// The switch input is visually hidden; the user clicks its track.
const flip = (card: ReturnType<typeof configToggle>) =>
  userEvent.click(card.getByTestId('toggle-root'));

const pickDay = async (day: string) => {
  await userEvent.click(page.getByTestId('day-options').getByRole('button'));
  await userEvent.click(page.getByRole('option', { name: day, exact: true }));
};

const confirmAppAction = async () => {
  await expect.element(page.getByTestId('app-action-confirm')).toBeVisible();

  await userEvent.click(page.getByTestId('app-action-confirm-confirm'));
};

describe('Profile › Applications', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveNoSettingsSource();
  });

  test('lists installed apps and opens an app with its header details', async () => {
    serveApps();
    await openApplications();
    await openAppDetail();

    await expect
      .element(page.getByTestId('profile-content-header-title'))
      .toHaveTextContent('Data Retention');
    await expect
      .element(page.getByTestId('app-meta'))
      .toHaveTextContent(/Installed/);
    await expect
      .element(page.getByTestId('app-meta'))
      .toHaveTextContent(/Developed by/);
    await expect
      .element(page.getByRole('tab', { name: 'Schedule' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Configuration' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Recent Runs' }))
      .toBeVisible();
  });

  test('edits the schedule', async () => {
    const server = serveApps();
    await openApplications();
    await openAppDetail();
    await userEvent.click(page.getByTestId('edit-button'));

    await expect
      .element(page.getByTestId('update-schedule-form'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('update-schedule-modal'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('schedular-schedule'));

    await expect.element(page.getByTestId('cron-container')).toBeVisible();

    await userEvent.click(page.getByTestId('frequency-week'));
    await userEvent.click(page.getByTestId('day-options').getByRole('button'));
    await userEvent.click(
      page.getByRole('option', { name: 'Wednesday', exact: true })
    );
    await userEvent.click(
      page.getByTestId('app-schedule-footer').getByTestId('save-button')
    );

    await expect.poll(() => server.patches.length).toBe(1);

    expect(server.patches[0]).toEqual([
      expect.objectContaining({
        path: '/appSchedule/cronExpression',
        value: expect.stringMatching(/ \* \* 3$/),
      }),
    ]);

    await toast('Schedule saved successfully');

    await expect
      .element(page.getByTestId('cron-string'))
      .toHaveTextContent(/Wednesday/);
  });

  test('saves configuration from the footer with hints toggled on', async () => {
    const server = serveApps();
    await openApplications();
    await openAppDetail();
    await userEvent.click(page.getByRole('tab', { name: 'Configuration' }));
    const hintToggle = page.getByTestId('show-hint-toggle');

    await expect.element(hintToggle).toBeVisible();

    await userEvent.click(hintToggle);

    await expect.element(hintToggle.getByRole('switch')).toBeChecked();

    const field = page.getByCSS('[id="root/changeEventRetentionPeriod"]');
    await userEvent.fill(field, '8');
    await userEvent.click(
      page.getByTestId('app-config-footer').getByTestId('save-button')
    );

    await expect.poll(() => server.configures.length).toBe(1);

    expect(server.configures[0]).toMatchObject({
      changeEventRetentionPeriod: 8,
    });
    expect(server.patches).toEqual([
      [
        {
          op: 'replace',
          path: '/appConfiguration/changeEventRetentionPeriod',
          value: 8,
        },
      ],
    ]);

    await toast('Configuration saved successfully');

    await expect.element(field).toHaveValue(8);
  });

  test('disables and restores the app from the three-dot menu', async () => {
    const server = serveApps();
    await openApplications();
    await openAppDetail();

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('disable-button'));
    await confirmAppAction();

    await toast('Application disabled successfully');

    await expect.element(page.getByTestId('applications-panel')).toBeVisible();
    expect(server.deletes).toEqual([{ name: APP_NAME, hardDelete: 'false' }]);
    // A disabled app leaves the default (enabled) list.
    await expect.element(page.getByTestId(APP_CARD)).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('show-disabled'));
    const disabledCard = page.getByTestId(APP_CARD);

    await expect
      .element(disabledCard.getByTestId('disabled-badge'))
      .toBeVisible();

    await openAppDetail();

    await expect
      .element(page.getByTestId('runtime-disabled-badge'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('restore-button'));
    await confirmAppAction();

    await toast('Application enabled successfully');

    expect(server.restores).toEqual(['app-data-retention']);
  });

  test('uninstalls the app and installs it again from the marketplace', async () => {
    const server = serveApps();
    await openApplications();
    await openAppDetail();

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('uninstall-button'));
    await confirmAppAction();

    await toast('Application uninstalled successfully');

    expect(server.deletes).toEqual([{ name: APP_NAME, hardDelete: 'true' }]);

    await userEvent.click(page.getByTestId('browse-apps'));
    await userEvent.click(page.getByTestId(APP_CARD));
    const installButton = page.getByTestId('install-application');

    await expect.element(installButton).toBeEnabled();
    await expect.element(page.getByTestId('app-resources')).toBeVisible();

    await userEvent.click(installButton);

    await expect.element(page.getByTestId('authorize-card')).toBeVisible();

    await userEvent.click(page.getByTestId('next-button'));
    await userEvent.click(
      page.getByTestId('app-config-footer').getByTestId('save-button')
    );

    await expect.element(page.getByTestId('cron-container')).toBeVisible();

    await userEvent.click(
      page.getByTestId('app-install-footer').getByTestId('next-button')
    );

    await expect.poll(() => server.installs.length).toBe(1);

    expect(server.installs[0]).toMatchObject({ name: APP_NAME });

    await toast('Application installed successfully');

    await expect.element(page.getByTestId(APP_CARD)).toBeVisible();
  });

  test('installs Data Insights Report on its weekly schedule, moved to Friday', async () => {
    const server = serveApps(
      [dataRetentionApp()],
      [DATA_RETENTION_DEFINITION, DATA_INSIGHTS_REPORT_DEFINITION]
    );
    await openApplications();
    await startInstall('data-insights-report-application-card');
    await userEvent.click(configFooter());

    // The report goes out weekly: no other frequency is offered.
    await expect
      .element(page.getByTestId('frequency-week'))
      .toHaveAttribute('aria-pressed', 'true');
    await expect
      .element(page.getByTestId('frequency-day'))
      .not.toBeInTheDocument();

    await pickDay('Friday');
    await userEvent.click(installFooter());

    await expect.poll(() => server.installs.length).toBe(1);

    expect(server.installs[0]).toMatchObject({
      name: 'DataInsightsReportApplication',
      appConfiguration: { sendToAdmins: true, sendToTeams: true },
      appSchedule: { cronExpression: '0 0 * * 5' },
    });

    await toast('Application installed successfully');

    await expect
      .element(page.getByTestId('data-insights-report-application-card'))
      .toBeVisible();
  });

  test('edits Data Insights Report: Wednesday 01:00, then stops sending to admins and teams', async () => {
    const server = serveApps([dataInsightsReportApp()]);
    await renderSettings('applications/DataInsightsReportApplication');
    await userEvent.click(page.getByTestId('edit-button'), {
      timeout: scaled(30_000),
    });

    await expect.element(page.getByTestId('cron-container')).toBeVisible();

    await userEvent.click(page.getByTestId('frequency-week'));
    await pickDay('Wednesday');
    await userEvent.click(
      page.getByTestId('time-picker').getByRole('spinbutton', { name: /hour/i })
    );
    // Segments advance on their own: hour, minute, then the day period.
    await userEvent.keyboard('0100a');
    await userEvent.click(
      page.getByTestId('app-schedule-footer').getByTestId('save-button')
    );

    await expect.poll(() => server.patches.length).toBe(1);

    expect(server.patches[0]).toContainEqual(
      expect.objectContaining({
        path: '/appSchedule/cronExpression',
        value: '0 1 * * 3',
      })
    );

    await toast('Schedule saved successfully');

    await expect
      .element(page.getByTestId('cron-string'))
      .toHaveTextContent('At 01:00 AM, only on Wednesday');

    await userEvent.click(page.getByRole('tab', { name: 'Configuration' }));
    await flip(configToggle('sendToAdmins'));
    await flip(configToggle('sendToTeams'));
    await userEvent.click(configFooter());

    await expect.poll(() => server.configures.length).toBe(1);

    expect(server.configures[0]).toEqual({
      sendToAdmins: false,
      sendToTeams: false,
    });

    await toast('Configuration saved successfully');

    await expect
      .element(configToggle('sendToAdmins').getByRole('switch'))
      .not.toBeChecked();
    await expect
      .element(configToggle('sendToTeams').getByRole('switch'))
      .not.toBeChecked();
  });

  test('installs Data Insights with a backfill window and a daily schedule', async () => {
    const server = serveApps(
      [dataRetentionApp()],
      [DATA_RETENTION_DEFINITION, DATA_INSIGHTS_DEFINITION]
    );
    const start = DateTime.now();
    const end = start.plus({ days: 5 });
    await openApplications();
    await startInstall('data-insights-application-card');
    await flip(configToggle('enabled').filter({ hasText: 'Enable Backfill' }));
    await pickDate(
      page
        .getByCSS('[id="root/backfillConfiguration/startDate"]')
        .getByRole('button'),
      start.toJSDate()
    );
    await pickDate(
      page
        .getByCSS('[id="root/backfillConfiguration/endDate"]')
        .getByRole('button'),
      end.toJSDate()
    );
    await userEvent.click(configFooter());
    await userEvent.click(page.getByTestId('frequency-day'));

    await expect
      .element(page.getByTestId('frequency-day'))
      .toHaveAttribute('aria-pressed', 'true');

    await userEvent.click(installFooter());

    await expect.poll(() => server.installs.length).toBe(1);

    expect(server.installs[0]).toMatchObject({
      name: 'DataInsightsApplication',
      appConfiguration: {
        backfillConfiguration: {
          enabled: true,
          startDate: start.toISODate(),
          endDate: end.toISODate(),
        },
      },
      appSchedule: { cronExpression: '0 0 * * *' },
    });

    await toast('Application installed successfully');

    await expect
      .element(page.getByTestId('data-insights-application-card'))
      .toBeVisible();
  });
});
