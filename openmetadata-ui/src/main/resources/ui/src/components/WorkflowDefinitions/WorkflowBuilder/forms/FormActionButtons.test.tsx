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
import { fireEvent, render, within } from '@testing-library/react';
import { FormActionButtons } from './FormActionButtons';
import { FormFooterSlotContext } from './FormFooterSlot';

jest.mock('../../../../contexts/WorkflowModeContext', () => ({
  useWorkflowModeContext: () => ({
    allowStructuralGraphEdits: true,
    canSave: true,
  }),
}));

describe('FormActionButtons', () => {
  it('renders inline below the form without a footer slot', () => {
    const { container } = render(
      <FormActionButtons onCancel={jest.fn()} onSave={jest.fn()} />
    );

    expect(
      within(container).getByTestId('save-node-configuration-button')
    ).toBeInTheDocument();
  });

  it('renders into the drawer footer slot when one is provided', () => {
    const footer = document.createElement('div');
    document.body.appendChild(footer);
    const onSave = jest.fn();

    const { container } = render(
      <FormFooterSlotContext.Provider value={footer}>
        <FormActionButtons onCancel={jest.fn()} onSave={onSave} />
      </FormFooterSlotContext.Provider>
    );

    expect(
      within(container).queryByTestId('save-node-configuration-button')
    ).not.toBeInTheDocument();

    fireEvent.click(
      within(footer).getByTestId('save-node-configuration-button')
    );

    expect(onSave).toHaveBeenCalled();

    footer.remove();
  });
});
