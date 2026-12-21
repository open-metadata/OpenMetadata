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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { ReactNode } from 'react';

let mockIsAdmin: boolean | undefined;

jest.mock('hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: mockIsAdmin }),
}));

jest.mock('hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: { name: 'harsh' } }),
}));

jest.mock('utils/EntityNameUtils', () => ({
  getEntityName: (ref: { displayName?: string; name?: string }) =>
    ref?.displayName ?? ref?.name ?? '',
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Autocomplete: ({
    'data-testid': testId,
    onItemCleared,
  }: {
    'data-testid'?: string;
    onItemCleared?: () => void;
  }) => (
    <div data-testid={testId}>
      <button onClick={onItemCleared}>clear</button>
    </div>
  ),
}));

jest.mock('./ChipView', () => ({
  __esModule: true,
  default: ({
    label,
    values,
  }: {
    label?: string;
    values: { name?: string; displayName?: string }[];
  }) => (
    <div data-testid={`chip-${label}`}>
      {values.map((v) => v.displayName ?? v.name).join(',')}
    </div>
  ),
}));

jest.mock('./InlineEditCard', () => ({
  __esModule: true,
  default: ({
    view,
    renderEdit,
    canEdit,
    description,
    isSaveDisabled,
  }: {
    view?: ReactNode;
    description?: string;
    renderEdit: (ctx: { cancel: () => void; save: () => void }) => ReactNode;
    canEdit?: boolean;
    isSaveDisabled?: boolean;
  }) => (
    <div>
      <span data-testid="can-edit">{String(canEdit)}</span>
      <span data-testid="description">{description}</span>
      <span data-testid="save-disabled">{String(isSaveDisabled)}</span>
      {view}
      {renderEdit({ cancel: jest.fn(), save: jest.fn() })}
    </div>
  ),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import { User } from '../../../../../generated/entity/teams/user';
import DefaultPersonaRow from './DefaultPersonaRow';

const userData = {
  name: 'harsh',
  defaultPersona: { id: 'd1', name: 'onboarding', displayName: 'Onboarding' },
} as unknown as User;

describe('DefaultPersonaRow', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockIsAdmin = false;
  });

  it('renders the default persona chip and its select', async () => {
    await act(async () => {
      render(
        <DefaultPersonaRow updateUserDetails={jest.fn()} userData={userData} />
      );
    });

    expect(screen.getByTestId('chip-label.default-persona')).toHaveTextContent(
      'Onboarding'
    );
    expect(screen.getByTestId('default-persona-select')).toBeInTheDocument();
    expect(screen.getByTestId('save-disabled')).toHaveTextContent('true');
  });

  it('says the default comes from a team when the server marks it inherited', async () => {
    const inheritedDefault = {
      ...userData,
      defaultPersona: { ...userData.defaultPersona, inherited: true },
    } as User;
    await act(async () => {
      render(
        <DefaultPersonaRow
          updateUserDetails={jest.fn()}
          userData={inheritedDefault}
        />
      );
    });

    expect(screen.getByTestId('description')).toHaveTextContent(
      'message.default-persona-inherited-description'
    );
  });

  it('cannot save clearing a default that comes from a team', async () => {
    const inheritedDefault = {
      ...userData,
      defaultPersona: { ...userData.defaultPersona, inherited: true },
    } as User;
    await act(async () => {
      render(
        <DefaultPersonaRow
          updateUserDetails={jest.fn()}
          userData={inheritedDefault}
        />
      );
    });

    fireEvent.click(screen.getByText('clear'));

    expect(screen.getByTestId('save-disabled')).toHaveTextContent('true');
  });

  it('can save clearing an own default persona', async () => {
    await act(async () => {
      render(
        <DefaultPersonaRow updateUserDetails={jest.fn()} userData={userData} />
      );
    });

    fireEvent.click(screen.getByText('clear'));

    expect(screen.getByTestId('save-disabled')).toHaveTextContent('false');
  });

  it('describes an own default persona as before', async () => {
    await act(async () => {
      render(
        <DefaultPersonaRow updateUserDetails={jest.fn()} userData={userData} />
      );
    });

    expect(screen.getByTestId('description')).toHaveTextContent(
      'message.default-persona-description'
    );
  });

  it('lets the user edit their own default persona', async () => {
    await act(async () => {
      render(
        <DefaultPersonaRow updateUserDetails={jest.fn()} userData={userData} />
      );
    });

    expect(screen.getByTestId('can-edit')).toHaveTextContent('true');
  });
});
