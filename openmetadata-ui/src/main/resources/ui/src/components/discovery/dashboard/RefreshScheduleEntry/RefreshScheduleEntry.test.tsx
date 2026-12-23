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
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Settings } from 'luxon';
import {
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { useEnUsTranslations } from '../../../../test/unit/enUsTranslation';
import { RefreshScheduleEntry } from './RefreshScheduleEntry';

// Monday 21 December 2026, when Berlin keeps UTC+01:00.
const NOW = Date.UTC(2026, 11, 21, 10, 28);

// react-aria opens a tooltip on hover only once it has seen the pointer
// move, which has not happened yet in a fresh test file.
const hover = async (element: HTMLElement) => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

  await user.pointer({ target: document.body });
  await user.hover(element);
};

const MON_WED_FRI = [Weekday.Monday, Weekday.Wednesday, Weekday.Friday];

const renderEntry = (enabled: boolean) =>
  render(
    <RefreshScheduleEntry
      schedule={{
        kind: RefreshScheduleKind.DataRefresh,
        enabled,
        days: MON_WED_FRI,
        times: ['06:00'],
        timezone: 'Europe/Berlin',
      }}
    />
  );

const strip = () => screen.getByTestId('refresh-schedule-days');

const weekDays = () => within(strip()).getAllByText(/^[MTWFS]$/);

describe('RefreshScheduleEntry', () => {
  let now: () => number;

  beforeEach(() => {
    now = Settings.now;
    Settings.now = () => NOW;
    useEnUsTranslations();
  });

  afterEach(() => {
    Settings.now = now;
  });

  it('labels a schedule with its zone and marks its days on a named week', () => {
    renderEntry(true);

    expect(screen.getByTestId('refresh-schedule-entry')).toHaveTextContent(
      /^Schedule · UTC\+01:00Mon, Wed, Fri at 06:00/
    );
    expect(weekDays().map((day) => day.dataset.set)).toEqual([
      'true',
      'false',
      'true',
      'false',
      'true',
      'false',
      'false',
    ]);
    expect(weekDays()[0]).toHaveClass('tw:bg-utility-brand-100');
  });

  it('names the days in full on hover, and leaves them to the cadence for screen readers', async () => {
    renderEntry(true);

    expect(strip()).toHaveAttribute('aria-hidden', 'true');

    await hover(strip());

    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'Monday, Wednesday, and Friday'
      )
    );
  });

  it('names the zone behind the offset on hover', async () => {
    renderEntry(true);

    await hover(screen.getByText('UTC+01:00'));

    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent('Europe/Berlin')
    );
  });

  it('labels the times with the zone as the source named it when it has no IANA id', () => {
    render(
      <RefreshScheduleEntry
        schedule={{
          kind: RefreshScheduleKind.DataRefresh,
          enabled: true,
          days: [Weekday.Monday],
          times: ['06:00'],
          sourceTimezone: 'Arabian Standard Time',
        }}
      />
    );

    expect(screen.getByTestId('refresh-schedule-entry')).toHaveTextContent(
      /^Schedule · Arabian Standard TimeMon at 06:00/
    );
  });

  it('draws the days of a switched-off schedule without the running colour', () => {
    renderEntry(false);

    expect(weekDays()[0]).toHaveClass('tw:bg-quaternary');
    expect(weekDays()[0]).not.toHaveClass('tw:bg-utility-brand-100');
  });

  it('shows a query cache refresh by its interval, and why on hover', async () => {
    render(
      <RefreshScheduleEntry
        schedule={{
          kind: RefreshScheduleKind.CacheRefresh,
          intervalMinutes: 60,
          timezone: 'UTC',
        }}
      />
    );

    expect(screen.getByTestId('refresh-schedule-entry')).toHaveTextContent(
      /^Query cacheEvery hour$/
    );
    expect(
      screen.queryByTestId('refresh-schedule-days')
    ).not.toBeInTheDocument();

    await hover(screen.getByText('Every hour'));

    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'Data stays in the source'
      )
    );
  });
});
