/*
 *  Copyright 2022 Collate.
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

import {
  act,
  findByTestId,
  findByText,
  fireEvent,
  queryByTestId,
  queryByText,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { forwardRef } from 'react';
import { useLocation } from 'react-router-dom';
import { searchRoles } from '../../../../rest/rolesAPIV1';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import CreateUser from './CreateUser.component';
import { CreateUserProps } from './CreateUser.interface';

// Chip styles are looked up through React Query; these tests do not cover
// chip styling and render without a QueryClientProvider.
jest.mock('../../../../hooks/governance/domain/useDomainStyles', () => ({
  useDomainStyles: jest.fn().mockReturnValue(new Map()),
}));

jest.mock('react-router-dom', () => ({
  useLocation: jest.fn().mockReturnValue({
    state: { isAdminPage: false },
  }),
}));

jest.mock('../../../../rest/PersonaAPI', () => ({
  getAllPersonas: jest.fn().mockResolvedValue({
    data: [],
    paging: { total: 0 },
  }),
}));

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    authConfig: {
      provider: 'basic',
    },
    inlineAlertDetails: undefined,
  })),
}));

jest.mock('../../../../hooks/useDomainStore', () => ({
  useDomainStore: jest.fn().mockImplementation(() => ({
    activeDomainEntityRef: undefined,
  })),
}));

jest.mock('../../../../rest/auth-API', () => ({
  generateRandomPwd: jest.fn().mockResolvedValue('randomPassword123!'),
}));

jest.mock('../../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn().mockResolvedValue([]),
}));

// Boundary-mock the domain label: it renders the ui-core TreeSelect picker,
// which this suite's partial ui-core mock does not provide.
jest.mock('../../../common/DomainLabel/DomainLabel.component', () => ({
  DomainLabel: jest.fn(() => <div data-testid="domain-label" />),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Tooltip: jest.fn().mockImplementation(({ children }) => <>{children}</>),
  TooltipTrigger: jest
    .fn()
    .mockImplementation(({ children }) => <>{children}</>),
  ButtonUtility: jest
    .fn()
    .mockImplementation(({ icon, onClick, 'data-testid': testId }) => (
      <button data-testid={testId} onClick={onClick}>
        {icon}
      </button>
    )),
  // The domain form field renders DomainSelect (ui-core TreeSelect); stub it so
  // this suite need not exercise the picker internals.
  TreeSelect: jest.fn(() => <div data-testid="tree-select" />),
  DomainTag: jest.fn(() => <span data-testid="domain-tag" />),
  Toggle: jest.requireActual('@openmetadata/ui-core-components').Toggle,
}));

jest.mock('../../Team/TeamsSelectable/TeamsSelectable', () => {
  return jest.fn().mockReturnValue(<p>TeamsSelectable component</p>);
});

jest.mock('../../../common/RichTextEditor/RichTextEditor', () => {
  return forwardRef(
    jest.fn().mockImplementation(({ initialValue }, ref) => {
      return <div ref={ref}>{initialValue}MarkdownWithPreview component</div>;
    })
  );
});

const propsValue: CreateUserProps = {
  isLoading: false,
  forceBot: false,
  onSave: jest.fn(),
  onCancel: jest.fn(),
};

describe('Test CreateUser component', () => {
  beforeEach(() => {
    (useLocation as jest.Mock).mockReturnValue({
      state: { isAdminPage: false },
    });
  });

  it('CreateUser component should render properly', async () => {
    const { container } = renderWithQueryClient(<CreateUser {...propsValue} />);

    const email = await findByTestId(container, 'email');
    const admin = await findByTestId(container, 'admin');
    const cancelButton = await findByTestId(container, 'cancel-user');
    const saveButton = await findByTestId(container, 'save-user');
    const description = await findByText(
      container,
      /MarkdownWithPreview component/i
    );

    const teamsSelectable = await findByText(
      container,
      /TeamsSelectable component/i
    );
    const roleSelectInput = queryByTestId(container, 'roles-dropdown');
    const personasSelectInput = queryByTestId(container, 'personas-dropdown');

    expect(email).toBeInTheDocument();
    expect(admin).toBeInTheDocument();
    expect(description).toBeInTheDocument();
    expect(roleSelectInput).toBeInTheDocument();
    expect(personasSelectInput).toBeInTheDocument();
    expect(teamsSelectable).toBeInTheDocument();
    expect(cancelButton).toBeInTheDocument();
    expect(saveButton).toBeInTheDocument();
  });

  it('should not visible team and role input if isAdminPage true', async () => {
    (useLocation as jest.Mock).mockReturnValue({
      state: { isAdminPage: true },
    });

    const { container } = renderWithQueryClient(<CreateUser {...propsValue} />);

    const roleSelectInput = queryByTestId(container, 'roles-dropdown');
    const personasSelectInput = queryByTestId(container, 'personas-dropdown');
    const teamsSelectable = queryByText(
      container,
      /TeamsSelectable component/i
    );

    expect(roleSelectInput).not.toBeInTheDocument();
    expect(personasSelectInput).not.toBeInTheDocument();
    expect(teamsSelectable).not.toBeInTheDocument();
  });

  it('should render password fields for Basic auth provider', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');

    (useApplicationStore as jest.Mock).mockImplementation(() => ({
      authConfig: {
        provider: 'basic',
      },
      inlineAlertDetails: undefined,
    }));

    const { container } = renderWithQueryClient(<CreateUser {...propsValue} />);

    const passwordGenerator = await findByText(
      container,
      'label.automatically-generate'
    );

    expect(passwordGenerator).toBeInTheDocument();
  });

  it('should not render password fields for SSO auth provider', async () => {
    const {
      useApplicationStore,
    } = require('../../../../hooks/useApplicationStore');

    (useApplicationStore as jest.Mock).mockImplementation(() => ({
      authConfig: {
        provider: 'google',
      },
      inlineAlertDetails: undefined,
    }));

    const { container } = renderWithQueryClient(<CreateUser {...propsValue} />);

    const passwordGenerator = queryByText(
      container,
      'label.automatically-generate'
    );

    expect(passwordGenerator).not.toBeInTheDocument();
  });

  it('should submit the user payload built from the form', async () => {
    (useLocation as jest.Mock).mockReturnValue({
      state: { isAdminPage: true },
    });
    const onSave = jest.fn();
    const { container } = renderWithQueryClient(
      <CreateUser {...propsValue} onSave={onSave} />
    );

    fireEvent.change(await findByTestId(container, 'email'), {
      target: { value: 'jane.doe@example.com' },
    });
    fireEvent.change(await findByTestId(container, 'displayName'), {
      target: { value: '  Jane Doe  ' },
    });
    await act(async () => {
      fireEvent.click(await findByTestId(container, 'save-user'));
    });

    expect(onSave).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'jane.doe',
        email: 'jane.doe@example.com',
        displayName: 'Jane Doe',
        isAdmin: true,
        roles: [],
        personas: [],
      })
    );
  });

  it('should not submit an invalid email', async () => {
    const onSave = jest.fn();
    const { container } = renderWithQueryClient(
      <CreateUser {...propsValue} onSave={onSave} />
    );

    fireEvent.change(await findByTestId(container, 'email'), {
      target: { value: 'not-an-email' },
    });
    await act(async () => {
      fireEvent.click(await findByTestId(container, 'save-user'));
    });

    expect(onSave).not.toHaveBeenCalled();
  });

  it('should render the token expiry field for a bot', async () => {
    const { container } = renderWithQueryClient(
      <CreateUser {...propsValue} forceBot />
    );

    expect(await findByTestId(container, 'token-expiry')).toBeInTheDocument();
    expect(queryByTestId(container, 'roles-dropdown')).not.toBeInTheDocument();
  });

  it('loads the roles as the form opens, before the picker is focused', async () => {
    (searchRoles as jest.Mock).mockClear();
    renderWithQueryClient(<CreateUser {...propsValue} />);

    await waitFor(() =>
      expect(searchRoles).toHaveBeenCalledWith('', expect.anything())
    );
  });

  it('does not load roles for the bot or add-admin forms, which have no roles field', async () => {
    (searchRoles as jest.Mock).mockClear();
    const bot = renderWithQueryClient(<CreateUser {...propsValue} forceBot />);
    (useLocation as jest.Mock).mockReturnValue({
      state: { isAdminPage: true },
    });
    renderWithQueryClient(<CreateUser {...propsValue} />);
    await act(async () => {
      jest.advanceTimersByTime(500);
    });

    expect(bot.container).toBeInTheDocument();
    expect(searchRoles).not.toHaveBeenCalled();
  });

  it('searches roles on the server, showing loading instead of the previous roles', async () => {
    let answerSearch: () => void = () => undefined;
    (searchRoles as jest.Mock).mockImplementation((query: string) =>
      query
        ? new Promise((resolve) => {
            answerSearch = () =>
              resolve([{ id: 'r2', name: 'Steward', displayName: 'Steward' }]);
          })
        : Promise.resolve([
            { id: 'r1', name: 'Analyst', displayName: 'Analyst' },
          ])
    );
    (useLocation as jest.Mock).mockReturnValue({
      state: { isAdminPage: false },
    });
    renderWithQueryClient(<CreateUser {...propsValue} />);
    const input = within(await screen.findByTestId('roles-dropdown')).getByRole(
      'combobox'
    );

    fireEvent.focus(input);
    fireEvent.mouseDown(input);

    expect(await screen.findByText('Analyst')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: 'ste' } });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('Analyst')).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(250);
    });

    expect(searchRoles).toHaveBeenLastCalledWith('ste', 50);

    await act(async () => answerSearch());

    expect(await screen.findByText('Steward')).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
