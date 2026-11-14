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
import userEvent from '@testing-library/user-event';
import BusinessProcessRowMenu from './BusinessProcessRowMenu';

describe('BusinessProcessRowMenu', () => {
  beforeEach(() => jest.useFakeTimers());

  afterEach(() => jest.useRealTimers());

  it('names its trigger "More actions" on hover and keeps the trigger a single button', async () => {
    render(
      <BusinessProcessRowMenu
        canCreate
        canDelete
        name="o2c"
        onAction={jest.fn()}
      />
    );
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const trigger = screen.getByTestId('business-process-actions-o2c');
    const settle = () =>
      act(async () => {
        jest.advanceTimersByTime(1000);
      });

    await user.hover(trigger);
    await settle();
    await user.unhover(trigger);
    await user.hover(trigger);
    await settle();

    expect(screen.getByRole('tooltip')).toHaveTextContent('label.more-actions');
    expect(screen.getAllByRole('button')).toHaveLength(1);
  });
});
