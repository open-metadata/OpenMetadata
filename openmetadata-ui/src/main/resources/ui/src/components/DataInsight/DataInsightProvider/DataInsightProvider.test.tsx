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
import { act, render, screen } from '@testing-library/react';
import DataInsightProvider, {
  useDataInsightProvider,
} from './DataInsightProvider';

jest.mock('../../../rest/KpiAPI', () => ({
  getListKPIs: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../../rest/tagAPI', () => ({
  getTags: jest.fn().mockResolvedValue({ data: [] }),
}));

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockResolvedValue({ hits: { hits: [] } }),
}));

const DAY_IN_MS = 24 * 60 * 60 * 1000;
const BEFORE_MIDNIGHT = new Date('2026-12-17T23:58:00').getTime();
const AFTER_MIDNIGHT = new Date('2026-12-18T00:03:00').getTime();

const ChartFilterProbe = () => {
  const { chartFilter } = useDataInsightProvider();

  return (
    <>
      <span data-testid="start-ts">{chartFilter.startTs}</span>
      <span data-testid="end-ts">{chartFilter.endTs}</span>
    </>
  );
};

const renderProvider = async () => {
  let result: ReturnType<typeof render> | undefined;
  await act(async () => {
    result = render(
      <DataInsightProvider>
        <ChartFilterProbe />
      </DataInsightProvider>
    );
  });

  return result as ReturnType<typeof render>;
};

describe('DataInsightProvider', () => {
  beforeEach(() => {
    jest.useFakeTimers();
  });

  afterEach(() => {
    jest.useRealTimers();
  });

  it('defaults to the last 7 days ending at mount time', async () => {
    jest.setSystemTime(AFTER_MIDNIGHT);
    await renderProvider();

    expect(screen.getByTestId('end-ts')).toHaveTextContent(
      String(AFTER_MIDNIGHT)
    );
    expect(screen.getByTestId('start-ts')).toHaveTextContent(
      String(AFTER_MIDNIGHT - 7 * DAY_IN_MS)
    );
  });

  it('moves the default range to the new day when remounted after midnight', async () => {
    jest.setSystemTime(BEFORE_MIDNIGHT);
    const { unmount } = await renderProvider();

    expect(screen.getByTestId('end-ts')).toHaveTextContent(
      String(BEFORE_MIDNIGHT)
    );

    unmount();
    jest.setSystemTime(AFTER_MIDNIGHT);
    await renderProvider();

    expect(screen.getByTestId('end-ts')).toHaveTextContent(
      String(AFTER_MIDNIGHT)
    );
    expect(screen.getByTestId('start-ts')).toHaveTextContent(
      String(AFTER_MIDNIGHT - 7 * DAY_IN_MS)
    );
  });
});
