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
 * playwright/e2e/Features/CronValidations.spec.ts: an app's custom schedule
 * describes a valid cron in words, names what is wrong with an invalid one,
 * and an invalid cron is never saved.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { scaled, suiteTimeout } from '../timeouts';
import { serveApps } from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const FIELD_COUNT =
  'Cron expression must have exactly 5 fields (minute hour day-of-month month day-of-week)';
const DAY_OF_WEEK =
  'Invalid day-of-week field. Must be 0-6, *, */n, or comma-separated values';
const TOO_FREQUENT =
  'Cron schedule too frequent. Please choose at least 1-hour intervals.';

const error = () => page.getByTestId('custom-cron-error');
const saveButton = () =>
  page.getByTestId('app-schedule-footer').getByTestId('save-button');

const setCron = (cron: string) =>
  userEvent.fill(
    page.getByTestId('custom-cron-input').getByRole('textbox'),
    cron
  );

/** Opens Data Retention's schedule form on a custom cron. */
const openCustomSchedule = async () => {
  await renderSettings('applications');
  const card = page.getByTestId('data-retention-application-card');

  await expect.element(card, { timeout: scaled(30_000) }).toBeVisible();

  await userEvent.click(card.getByTestId('config-btn'));
  await userEvent.click(page.getByTestId('edit-button'));
  await userEvent.click(page.getByTestId('schedular-schedule'));
  await userEvent.click(page.getByTestId('frequency-custom'));

  await expect.element(page.getByTestId('custom-cron-input')).toBeVisible();
};

const expectValid = async (cron: string, description: string) => {
  await setCron(cron);

  await expect.element(page.getByText(description)).toBeInTheDocument();
  await expect.element(error()).not.toBeInTheDocument();
};

const expectInvalid = async (cron: string, message: string | RegExp) => {
  await setCron(cron);

  await expect.element(error()).toHaveTextContent(message);
  await expect.element(saveButton()).toBeDisabled();
};

describe('App schedule cron validation', suiteTimeout(120_000), () => {
  test('valid crons are described, invalid ones explained and never saved', async () => {
    serveNoSettingsSource();
    const server = serveApps();
    await openCustomSchedule();

    await expectValid('0 0 * * *', 'At 12:00 AM, every day');
    // The field count is checked before any one field.
    await expectInvalid('0 0 1/3 * * 1', FIELD_COUNT);
    await expectValid('0 0 * * 1-6', 'At 12:00 AM, Monday through Saturday');
    await expectInvalid('0/1 0 * * *', TOO_FREQUENT);
    await expectInvalid('0/1 0 * * * 1', FIELD_COUNT);
    await expectInvalid('0 0 * * 7', DAY_OF_WEEK);
    await expectInvalid('0 0 * * 1 7', FIELD_COUNT);
    await expectInvalid('0 0 * * 1 7 67', FIELD_COUNT);
    await expectInvalid('0 0 * * 0-7', DAY_OF_WEEK);
    await expectInvalid('0 0 * * 7-9', DAY_OF_WEEK);
    await expectInvalid('0 0 * * -1-9', DAY_OF_WEEK);
    await expectValid('0 18 * * Fri\t', 'At 06:00 PM, only on Friday');

    // A zero step is invalid in any field (cronstrue rejects it), so the form
    // names the field rather than sending the schedule.
    for (const [cron, field] of [
      ['0 0 */0 * *', 'day-of-month'],
      ['0 0 * * */0', 'day-of-week'],
      ['0 */0 * * *', 'hour'],
      ['0 0 1 */0 *', 'month'],
      ['*/0 0 * * *', 'minute'],
    ]) {
      await expectInvalid(cron, new RegExp(`^Invalid ${field} field\\.`));
    }

    expect(server.patches).toHaveLength(0);

    await expectValid('0 0 */2 * *', 'every 2 days');

    await expect.element(saveButton()).toBeEnabled();

    await userEvent.click(saveButton());

    await expect.poll(() => server.patches).toHaveLength(1);
    expect(server.patches[0]).toEqual([
      expect.objectContaining({
        path: '/appSchedule/cronExpression',
        value: '0 0 */2 * *',
      }),
    ]);
  });
});
