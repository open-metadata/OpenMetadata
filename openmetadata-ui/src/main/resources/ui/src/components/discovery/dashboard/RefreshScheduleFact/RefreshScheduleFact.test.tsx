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
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RefreshScheduleFact } from './RefreshScheduleFact';

// react-aria opens a tooltip on hover only once it has seen the pointer
// move, which has not happened yet in a fresh test file.
const hover = async (element: HTMLElement) => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

  await user.pointer({ target: document.body });
  await user.hover(element);
};

describe('RefreshScheduleFact', () => {
  it('shows the label over the value', () => {
    render(
      <RefreshScheduleFact
        dataTestId="last-successful-refresh"
        label="Last successful refresh"
        value="3 hours ago"
      />
    );

    expect(screen.getByTestId('last-successful-refresh')).toHaveTextContent(
      /^Last successful refresh3 hours ago$/
    );
  });

  it('shows the exact value on hovering it', async () => {
    render(
      <RefreshScheduleFact
        dataTestId="last-successful-refresh"
        label="Last successful refresh"
        tooltip="Dec 21, 2026, 07:28 AM UTC+00:00"
        value="3 hours ago"
      />
    );

    await hover(screen.getByText('3 hours ago'));

    await waitFor(() =>
      expect(screen.getByRole('tooltip')).toHaveTextContent(
        'Dec 21, 2026, 07:28 AM UTC+00:00'
      )
    );
  });

  it('shows what it is given under the value', () => {
    render(
      <RefreshScheduleFact
        dataTestId="refresh-schedule-entry"
        label="Schedule"
        value="Every day at 02:00">
        <span>week</span>
      </RefreshScheduleFact>
    );

    expect(screen.getByTestId('refresh-schedule-entry')).toHaveTextContent(
      /^ScheduleEvery day at 02:00week$/
    );
  });
});
