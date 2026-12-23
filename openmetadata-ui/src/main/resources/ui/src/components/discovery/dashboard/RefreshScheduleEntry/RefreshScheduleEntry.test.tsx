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
import { render, screen, within } from '@testing-library/react';
import {
  RefreshScheduleKind,
  Weekday,
} from '../../../../generated/type/refreshSchedule';
import { useEnUsTranslations } from '../../../../test/unit/enUsTranslation';
import { RefreshScheduleEntry } from './RefreshScheduleEntry';

describe('RefreshScheduleEntry', () => {
  beforeEach(() => {
    useEnUsTranslations();
  });

  it('marks the set days on a week strip that assistive tech skips', () => {
    render(
      <RefreshScheduleEntry
        schedule={{
          kind: RefreshScheduleKind.DataRefresh,
          enabled: true,
          days: [Weekday.Monday, Weekday.Wednesday, Weekday.Friday],
          times: ['06:00'],
          timezone: 'Europe/Berlin',
        }}
        source="Power BI"
      />
    );
    const week = screen.getByTestId('refresh-schedule-days');
    const days = within(week).getAllByText(/^[MTWFS]$/);

    expect(screen.getByText('Mon, Wed, Fri at 06:00')).toBeInTheDocument();
    expect(
      screen.getByText('Europe/Berlin · scheduled refresh')
    ).toBeInTheDocument();
    expect(week).toHaveAttribute('aria-hidden', 'true');
    expect(days.map((day) => day.dataset.set)).toEqual([
      'true',
      'false',
      'true',
      'false',
      'true',
      'false',
      'false',
    ]);
  });

  it('shows no state or week for a schedule with nothing to run', () => {
    render(
      <RefreshScheduleEntry
        schedule={{ kind: RefreshScheduleKind.DataRefresh, enabled: false }}
        source="Power BI"
      />
    );

    expect(screen.getByText('Not scheduled')).toBeInTheDocument();
    expect(
      screen.getByText('No scheduled refresh is on in Power BI')
    ).toBeInTheDocument();
    expect(screen.queryByText('Off')).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('refresh-schedule-days')
    ).not.toBeInTheDocument();
  });
});
