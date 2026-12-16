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
import { UsageDetails } from '../../../generated/entity/data/table';
import { TableUsageStrip } from './TableUsageStrip.component';

const usageSummary: UsageDetails = {
  date: new Date('2026-12-16'),
  dailyStats: { count: 128, percentileRank: 40 },
  weeklyStats: { count: 842, percentileRank: 68 },
  monthlyStats: { count: 3620, percentileRank: 71 },
};

describe('TableUsageStrip', () => {
  it('shows the daily, weekly and monthly query counts with their periods', () => {
    render(<TableUsageStrip usageSummary={usageSummary} />);

    expect(screen.getByText('label.query-usage:')).toBeInTheDocument();
    expect(screen.getByTestId('usage-daily')).toHaveTextContent(
      'label.last-24-hours128'
    );
    expect(screen.getByTestId('usage-weekly')).toHaveTextContent(
      'label.last-7-days842'
    );
    expect(screen.getByTestId('usage-monthly')).toHaveTextContent(
      'label.last-30-days3,620'
    );
  });

  it('shows the weekly usage percentile', () => {
    render(<TableUsageStrip usageSummary={usageSummary} />);

    expect(screen.getByTestId('usage-percentile')).toHaveTextContent(
      'label.ordinal-percentile'
    );
  });

  it('shows zero for a period the server did not report', () => {
    render(
      <TableUsageStrip
        usageSummary={{ ...usageSummary, monthlyStats: undefined }}
      />
    );

    expect(screen.getByTestId('usage-monthly')).toHaveTextContent(
      'label.last-30-days0'
    );
  });

  it('renders nothing when the table has no usage summary', () => {
    render(<TableUsageStrip />);

    expect(screen.queryByTestId('table-usage-strip')).not.toBeInTheDocument();
  });
});
