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

import { Registry, WidgetProps } from '@rjsf/utils';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { searchRoles } from '../../../../../../rest/rolesAPIV1';
import { renderWithQueryClient } from '../../../../../../test/unit/test-utils';
import LdapRoleMappingWidget from './LdapRoleMappingWidget';

jest.mock('../../../../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn(),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const mockSearchRoles = searchRoles as jest.Mock;

const mockRoles = [
  { name: 'Admin', displayName: 'Administrator' },
  { name: 'DataSteward', displayName: 'Data Steward' },
  { name: 'DataConsumer', displayName: 'Data Consumer' },
];

const mockOnChange = jest.fn();
const mockOnFocus = jest.fn();
const mockOnBlur = jest.fn();

const baseProps: WidgetProps = {
  id: 'ldap-role-mapping',
  name: 'ldapRoleMapping',
  value: '',
  onChange: mockOnChange,
  onFocus: mockOnFocus,
  onBlur: mockOnBlur,
  registry: {} as Registry,
  label: 'Auth Roles Mapping',
  schema: {},
  disabled: false,
  readonly: false,
  formContext: {},
  rawErrors: [],
  options: {},
};

describe('LdapRoleMappingWidget', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockSearchRoles.mockResolvedValue(mockRoles);
  });

  describe('Rendering Tests', () => {
    it('should render empty state with add button', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      expect(screen.queryByText(/label.ldap-group-dn/)).not.toBeInTheDocument();
      // Roles load with the first mapping row, not before.
      expect(mockSearchRoles).not.toHaveBeenCalled();
    });

    it('should render with existing mappings', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin', 'DataSteward'],
        'cn=users,dc=company,dc=com': ['DataConsumer'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^mapping-card-/).length).toBe(2);
      });

      expect(
        screen.getByDisplayValue('cn=admins,dc=company,dc=com')
      ).toBeInTheDocument();
      expect(
        screen.getByDisplayValue('cn=users,dc=company,dc=com')
      ).toBeInTheDocument();
    });

    it('should show header when mappings exist', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      await waitFor(() => {
        expect(screen.getByText(/label.ldap-group-dn/)).toBeInTheDocument();
      });

      expect(
        screen.getByText(/label.openmetadata-role-plural/)
      ).toBeInTheDocument();
    });

    it('should render in readonly mode', async () => {
      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} readonly />
        );
      });

      await waitFor(() => {
        expect(
          screen.getByText(/message.no-ldap-role-mappings/)
        ).toBeInTheDocument();
      });

      expect(screen.queryByTestId('add-mapping-btn')).not.toBeInTheDocument();
    });
  });

  describe('User Interaction Tests', () => {
    it('should add new mapping when add button is clicked', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^ldap-group-input-/).length).toBe(1);
      });
    });

    it('should remove mapping when delete button is clicked', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^remove-mapping-btn-/).length).toBe(1);
      });

      const removeButton = screen.getByTestId(/^remove-mapping-btn-/);

      await act(async () => {
        fireEvent.click(removeButton);
      });

      await waitFor(() => {
        expect(mockOnChange).toHaveBeenCalledWith('{}');
      });
    });

    it('should update LDAP group input', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(input, {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      expect(input).toHaveValue('cn=test,dc=example,dc=com');
    });

    it('should update roles select', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      await waitFor(() => {
        const rolesSelect = screen.getByTestId(/^roles-select-/);

        expect(rolesSelect).toBeInTheDocument();
      });
    });
  });

  describe('Data Synchronization Tests', () => {
    it('should parse JSON string value correctly', async () => {
      const validJson = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin', 'DataSteward'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={validJson} />
        );
      });

      await waitFor(() => {
        expect(
          screen.getByDisplayValue('cn=admins,dc=company,dc=com')
        ).toBeInTheDocument();
      });
    });

    it('should handle invalid JSON gracefully', async () => {
      const invalidJson = 'not a valid json';

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={invalidJson} />
        );
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      expect(screen.queryByTestId(/^mapping-card-/)).not.toBeInTheDocument();
    });

    it('should keep mappings with ldapGroup but no roles', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(input, {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(mockOnChange).toHaveBeenCalledWith(
          JSON.stringify({ 'cn=test,dc=example,dc=com': [] })
        );
      });
    });

    it('should not remove mapping when ldapGroup is cleared', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(input, {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(input).toHaveValue('cn=test,dc=example,dc=com');
      });

      await act(async () => {
        fireEvent.change(input, {
          target: { value: '' },
        });
      });

      await waitFor(() => {
        expect(screen.getByTestId(/^ldap-group-input-/)).toBeInTheDocument();
      });

      expect(mockOnChange).toHaveBeenCalledWith('{}');
    });

    it('should convert mappings to JSON string on change', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(input, {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(input).toHaveValue('cn=test,dc=example,dc=com');
      });
    });
  });

  describe('Duplicate Validation Tests', () => {
    it('should prevent duplicate LDAP group names', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const firstInput = await screen.findByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(firstInput, {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const inputs = await screen.findAllByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(inputs[1], {
          target: { value: 'cn=test,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(
          screen.getAllByText(/message.ldap-group-duplicate-error/).length
        ).toBe(2);
      });
    });

    it('should show error for duplicate entries', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await waitFor(async () => {
        const inputs = screen.getAllByTestId(/^ldap-group-input-/);

        expect(inputs.length).toBe(2);
      });

      const inputs = screen.getAllByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(inputs[0], {
          target: { value: 'cn=duplicate,dc=example,dc=com' },
        });
      });

      await act(async () => {
        fireEvent.change(inputs[1], {
          target: { value: 'cn=duplicate,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^ldap-group-error-/).length).toBe(2);
      });
    });

    it('should clear error when duplicate is removed', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await waitFor(async () => {
        const inputs = screen.getAllByTestId(/^ldap-group-input-/);

        expect(inputs.length).toBe(2);
      });

      const inputs = screen.getAllByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(inputs[0], {
          target: { value: 'cn=duplicate,dc=example,dc=com' },
        });
      });

      await act(async () => {
        fireEvent.change(inputs[1], {
          target: { value: 'cn=duplicate,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^ldap-group-error-/).length).toBe(2);
      });

      await act(async () => {
        fireEvent.change(inputs[1], {
          target: { value: 'cn=unique,dc=example,dc=com' },
        });
      });

      await waitFor(() => {
        expect(screen.queryAllByTestId(/^ldap-group-error-/).length).toBe(0);
      });
    });
  });

  describe('Duplicate detection of LDAP group DNs', () => {
    const fillMappings = async (groups: string[]) => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      for (const _group of groups) {
        await act(async () => {
          fireEvent.click(screen.getByTestId('add-mapping-btn'));
        });
      }

      const inputs = screen.getAllByTestId(/^ldap-group-input-/);

      for (const [index, group] of groups.entries()) {
        await act(async () => {
          fireEvent.change(inputs[index], { target: { value: group } });
        });
      }
    };

    it.each([
      ['differs only in case', 'CN=ADMINS,DC=EXAMPLE,DC=COM'],
      [
        'differs only in surrounding whitespace',
        '  cn=admins,dc=example,dc=com  ',
      ],
    ])(
      'should flag both mappings when a group DN %s',
      async (_variant, duplicate) => {
        await fillMappings(['cn=admins,dc=example,dc=com', duplicate]);

        const errors = screen.getAllByTestId(/^ldap-group-error-/);

        expect(errors).toHaveLength(2);
        expect(errors[0]).toHaveTextContent(
          'message.ldap-group-duplicate-error'
        );
      }
    );

    it('should accept three mappings with distinct group DNs', async () => {
      await fillMappings([
        'cn=admins,dc=example,dc=com',
        'cn=users,dc=example,dc=com',
        'cn=guests,dc=example,dc=com',
      ]);

      expect(screen.getAllByTestId(/^ldap-group-input-/)).toHaveLength(3);
      expect(screen.queryAllByTestId(/^ldap-group-error-/)).toHaveLength(0);
    });
  });

  describe('React Key Stability Tests', () => {
    it('should use stable IDs for consistent mappings', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      const firstCard = await screen.findByTestId(/^mapping-card-/);
      const firstCardId = firstCard.dataset['testid'];

      expect(firstCardId).toMatch(/^mapping-card-mapping-\d+$/);
    });

    it('should not remount component when typing in ldapGroup input', async () => {
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);
      const initialId = input.dataset['testid'];

      await act(async () => {
        fireEvent.change(input, { target: { value: 'c' } });
      });

      await act(async () => {
        fireEvent.change(input, { target: { value: 'cn' } });
      });

      await act(async () => {
        fireEvent.change(input, { target: { value: 'cn=' } });
      });

      const finalInput = await screen.findByTestId(/^ldap-group-input-/);
      const finalId = finalInput.dataset['testid'];

      expect(initialId).toBe(finalId);
    });
  });

  describe('API Integration Tests', () => {
    const newPromise = new Promise((resolve) => {
      setTimeout(() => resolve(mockRoles), 100);
    });

    it('should fetch the roles once for all mapping rows', async () => {
      const mappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
        'cn=stewards,dc=company,dc=com': ['DataSteward'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={mappings} />
        );
      });

      await waitFor(() => {
        expect(mockSearchRoles).toHaveBeenCalledWith('', 50);
      });

      expect(mockSearchRoles).toHaveBeenCalledTimes(1);
    });

    it('shows loading in a row instead of the previous roles until its search answers', async () => {
      let answerSearch: () => void = () => undefined;
      mockSearchRoles.mockImplementation((text: string) =>
        text === 'Data'
          ? new Promise((resolve) => {
              answerSearch = () => resolve([mockRoles[1]]);
            })
          : Promise.resolve(mockRoles)
      );
      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });
      const input = screen.getByRole('combobox');
      act(() => input.focus());
      fireEvent.change(input, { target: { value: 'Adm' } });

      expect(
        await screen.findByRole('option', { name: 'Administrator' })
      ).toBeInTheDocument();

      fireEvent.change(input, { target: { value: 'Data' } });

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

    it('should handle API errors', async () => {
      mockSearchRoles.mockRejectedValueOnce(new Error('API Error'));

      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });
    });

    it('should show loading state while fetching roles', async () => {
      mockSearchRoles.mockImplementationOnce(() => newPromise);

      await act(async () => {
        renderWithQueryClient(<LdapRoleMappingWidget {...baseProps} />);
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('add-mapping-btn'));
      });

      await waitFor(() => {
        expect(screen.getByTestId(/^roles-select-/)).toBeInTheDocument();
      });
    });
  });

  describe('Incomplete Mapping Tests', () => {
    it('should keep mapping visible when ldapGroup is cleared but roles are selected', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin', 'DataSteward'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={existingMappings} />
        );
      });

      await waitFor(() => {
        expect(
          screen.getByDisplayValue('cn=admins,dc=company,dc=com')
        ).toBeInTheDocument();
      });

      const input = screen.getByTestId(/^ldap-group-input-/);

      await act(async () => {
        fireEvent.change(input, { target: { value: '' } });
      });

      await waitFor(() => {
        expect(screen.getByTestId(/^ldap-group-input-/)).toBeInTheDocument();
      });

      expect(screen.getByTestId(/^roles-select-/)).toBeInTheDocument();
      expect(screen.getByTestId(/^remove-mapping-btn-/)).toBeInTheDocument();
    });
  });

  describe('Edge Cases', () => {
    it('should handle empty value prop', async () => {
      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value="" />
        );
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });

      expect(screen.queryByTestId(/^mapping-card-/)).not.toBeInTheDocument();
    });

    it('should handle null value prop', async () => {
      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} value={undefined} />
        );
      });

      await waitFor(() => {
        expect(screen.getByTestId('add-mapping-btn')).toBeInTheDocument();
      });
    });

    it('should disable inputs when disabled prop is true', async () => {
      const existingMappings = JSON.stringify({
        'cn=admins,dc=company,dc=com': ['Admin'],
      });

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget
            {...baseProps}
            disabled
            value={existingMappings}
          />
        );
      });

      const input = await screen.findByTestId(/^ldap-group-input-/);

      expect(input).toBeDisabled();

      const addButton = screen.getByTestId('add-mapping-btn');

      expect(addButton).toBeDisabled();
    });

    it('should hide add button in readonly mode', async () => {
      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget {...baseProps} readonly />
        );
      });

      await waitFor(() => {
        expect(screen.queryByTestId('add-mapping-btn')).not.toBeInTheDocument();
      });
    });

    it('should handle large number of mappings', async () => {
      const largeMappings: Record<string, string[]> = {};

      for (let i = 0; i < 50; i++) {
        largeMappings[`cn=group${i},dc=company,dc=com`] = ['Admin'];
      }

      await act(async () => {
        renderWithQueryClient(
          <LdapRoleMappingWidget
            {...baseProps}
            value={JSON.stringify(largeMappings)}
          />
        );
      });

      await waitFor(() => {
        expect(screen.getAllByTestId(/^mapping-card-/).length).toBe(50);
      });
    });
  });
});
