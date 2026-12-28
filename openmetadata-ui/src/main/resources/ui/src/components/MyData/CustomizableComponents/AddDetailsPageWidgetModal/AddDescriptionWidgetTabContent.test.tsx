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
import userEvent from '@testing-library/user-event';
import {
  DESCRIPTION_WIDGET,
  TAB_GRID_MAX_COLUMNS,
} from '../../../../constants/CustomizeWidgets.constants';
import { WidgetWidths } from '../../../../enums/CustomizablePage.enum';
import { AddDescriptionWidgetTabContent } from './AddDescriptionWidgetTabContent';

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

const renderContent = (maxGridSizeSupport = TAB_GRID_MAX_COLUMNS) => {
  const onAdd = jest.fn();

  render(
    <AddDescriptionWidgetTabContent
      maxGridSizeSupport={maxGridSizeSupport}
      widget={DESCRIPTION_WIDGET}
      onAdd={onAdd}
      onCancel={jest.fn()}
    />
  );

  return { onAdd };
};

describe('AddDescriptionWidgetTabContent', () => {
  it('starts on Collapsible and adds a small, clamped widget', async () => {
    const { onAdd } = renderContent();

    expect(
      screen.getByRole('radio', { name: /label.collapsible/ })
    ).toBeChecked();
    expect(
      screen.getByTestId('description-widget-preview')
    ).toBeInTheDocument();

    await user.click(screen.getByTestId('add-widget-button'));

    expect(onAdd).toHaveBeenCalledWith(DESCRIPTION_WIDGET, WidgetWidths.small);
  });

  it('adds a large, full-text widget when Full text is picked', async () => {
    const { onAdd } = renderContent();

    await user.click(screen.getByTestId('widget-style-expanded'));

    expect(
      screen.getByRole('radio', { name: /label.full-text/ })
    ).toBeChecked();

    await user.click(screen.getByTestId('add-widget-button'));

    expect(onAdd).toHaveBeenCalledWith(DESCRIPTION_WIDGET, WidgetWidths.large);
  });

  it('blocks Full text when the slot only fits a small widget', async () => {
    renderContent(WidgetWidths.small);

    expect(screen.getByTestId('add-widget-button')).toBeEnabled();

    await user.click(screen.getByTestId('widget-style-expanded'));

    expect(screen.getByTestId('add-widget-button')).toBeDisabled();
    expect(screen.getByTestId('add-widget-summary')).toHaveTextContent(
      'message.can-not-add-widget'
    );
  });
});
