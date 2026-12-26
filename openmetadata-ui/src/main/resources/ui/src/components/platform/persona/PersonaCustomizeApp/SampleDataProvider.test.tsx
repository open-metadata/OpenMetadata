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
import { getWidgetFromKey } from '../../../../utils/CustomizableLandingPageUtils';
import customizeMyDataPageClassBase from '../../../../utils/CustomizeMyDataPageClassBase';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import SampleDataProvider from './SampleDataProvider';

const handleRemoveWidget = jest.fn();

const renderWidget = (i: string, mode: PersonaAppMode) =>
  render(
    <SampleDataProvider mode={mode}>
      {getWidgetFromKey({
        handleRemoveWidget,
        isEditView: mode === 'edit',
        widgetConfig: { h: 3, i, static: false, w: 1, x: 0, y: 0 },
      })}
    </SampleDataProvider>
  );

describe('SampleDataProvider', () => {
  beforeEach(() => {
    jest
      .spyOn(customizeMyDataPageClassBase, 'getWidgetsFromKey')
      .mockReturnValue(() => <div data-testid="live-widget" />);
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  it.each<[string, PersonaAppMode]>([
    ['KnowledgePanel.Domains', 'preview'],
    ['KnowledgePanel.Domains-12', 'edit'],
    ['KnowledgePanel.DataProducts', 'preview'],
    // Its rule is part of the layout and is set inside the widget.
    ['KnowledgePanel.CuratedAssets-3', 'edit'],
  ])('renders %s for real in %s', (key, mode) => {
    renderWidget(key, mode);

    expect(screen.getByTestId('live-widget')).toBeInTheDocument();
  });

  // The real ones would list the admin's tasks and data, and resolve tasks.
  it.each<[string, PersonaAppMode]>([
    ['KnowledgePanel.MyTask', 'preview'],
    ['KnowledgePanel.MyTask-7', 'edit'],
    ['KnowledgePanel.CuratedAssets', 'preview'],
    ['KnowledgePanel.AddedByADistribution', 'preview'],
  ])('shows a picture instead of %s in %s', (key, mode) => {
    renderWidget(key, mode);

    expect(screen.queryByTestId('live-widget')).toBeNull();
    expect(screen.getByTestId(/^sample-widget-/)).toBeInTheDocument();
  });

  it('can still be removed while editing, but not in preview', () => {
    const { unmount } = renderWidget('KnowledgePanel.MyTask-7', 'edit');
    fireEvent.click(
      screen.getByTestId('remove-widget-KnowledgePanel.MyTask-7')
    );

    expect(handleRemoveWidget).toHaveBeenCalledWith('KnowledgePanel.MyTask-7');

    unmount();
    renderWidget('KnowledgePanel.MyTask-7', 'preview');

    expect(screen.queryByRole('button')).toBeNull();
  });
});
