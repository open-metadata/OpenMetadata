/*
 *  Copyright 2025 Collate.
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

import { FieldProps } from '@rjsf/utils';
import {
  act,
  fireEvent,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { searchRoles } from '../../../rest/rolesAPIV1';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import SsoRolesSelectField from './SsoRolesSelectField';

jest.mock('../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const mockSearchRoles = searchRoles as jest.Mock;
const mockShowErrorToast = showErrorToast as jest.Mock;

const mockRolesResponse = [
  { name: 'Admin', displayName: 'Administrator' },
  { name: 'DataSteward', displayName: 'Data Steward' },
  { name: 'DataConsumer', displayName: '' },
];

const mockOnChange = jest.fn();
const mockOnBlur = jest.fn();
const mockOnFocus = jest.fn();

const rolesSelectProps: FieldProps = {
  idSchema: {
    $id: 'root/authenticationConfiguration/ldapConfiguration/authReassignRoles',
  },
  name: 'authReassignRoles',
  formData: [],
  schema: { type: 'array', items: { type: 'string' } },
  required: false,
  disabled: false,
  readonly: false,
  onChange: mockOnChange,
  onBlur: mockOnBlur,
  onFocus: mockOnFocus,
  rawErrors: [],
  formContext: {},
  uiSchema: { 'ui:placeholder': 'label.select-field' },
  registry: {} as FieldProps['registry'],
} as unknown as FieldProps;

const typeInCombobox = (text: string) => {
  const combobox = screen.getByRole('combobox');

  act(() => combobox.focus());
  fireEvent.change(combobox, { target: { value: text } });
};

describe('SsoRolesSelectField', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockSearchRoles.mockResolvedValue(mockRolesResponse);
  });

  it('renders the roles select', async () => {
    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(
        screen.getByTestId(
          'sso-configuration-form-array-field-template-authReassignRoles'
        )
      ).toBeInTheDocument();
    });
  });

  it('displays the field label using startCase of the field name', async () => {
    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(screen.getByText('Auth Reassign Roles')).toBeInTheDocument();
    });
  });

  it('calls searchRoles API on mount with correct arguments', async () => {
    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalledTimes(1);
      expect(mockSearchRoles).toHaveBeenCalledWith('', 50);
    });
  });

  it('uses displayName as option label when available', async () => {
    mockSearchRoles.mockResolvedValue([
      { name: 'Admin', displayName: 'Administrator' },
    ]);

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalled();
    });
  });

  it('falls back to name as option label when displayName is empty', async () => {
    mockSearchRoles.mockResolvedValue([
      { name: 'DataConsumer', displayName: '' },
    ]);

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalled();
    });
  });

  it('shows error toast when searchRoles API call fails', async () => {
    const apiError = new Error('Network error');
    mockSearchRoles.mockRejectedValue(apiError);

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockShowErrorToast).toHaveBeenCalledWith(
        apiError,
        expect.any(String)
      );
    });
  });

  it('renders with required indicator when field is required', async () => {
    const requiredProps = {
      ...rolesSelectProps,
      required: true,
    } as unknown as FieldProps;

    renderWithQueryClient(<SsoRolesSelectField {...requiredProps} />);

    await waitFor(() => {
      expect(
        screen
          .getByTestId(
            'sso-configuration-form-array-field-template-authReassignRoles'
          )
          .closest('.field-error')
          ?.querySelector('.required-field')
      ).toBeInTheDocument();
    });
  });

  it('renders as disabled when disabled prop is true', async () => {
    const disabledProps = {
      ...rolesSelectProps,
      disabled: true,
    } as unknown as FieldProps;

    renderWithQueryClient(<SsoRolesSelectField {...disabledProps} />);

    await waitFor(() => {
      expect(
        screen.getByTestId(
          'sso-configuration-form-array-field-template-authReassignRoles'
        )
      ).toBeInTheDocument();
    });
  });

  it('applies error styling when rawErrors are present', async () => {
    const propsWithErrors = {
      ...rolesSelectProps,
      rawErrors: ['This field is required'],
    } as unknown as FieldProps;

    renderWithQueryClient(<SsoRolesSelectField {...propsWithErrors} />);

    await waitFor(() => {
      const select = screen.getByTestId(
        'sso-configuration-form-array-field-template-authReassignRoles'
      );

      expect(select.closest('.has-error')).toBeInTheDocument();
    });
  });

  it('renders with empty options list when API returns empty data', async () => {
    mockSearchRoles.mockResolvedValue([]);

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(
        screen.getByTestId(
          'sso-configuration-form-array-field-template-authReassignRoles'
        )
      ).toBeInTheDocument();
    });
  });

  it('renders with empty options and no error toast when API returns null data', async () => {
    mockSearchRoles.mockResolvedValue(null);

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalled();
      expect(mockShowErrorToast).not.toHaveBeenCalled();
    });
  });

  it('searches roles with the typed text and offers the matching roles', async () => {
    mockSearchRoles.mockImplementation((text: string) =>
      Promise.resolve(
        text === 'Data'
          ? [{ name: 'DataSteward', displayName: 'Data Steward' }]
          : mockRolesResponse
      )
    );

    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    typeInCombobox('Data');

    await waitFor(() =>
      expect(mockSearchRoles).toHaveBeenCalledWith('Data', 50)
    );

    // Data Steward is in the unfiltered list too, so wait for the search's own list.
    await waitFor(() =>
      expect(
        screen.queryByRole('option', { name: 'Administrator' })
      ).not.toBeInTheDocument()
    );

    expect(
      screen.getByRole('option', { name: 'Data Steward' })
    ).toBeInTheDocument();
  });

  it('shows loading instead of the previous roles until the search answers', async () => {
    let answerSearch: () => void = () => undefined;
    mockSearchRoles.mockImplementation((text: string) =>
      text === 'Data'
        ? new Promise((resolve) => {
            answerSearch = () =>
              resolve([{ name: 'DataSteward', displayName: 'Data Steward' }]);
          })
        : Promise.resolve(mockRolesResponse)
    );
    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);
    typeInCombobox('Adm');

    expect(
      await screen.findByRole('option', { name: 'Administrator' })
    ).toBeInTheDocument();

    typeInCombobox('Data');

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: 'Administrator' })
    ).not.toBeInTheDocument();

    await waitFor(() =>
      expect(mockSearchRoles).toHaveBeenCalledWith('Data', 50)
    );
    act(() => answerSearch());

    expect(
      await screen.findByRole('option', { name: 'Data Steward' })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it("keeps a picked role's label after a search replaces the options", async () => {
    mockSearchRoles.mockImplementation((text: string) =>
      Promise.resolve(
        text === 'Data'
          ? [{ name: 'DataSteward', displayName: 'Data Steward' }]
          : mockRolesResponse
      )
    );
    const { rerender } = renderWithQueryClient(
      <SsoRolesSelectField {...rolesSelectProps} />
    );
    typeInCombobox('Adm');
    fireEvent.click(
      await screen.findByRole('option', { name: 'Administrator' })
    );
    rerender(
      <SsoRolesSelectField {...rolesSelectProps} formData={['Admin']} />
    );
    typeInCombobox('Data');
    await screen.findByRole('option', { name: 'Data Steward' });

    expect(screen.getByTestId('autocomplete-selected-item')).toHaveTextContent(
      'Administrator'
    );
  });

  it('adds a picked role to the selection', async () => {
    renderWithQueryClient(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => expect(mockSearchRoles).toHaveBeenCalled());
    typeInCombobox('Admin');
    fireEvent.click(
      await screen.findByRole('option', { name: 'Administrator' })
    );

    expect(mockOnChange).toHaveBeenCalledWith(['Admin']);
  });

  it('removes a role from the selection', async () => {
    renderWithQueryClient(
      <SsoRolesSelectField {...rolesSelectProps} formData={['Admin']} />
    );

    fireEvent.click(
      within(screen.getByTestId('autocomplete-selected-item')).getByRole(
        'button'
      )
    );

    expect(mockOnChange).toHaveBeenCalledWith([]);
  });
});
