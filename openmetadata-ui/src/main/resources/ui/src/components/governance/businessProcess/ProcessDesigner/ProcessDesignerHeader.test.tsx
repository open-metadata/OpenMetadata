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

import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ROUTES } from '../../../../constants/constants';
import ProcessDesignerHeader from './ProcessDesignerHeader';

const renderHeader = (canEdit: boolean) =>
  render(
    <MemoryRouter>
      <ProcessDesignerHeader
        actions={
          <>
            <button type="button">Import</button>
            <button type="button">Export</button>
          </>
        }
        canEdit={canEdit}
        fullyQualifiedName="orders-flow"
        isPublishing={false}
        isSaving={false}
        title="Orders flow"
        onPublish={jest.fn()}
        onSaveDraft={jest.fn()}
      />
    </MemoryRouter>
  );

const buttonNames = () =>
  within(screen.getByTestId('process-designer-actions'))
    .getAllByRole('button')
    .map((button) => button.textContent);

describe('ProcessDesignerHeader actions', () => {
  it('orders Import, Export, a divider, then Save draft and Publish', () => {
    renderHeader(true);
    const actions = screen.getByTestId('process-designer-actions');
    const divider = within(actions).getByRole('separator');
    const [exportButton, saveButton] = [
      within(actions).getByText('Export'),
      within(actions).getByText('label.save-draft'),
    ];

    expect(buttonNames()).toEqual([
      'Import',
      'Export',
      'label.save-draft',
      'label.publish',
    ]);
    expect(
      exportButton.compareDocumentPosition(divider) &
        Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
    expect(
      divider.compareDocumentPosition(saveButton) &
        Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
  });

  it('shows a viewer the other actions without a divider', () => {
    renderHeader(false);

    expect(buttonNames()).toEqual(['Import', 'Export']);
    expect(screen.queryByRole('separator')).toBeNull();
  });

  it('links the breadcrumb back to the list inside a labelled navigation landmark', () => {
    renderHeader(true);

    expect(
      within(
        screen.getByRole('navigation', { name: 'label.breadcrumb' })
      ).getByRole('link', { name: 'label.business-process-plural' })
    ).toHaveAttribute('href', ROUTES.BUSINESS_PROCESSES);
  });
});
