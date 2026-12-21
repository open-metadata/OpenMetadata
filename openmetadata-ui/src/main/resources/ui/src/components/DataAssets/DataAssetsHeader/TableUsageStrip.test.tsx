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
import { render, screen } from '@testing-library/react';
import { useTranslation } from 'react-i18next';
import { UsageDetails } from '../../../generated/entity/data/table';
import { TableUsageStrip } from './TableUsageStrip';

const usageSummary: UsageDetails = {
  date: new Date('2026-12-16'),
  dailyStats: { count: 128, percentileRank: 40 },
  weeklyStats: { count: 842, percentileRank: 68 },
  monthlyStats: { count: 3620, percentileRank: 71 },
};

describe('TableUsageStrip', () => {
  // The global mock drops interpolation values; echo them so the percentile
  // and the date can be asserted.
  beforeEach(() => {
    (useTranslation as jest.Mock).mockReturnValue({
      t: (key: string, values?: Record<string, unknown>) =>
        values ? `${key} ${JSON.stringify(values)}` : key,
    });
  });

  it('shows the daily, weekly and monthly query counts with their periods', () => {
    render(<TableUsageStrip usageSummary={usageSummary} />);

    expect(screen.getByText('label.query-usage:')).toBeInTheDocument();
    expect(screen.getByTestId('usage-daily')).toHaveTextContent(
      '128label.last-24-hours'
    );
    expect(screen.getByTestId('usage-weekly')).toHaveTextContent(
      '842label.last-7-days'
    );
    expect(screen.getByTestId('usage-monthly')).toHaveTextContent(
      '3,620label.last-30-days'
    );
  });

  it('shows the weekly usage percentile', () => {
    render(<TableUsageStrip usageSummary={usageSummary} />);

    expect(screen.getByTestId('usage-percentile')).toHaveTextContent(
      'label.ordinal-percentile {"number":"68","ordinal":"68label.ordinal-suffix-th"}'
    );
  });

  it('rounds the percentile to a whole number before ordinalizing it', () => {
    render(
      <TableUsageStrip
        usageSummary={{
          ...usageSummary,
          weeklyStats: { count: 842, percentileRank: 72.6 },
        }}
      />
    );

    expect(screen.getByTestId('usage-percentile')).toHaveTextContent(
      'label.ordinal-percentile {"number":"73","ordinal":"73label.ordinal-suffix-rd"}'
    );
  });

  it('shows the date the counts end on, without shifting it by time zone', () => {
    render(<TableUsageStrip usageSummary={usageSummary} />);

    expect(screen.getByTestId('usage-as-of')).toHaveTextContent(
      'label.as-of-date {"date":"Dec 16, 2026"}'
    );
  });

  it('shows zero for a period the server did not report', () => {
    render(
      <TableUsageStrip
        usageSummary={{ ...usageSummary, monthlyStats: undefined }}
      />
    );

    expect(screen.getByTestId('usage-monthly')).toHaveTextContent(
      '0label.last-30-days'
    );
  });

  it('shows zero for a missing daily period rather than failing', () => {
    render(
      <TableUsageStrip
        usageSummary={{
          ...usageSummary,
          dailyStats: undefined as unknown as UsageDetails['dailyStats'],
        }}
      />
    );

    expect(screen.getByTestId('usage-daily')).toHaveTextContent(
      '0label.last-24-hours'
    );
  });

  it('renders nothing when the table has no usage summary', () => {
    render(<TableUsageStrip />);

    expect(screen.queryByTestId('table-usage-strip')).not.toBeInTheDocument();
  });

  it('renders nothing for the all-zero summary the server sends a table with no usage', () => {
    const zero = { count: 0, percentileRank: 0 };
    render(
      <TableUsageStrip
        usageSummary={{
          ...usageSummary,
          dailyStats: zero,
          weeklyStats: zero,
          monthlyStats: zero,
        }}
      />
    );

    expect(screen.queryByTestId('table-usage-strip')).not.toBeInTheDocument();
  });

  it('shows the strip when only the monthly count is non-zero', () => {
    const zero = { count: 0, percentileRank: 0 };
    render(
      <TableUsageStrip
        usageSummary={{
          ...usageSummary,
          dailyStats: zero,
          weeklyStats: zero,
          monthlyStats: { count: 5, percentileRank: 12 },
        }}
      />
    );

    expect(screen.getByTestId('usage-monthly')).toHaveTextContent(
      '5label.last-30-days'
    );
  });
});
