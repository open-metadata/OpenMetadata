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
  CommonWidgetType,
  DESCRIPTION_WIDGET,
  TAB_GRID_MAX_COLUMNS,
  TERMS_TABLE_WIDGET,
} from '../../../../constants/CustomizeWidgets.constants';
import { WidgetWidths } from '../../../../enums/CustomizablePage.enum';
import { AddDetailsPageWidgetTabContent } from './AddDetailsPageWidgetTabContent';

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

const renderContent = (widget: CommonWidgetType) => {
  const onAdd = jest.fn();

  render(
    <AddDetailsPageWidgetTabContent
      maxGridSizeSupport={TAB_GRID_MAX_COLUMNS}
      widget={widget}
      onAdd={onAdd}
      onCancel={jest.fn()}
    />
  );

  return { onAdd };
};

describe('AddDetailsPageWidgetTabContent', () => {
  it('adds the Terms table across the whole tab', async () => {
    const { onAdd } = renderContent(TERMS_TABLE_WIDGET);

    expect(screen.getByTestId('full-size-selector')).toHaveTextContent(
      'label.full-width'
    );

    await user.click(screen.getByTestId('add-widget-button'));

    expect(onAdd).toHaveBeenCalledWith(
      TERMS_TABLE_WIDGET,
      TAB_GRID_MAX_COLUMNS
    );
  });

  it('adds a widget at the size picked', async () => {
    const { onAdd } = renderContent(DESCRIPTION_WIDGET);

    await user.click(screen.getByTestId('large-size-selector'));
    await user.click(screen.getByTestId('add-widget-button'));

    expect(onAdd).toHaveBeenCalledWith(DESCRIPTION_WIDGET, WidgetWidths.large);
  });
});
