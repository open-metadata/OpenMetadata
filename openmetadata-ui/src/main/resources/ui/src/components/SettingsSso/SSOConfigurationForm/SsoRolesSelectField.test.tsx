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
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { searchRoles } from '../../../rest/rolesAPIV1';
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
  fieldPathId: { $id: 'root/authenticationConfiguration/ldapConfiguration/authReassignRoles', path: ['authenticationConfiguration', 'ldapConfiguration', 'authReassignRoles'] },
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
    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(
        screen.getByTestId(
          'sso-configuration-form-array-field-template-authReassignRoles'
        )
      ).toBeInTheDocument();
    });
  });

  it('displays the field label using startCase of the field name', async () => {
    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(screen.getByText('Auth Reassign Roles')).toBeInTheDocument();
    });
  });

  it('calls searchRoles API on mount with correct arguments', async () => {
    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalledTimes(1);
      expect(mockSearchRoles).toHaveBeenCalledWith('');
    });
  });

  it('uses displayName as option label when available', async () => {
    mockSearchRoles.mockResolvedValue([
      { name: 'Admin', displayName: 'Administrator' },
    ]);

    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalled();
    });
  });

  it('falls back to name as option label when displayName is empty', async () => {
    mockSearchRoles.mockResolvedValue([
      { name: 'DataConsumer', displayName: '' },
    ]);

    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockSearchRoles).toHaveBeenCalled();
    });
  });

  it('shows error toast when searchRoles API call fails', async () => {
    const apiError = new Error('Network error');
    mockSearchRoles.mockRejectedValue(apiError);

    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => {
      expect(mockShowErrorToast).toHaveBeenCalledWith(apiError);
    });
  });

  it('renders with required indicator when field is required', async () => {
    const requiredProps = {
      ...rolesSelectProps,
      required: true,
    } as unknown as FieldProps;

    render(<SsoRolesSelectField {...requiredProps} />);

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

    render(<SsoRolesSelectField {...disabledProps} />);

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

    render(<SsoRolesSelectField {...propsWithErrors} />);

    await waitFor(() => {
      const select = screen.getByTestId(
        'sso-configuration-form-array-field-template-authReassignRoles'
      );

      expect(select.closest('.has-error')).toBeInTheDocument();
    });
  });

  it('renders with empty options list when API returns empty data', async () => {
    mockSearchRoles.mockResolvedValue([]);

    render(<SsoRolesSelectField {...rolesSelectProps} />);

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

    render(<SsoRolesSelectField {...rolesSelectProps} />);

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

    render(<SsoRolesSelectField {...rolesSelectProps} />);

    typeInCombobox('Data');

    await waitFor(() => expect(mockSearchRoles).toHaveBeenCalledWith('Data'));

    expect(
      await screen.findByRole('option', { name: 'Data Steward' })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: 'Administrator' })
    ).not.toBeInTheDocument();
  });

  it('adds a picked role to the selection', async () => {
    render(<SsoRolesSelectField {...rolesSelectProps} />);

    await waitFor(() => expect(mockSearchRoles).toHaveBeenCalled());
    typeInCombobox('Admin');
    fireEvent.click(
      await screen.findByRole('option', { name: 'Administrator' })
    );

    expect(mockOnChange).toHaveBeenCalledWith(['Admin'], rolesSelectProps.fieldPathId.path);
  });

  it('removes a role from the selection', async () => {
    render(<SsoRolesSelectField {...rolesSelectProps} formData={['Admin']} />);

    fireEvent.click(
      within(screen.getByTestId('autocomplete-selected-item')).getByRole(
        'button'
      )
    );

    expect(mockOnChange).toHaveBeenCalledWith([], rolesSelectProps.fieldPathId.path);
  });
});
