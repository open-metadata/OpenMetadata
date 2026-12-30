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
import userEvent from '@testing-library/user-event';
import WidgetCard from './WidgetCard';

describe('WidgetCard', () => {
  it('names its collapse toggle by what a press does, as one button', () => {
    const onExpandStateChange = jest.fn();
    render(
      <WidgetCard title="Test Suites" onExpandStateChange={onExpandStateChange}>
        <span>Card body</span>
      </WidgetCard>
    );

    expect(screen.getAllByRole('button')).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: 'label.collapse' }));

    expect(onExpandStateChange).toHaveBeenCalledWith(false);
    expect(screen.queryByText('Card body')).not.toBeInTheDocument();
    expect(
      screen.getByRole('button', { name: 'label.expand' })
    ).toBeInTheDocument();
  });

  it('shows the full title in a tooltip when it is truncated', async () => {
    jest
      .spyOn(HTMLElement.prototype, 'clientWidth', 'get')
      .mockReturnValue(100);
    jest
      .spyOn(HTMLElement.prototype, 'scrollWidth', 'get')
      .mockReturnValue(200);

    const title = 'Key Personnel and Stewardship Contacts';
    render(
      <WidgetCard title={title}>
        <span>Card body</span>
      </WidgetCard>
    );

    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    // react-aria opens hover tooltips only after it has seen a pointer move.
    fireEvent.mouseMove(document);
    await user.hover(screen.getByText(title));

    expect(await screen.findByRole('tooltip')).toHaveTextContent(title);
    expect(screen.getAllByRole('button')).toHaveLength(1);

    jest.restoreAllMocks();
  });
});
