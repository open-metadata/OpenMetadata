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
import { PageType } from '../../../generated/system/ui/page';
import { useCustomizeStore } from '../../../pages/CustomizablePage/CustomizeStore';
import { GenericWidget } from './GenericWidget';

jest.mock('../../../pages/CustomizablePage/CustomizeStore', () => ({
  useCustomizeStore: jest.fn(),
}));

jest.mock('../../../utils/GenericWidget/GenericWidgetUtils', () => ({
  WIDGET_COMPONENTS: {},
}));

jest.mock(
  '../../common/CustomPropertyTable/CustomPropertiesWidget/CustomPropertiesWidgetEditor',
  () => ({
    CustomPropertiesWidgetEditor: () => <div data-testid="properties-editor" />,
    CustomPropertiesWidgetHeaderInfo: () => null,
  })
);

const renderWidget = (isEditable: boolean) =>
  render(
    <GenericWidget
      isEditView
      handleRemoveWidget={isEditable ? jest.fn() : undefined}
      handleWidgetConfigChange={isEditable ? jest.fn() : undefined}
      selectedGridSize={1}
      widgetKey="KnowledgePanel.CustomProperties"
    />
  );

describe('GenericWidget', () => {
  beforeEach(() => {
    (useCustomizeStore as unknown as jest.Mock).mockReturnValue({
      currentPageType: PageType.Table,
    });
  });

  it('can be moved, removed and configured while editing', () => {
    renderWidget(true);

    expect(screen.getByTestId('drag-widget-button')).toBeInTheDocument();
    expect(screen.getByTestId('remove-widget-button')).toBeInTheDocument();
    expect(screen.getByTestId('widget-settings-button')).toBeInTheDocument();
    expect(
      screen.getByTestId('properties-editor').closest('[inert]')
    ).toBeNull();
  });

  it('offers no edit controls in a read-only grid', () => {
    renderWidget(false);

    expect(screen.queryByTestId('drag-widget-button')).toBeNull();
    expect(screen.queryByTestId('remove-widget-button')).toBeNull();
    expect(screen.queryByTestId('widget-settings-button')).toBeNull();
    expect(
      screen.getByTestId('properties-editor').closest('[inert]')
    ).toBeInTheDocument();
  });
});
