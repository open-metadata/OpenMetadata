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
import { waitFor } from '@testing-library/react';
import {
  fetchCountOfIncidentStatusTypeByDays,
  fetchIncidentTimeMetrics,
} from '../../../rest/dataQualityDashboardAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import IncidentManagerPageWidgets from './IncidentManagerPageWidgets';

const DAY_MS = 24 * 60 * 60 * 1000;

jest.mock('../../../rest/dataQualityDashboardAPI', () => ({
  fetchCountOfIncidentStatusTypeByDays: jest
    .fn()
    .mockResolvedValue({ data: [] }),
  fetchIncidentTimeMetrics: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../Visualisations/Chart/CustomAreaChart.component', () =>
  jest.fn().mockImplementation(() => null)
);

const mockFetchCounts = fetchCountOfIncidentStatusTypeByDays as jest.Mock;
const mockFetchTimes = fetchIncidentTimeMetrics as jest.Mock;

const getRequestedFilters = () => [
  ...mockFetchCounts.mock.calls.map(([, filters]) => filters),
  ...mockFetchTimes.mock.calls.map(([, filters]) => filters),
];

describe('IncidentManagerPageWidgets', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('should request the last 60 days for every card when no range is selected', async () => {
    const now = Date.now();

    renderWithQueryClient(<IncidentManagerPageWidgets />);

    await waitFor(() => expect(getRequestedFilters()).toHaveLength(4));

    getRequestedFilters().forEach(({ startTs, endTs }) => {
      expect(startTs).toBeLessThanOrEqual(now - 60 * DAY_MS);
      expect(startTs).toBeGreaterThan(now - 61 * DAY_MS);
      expect(endTs).toBeGreaterThanOrEqual(now);
    });
  });

  it('should request the selected range for every card', async () => {
    const range = { startTs: 1729468800000, endTs: 1729555199999 };

    renderWithQueryClient(<IncidentManagerPageWidgets {...range} />);

    await waitFor(() => expect(getRequestedFilters()).toHaveLength(4));

    expect(getRequestedFilters()).toEqual([range, range, range, range]);
  });
});
