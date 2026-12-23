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
import { RefreshScheduleFact } from './RefreshScheduleFact';

describe('RefreshScheduleFact', () => {
  it('shows the label, the value and the second line in reading order', () => {
    render(
      <RefreshScheduleFact
        dataTestId="next-refresh"
        hint="in 5 hours"
        label="Next refresh"
        value="Dec 21, 2026, 03:28 PM (UTC+00:00)"
      />
    );

    expect(screen.getByTestId('next-refresh')).toHaveTextContent(
      'Next refreshDec 21, 2026, 03:28 PM (UTC+00:00)in 5 hours'
    );
  });

  it('leaves out a second line it was not given', () => {
    render(
      <RefreshScheduleFact
        dataTestId="next-refresh"
        label="Next refresh"
        value="None while the schedule is off"
      />
    );

    expect(screen.getByTestId('next-refresh')).toHaveTextContent(
      /^Next refreshNone while the schedule is off$/
    );
  });
});
