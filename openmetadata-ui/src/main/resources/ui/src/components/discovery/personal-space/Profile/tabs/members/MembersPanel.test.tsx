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
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { BrowserRouter } from 'react-router-dom';
import type { MembersView } from './Members.types';
import MembersPanel from './MembersPanel';

// react-i18next is mocked globally in setupTests.js — no per-file mock needed.

// ViewAll keeps every Members view open; tests drop Create to check the gates.
let mockPermissions: Record<string, unknown> = {
  all: { Create: true, ViewAll: true },
};
jest.mock(
  '../../../../../../context/PermissionProvider/PermissionProvider',
  () => ({ usePermissionProvider: () => ({ permissions: mockPermissions }) })
);

jest.mock('../../../../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: false }),
}));

jest.mock(
  './MembersLanding',
  () => (props: { onNavigate: (v: MembersView) => void }) =>
    (
      <button
        data-testid="members-landing"
        onClick={() => props.onNavigate({ type: 'teams' })}>
        landing
      </button>
    )
);

jest.mock(
  './MembersTeamDetail',
  () =>
    (props: {
      fqn: string;
      onNavigate: (v: MembersView) => void;
      onRename?: (name: string) => void;
    }) => {
      const React = require('react');
      const { onRename } = props;
      // Defer like the real component, which reports the name only after its
      // async getTeamByName resolves — so the panel's sync clear-on-nav effect
      // runs first and doesn't wipe it.
      React.useEffect(() => {
        const id = setTimeout(() => onRename?.('Engineering Team'), 0);

        return () => clearTimeout(id);
      }, [onRename]);

      return (
        <div data-fqn={props.fqn} data-testid="members-team-detail">
          <button
            data-testid="go-child"
            onClick={() =>
              props.onNavigate({
                type: 'team-detail',
                fqn: 'child-team',
                name: 'child-team',
              })
            }>
            detail:{props.fqn}
          </button>
          <button
            data-testid="go-add"
            onClick={() => props.onNavigate({ type: 'teams-add' })}>
            add
          </button>
          <button
            data-testid="go-import"
            onClick={() =>
              props.onNavigate({
                type: 'teams-import',
                fqn: props.fqn,
                importType: 'teams',
              })
            }>
            import
          </button>
        </div>
      );
    }
);

jest.mock('./MembersAddTeamForm', () => () => (
  <div data-testid="add-team-form" />
));
jest.mock(
  './MembersImportForm',
  () => (props: { fqn: string; importType: string }) =>
    (
      <div
        data-fqn={props.fqn}
        data-import-type={props.importType}
        data-testid="import-form"
      />
    )
);
jest.mock('./MembersUsersPanel', () => () => <div data-testid="users-panel" />);
jest.mock(
  './MembersUserDetail',
  () =>
    (props: {
      view: { name: string; tab: string };
      onSetHeader: (header: { title: string }) => void;
    }) => {
      const React = require('react');
      const { onSetHeader, view } = props;
      React.useEffect(
        () => onSetHeader({ title: 'Alice Johnson' }),
        [onSetHeader]
      );

      return (
        <div
          data-name={view.name}
          data-tab={view.tab}
          data-testid="user-detail"
        />
      );
    }
);
jest.mock('./MembersCreateUserForm', () => () => (
  <div data-testid="create-user" />
));
jest.mock('./MembersOnlineUsersPanel', () => () => (
  <div data-testid="online-users" />
));

let mockTeamTabs: unknown[] = [];
jest.mock(
  '../../../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({
    useApplicationsProvider: () => ({ getContributions: () => mockTeamTabs }),
  })
);

// useSettingsHash reads the hash from `window.location`, which only BrowserRouter
// keeps in sync with pushed views; set window.location.hash to simulate the deep link.
const renderAt = (hash: string) => {
  globalThis.location.hash = hash;

  return render(
    <BrowserRouter>
      <MembersPanel />
    </BrowserRouter>
  );
};

describe('MembersPanel', () => {
  beforeEach(() => {
    globalThis.location.hash = '';
    mockPermissions = { all: { Create: true, ViewAll: true } };
  });

  it('renders landing view by default', () => {
    render(
      <BrowserRouter>
        <MembersPanel />
      </BrowserRouter>
    );

    expect(screen.getByTestId('members-landing')).toBeInTheDocument();
  });

  it('shows the fetched team display name in the header, not the raw FQN', async () => {
    globalThis.location.hash = '#members/teams/Engineering';
    const onHeaderChange = jest.fn();

    await act(async () => {
      render(
        <BrowserRouter>
          <MembersPanel onHeaderChange={onHeaderChange} />
        </BrowserRouter>
      );
    });

    await waitFor(() =>
      expect(onHeaderChange).toHaveBeenCalledWith(
        expect.objectContaining({ title: 'Engineering Team' })
      )
    );
  });
});

