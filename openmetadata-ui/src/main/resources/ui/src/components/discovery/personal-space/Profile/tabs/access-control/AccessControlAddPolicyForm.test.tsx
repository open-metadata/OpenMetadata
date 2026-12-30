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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';

jest.mock('../../../../../../rest/rolesAPIV1', () => ({
  getPolicyResources: jest.fn().mockResolvedValue({
    data: [{ name: 'table', operations: ['ViewAll', 'EditAll'] }],
  }),
  getPolicyFunctions: jest.fn().mockResolvedValue({ data: [] }),
  addPolicy: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../../../common/RichTextEditor/RichTextEditor', () =>
  React.forwardRef((_props: unknown, ref: React.Ref<unknown>) => {
    React.useImperativeHandle(ref, () => ({
      getEditorContent: () => 'test description',
      clearEditorContent: jest.fn(),
      setEditorContent: jest.fn(),
    }));

    return <div data-testid="rich-text-editor" />;
  })
);

import { addPolicy } from '../../../../../../rest/rolesAPIV1';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import AccessControlAddPolicyForm from './AccessControlAddPolicyForm';

// The unsaved-changes guard is covered by SettingsFormLayout.test.tsx and the
// Playwright specs; here Cancel simply leaves.
const mockOnNavigate = jest.fn();

const renderComponent = () =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <AccessControlAddPolicyForm onNavigate={mockOnNavigate} />
      </MemoryRouter>
    </QueryClientProvider>
  );

describe('AccessControlAddPolicyForm', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('renders all form fields', () => {
    renderComponent();

    expect(screen.getByTestId('policy-name-input')).toBeInTheDocument();
    expect(screen.getByTestId('rich-text-editor')).toBeInTheDocument();
    expect(screen.getByTestId('rule-form')).toBeInTheDocument();
  });

  it('renders cancel and submit buttons', () => {
    renderComponent();

    expect(screen.getByTestId('cancel-btn')).toBeInTheDocument();
    expect(screen.getByTestId('submit-btn')).toBeInTheDocument();
  });

  it('navigates to policies on cancel click', async () => {
    renderComponent();

    screen.getByTestId('cancel-btn').click();

    expect(mockOnNavigate).toHaveBeenCalledWith({ type: 'policies' });
  });

  it('opens the new policy detail after creating it', async () => {
    (addPolicy as jest.Mock).mockResolvedValue({
      name: 'ReadOnly',
      fullyQualifiedName: 'ReadOnly',
      displayName: 'Read Only',
    });
    renderComponent();

    fireEvent.change(screen.getByPlaceholderText('label.policy-name'), {
      target: { value: 'ReadOnly' },
    });
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'Read' },
    });
    fireEvent.click(
      await screen.findByRole('checkbox', { name: 'label.view' })
    );
    fireEvent.click(screen.getByTestId('submit-btn'));

    await waitFor(() =>
      expect(mockOnNavigate).toHaveBeenCalledWith({
        type: 'policies-detail',
        fqn: 'ReadOnly',
        name: 'Read Only',
      })
    );
  });

  it('rejects an incomplete rule', async () => {
    renderComponent();
    fireEvent.change(screen.getByPlaceholderText('label.policy-name'), {
      target: { value: 'Incomplete' },
    });
    fireEvent.click(screen.getByTestId('submit-btn'));

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(
        'message.field-text-is-invalid'
      )
    );

    expect(addPolicy).not.toHaveBeenCalled();
  });

  it('has a description rich text editor', () => {
    renderComponent();

    expect(screen.getByTestId('rich-text-editor')).toBeInTheDocument();
  });

  it('shows the embedded rule form', () => {
    renderComponent();

    expect(screen.getByTestId('rule-form')).toBeInTheDocument();
  });
});
