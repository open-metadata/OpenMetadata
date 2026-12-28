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
import { fireEvent, render, screen } from '@testing-library/react';
import { Health } from '../../../generated/api/data/metricObservability';
import MetricListHealth from './MetricListHealth';

const METRIC_ID = 'metric-1';
const HEALTH_PILL_TEST_ID = 'metric-health-pill';
const retry = jest.fn();

describe('MetricListHealth', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('renders the health and score it is given', () => {
    render(
      <MetricListHealth
        healthState={{
          observability: { health: Health.Healthy, score: 96 },
          isLoading: false,
          hasError: false,
          retry,
        }}
        metricId={METRIC_ID}
      />
    );

    expect(
      screen.getByTestId(`${HEALTH_PILL_TEST_ID}-score`)
    ).toHaveTextContent('96');
    expect(screen.getByTestId(HEALTH_PILL_TEST_ID)).toHaveAccessibleName(
      'label.healthy 96'
    );
    expect(screen.getByTestId('metric-health-slot-metric-1')).toHaveAttribute(
      'aria-busy',
      'false'
    );
  });

  it('shows the loading state until the batch has been requested', () => {
    render(<MetricListHealth metricId={METRIC_ID} />);

    expect(
      screen.getByTestId('metric-health-pill-loading')
    ).toBeInTheDocument();
    expect(screen.getByRole('group', { name: 'label.health' })).toHaveAttribute(
      'aria-busy',
      'true'
    );
  });

  it('shows unknown health when the server returned no summary for the metric', () => {
    render(
      <MetricListHealth
        healthState={{ isLoading: false, hasError: false, retry }}
        metricId={METRIC_ID}
      />
    );

    expect(screen.getByTestId(HEALTH_PILL_TEST_ID)).toHaveTextContent(
      'label.unknown'
    );
  });

  it('shows unknown health and retries a failed batch', () => {
    render(
      <MetricListHealth
        healthState={{ isLoading: false, hasError: true, retry }}
        metricId={METRIC_ID}
      />
    );

    expect(screen.getByTestId(HEALTH_PILL_TEST_ID)).toHaveTextContent(
      'label.unknown'
    );

    fireEvent.click(screen.getByTestId('retry-metric-health-metric-1'));

    expect(retry).toHaveBeenCalledTimes(1);
  });
});
