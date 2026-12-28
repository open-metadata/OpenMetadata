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
  TAB_GRID_MAX_COLUMNS,
  TERMS_TABLE_WIDGET,
} from '../../../../constants/CustomizeWidgets.constants';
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
  it('hides the size picker and adds the single-size Terms table across the whole tab', async () => {
    const { onAdd } = renderContent(TERMS_TABLE_WIDGET);

    expect(
      screen.queryByTestId('size-selector-button')
    ).not.toBeInTheDocument();

    await user.click(screen.getByTestId('add-widget-button'));

    expect(onAdd).toHaveBeenCalledWith(
      TERMS_TABLE_WIDGET,
      TAB_GRID_MAX_COLUMNS
    );
  });
});