describe('MembersPanel legacy user links', () => {
  beforeEach(() => {
    globalThis.location.hash = '';
  });

  it("opens #members/user/<name> as that user's detail overview", async () => {
    globalThis.location.hash = `#members/user/${encodeURIComponent(
      'jane@acme.io'
    )}`;

    await act(async () => {
      render(
        <BrowserRouter>
          <MembersPanel onHeaderChange={jest.fn()} />
        </BrowserRouter>
      );
    });

    const detail = screen.getByTestId('user-detail');

    expect(detail).toHaveAttribute('data-name', 'jane@acme.io');
    expect(detail).toHaveAttribute('data-tab', 'overview');
  });
});

describe('MembersPanel hash navigation', () => {
  beforeEach(() => {
    globalThis.location.hash = '';
    mockPermissions = { all: { Create: true, ViewAll: true } };
  });

  it('landing -> teams updates the view', () => {
    renderAt('#members');
    fireEvent.click(screen.getByTestId('members-landing'));

    expect(screen.getByTestId('members-team-detail')).toHaveAttribute(
      'data-fqn',
      'Organization'
    );
  });

  it('teams -> team-detail updates the view (the reported bug)', () => {
    renderAt('#members/teams');

    expect(screen.getByTestId('members-team-detail')).toHaveAttribute(
      'data-fqn',
      'Organization'
    );

    fireEvent.click(screen.getByTestId('go-child'));

    expect(screen.getByTestId('members-team-detail')).toHaveAttribute(
      'data-fqn',
      'child-team'
    );
  });

  it('teams -> teams-add shows the add form', () => {
    renderAt('#members/teams');
    fireEvent.click(screen.getByTestId('go-add'));

    expect(screen.getByTestId('add-team-form')).toBeInTheDocument();
  });

  it('team-detail -> teams-import shows the import form with the team fqn', () => {
    renderAt('#members/teams');
    fireEvent.click(screen.getByTestId('go-import'));

    const form = screen.getByTestId('import-form');

    expect(form).toHaveAttribute('data-fqn', 'Organization');
    expect(form).toHaveAttribute('data-import-type', 'teams');
  });

  it('deep-links a user import hash to the import form', () => {
    renderAt('#members/teams/Engineering.Data/import-user');

    const form = screen.getByTestId('import-form');

    expect(form).toHaveAttribute('data-fqn', 'Engineering.Data');
    expect(form).toHaveAttribute('data-import-type', 'users');
  });

  it('gates the add-team form behind create permission', () => {
    mockPermissions = { all: { ViewAll: true } };
    renderAt('#members/teams/add');

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('add-team-form')).not.toBeInTheDocument();
  });

  it('gates the team-import form behind create permission', () => {
    mockPermissions = { all: { ViewAll: true } };
    renderAt('#members/teams/Engineering.Data/import-team');

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('import-form')).not.toBeInTheDocument();
  });

  it('deep-links a user and merges the detail header over the members header', async () => {
    globalThis.location.hash = '#members/user/alice/access';
    const onHeaderChange = jest.fn();

    await act(async () => {
      render(
        <BrowserRouter>
          <MembersPanel onHeaderChange={onHeaderChange} />
        </BrowserRouter>
      );
    });

    const detail = screen.getByTestId('user-detail');

    expect(detail).toHaveAttribute('data-name', 'alice');
    expect(detail).toHaveAttribute('data-tab', 'access');
    expect(onHeaderChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        title: 'Alice Johnson',
        breadcrumbs: expect.arrayContaining([
          expect.objectContaining({ id: 'current', label: 'alice' }),
        ]),
      })
    );
  });

  it('denies the admin creation link to a user with only user creation access', () => {
    renderAt('#members/admins/create');

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('create-user')).not.toBeInTheDocument();
  });

  it('gates the create-user form behind create permission', () => {
    mockPermissions = { all: { ViewAll: true } };
    renderAt('#members/users/create');

    expect(
      screen.getByTestId('permission-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('create-user')).not.toBeInTheDocument();
  });
});

describe('MembersPanel team tab sub-page header', () => {
  // Names itself only on its configure page, and never clears what it set —
  // the shape of a plugin the panel must not trust to clean up.
  const SubPageTab = ({
    subPath,
    onHeaderChange,
    onNavigate,
  }: {
    subPath?: string;
    onHeaderChange?: (o: { title: string }) => void;
    onNavigate: (next?: string) => void;
  }) => {
    const React = require('react');
    React.useEffect(() => {
      if (subPath === 'configure/x') {
        onHeaderChange?.({ title: 'Configure x' });
      }
    }, [subPath, onHeaderChange]);

    return (
      <button data-testid="go-other" onClick={() => onNavigate('other')}>
        other
      </button>
    );
  };

  beforeEach(() => {
    mockTeamTabs = [{ key: 'sql-studio', component: SubPageTab }];
  });

  afterEach(() => {
    mockTeamTabs = [];
  });

  it('titles the sub-page that named itself and not a later one', async () => {
    globalThis.location.hash =
      '#members/teams/Eng/tab/sql-studio/t1/configure/x';
    const onHeaderChange = jest.fn();

    await act(async () => {
      render(
        <BrowserRouter>
          <MembersPanel onHeaderChange={onHeaderChange} />
        </BrowserRouter>
      );
    });

    expect(onHeaderChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ title: 'Configure x' })
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('go-other'));
    });

    expect(onHeaderChange.mock.lastCall?.[0].title).not.toBe('Configure x');
  });
});
