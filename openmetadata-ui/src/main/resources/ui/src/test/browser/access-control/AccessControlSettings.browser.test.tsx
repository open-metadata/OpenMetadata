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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { ReactNode, useEffect, useState } from 'react';
import { afterEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import ProfilePage from '../../../components/discovery/personal-space/Profile/ProfilePage';
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import {
  Effect,
  Operation,
  Policy,
} from '../../../generated/entity/policies/policy';
import { Role } from '../../../generated/entity/teams/role';
import { User } from '../../../generated/entity/teams/user';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { useSettingsHash } from '../../../hooks/useSettingsHash';
import { openPicker } from '../entity-matrix/entityMatrix';
import {
  AUTO_CLASSIFICATION_BOT_POLICY,
  DATA_CONSUMER_POLICY,
  member,
  ORGANIZATION,
  policy,
  RBAC_PREFERENCES_OFF,
  ref,
  role,
  SEEDED_POLICIES,
  serveAccessControl,
  serveRbacPreferences,
  VIEW_ALL_RULE,
} from '../fixtures/accessControl';
import { encodeCursor, serveSearch } from '../fixtures/paging';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// The toast queue is module state: a toast left by one test would cover the
// next one's targets.
afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

/**
 * useSettingsHash keeps the last hash in module state and adopts the URL's
 * hash in its mount effect, so a page mounted straight away would render the
 * previous test's panel once (and fetch for it). This mounts the hook first
 * and renders the page only after it has adopted this test's URL.
 */
const HashSynced = ({ children }: { children: ReactNode }) => {
  useSettingsHash();
  const [synced, setSynced] = useState(false);
  useEffect(() => setSynced(true), []);

  return synced ? children : null;
};

/**
 * Opens the signed-in admin's settings (the personal-space profile) at
 * `#access-control[/<subPath>]`, or at `hash` when given, and waits for
 * `ready`.
 */
const mount = async (subPath: string, ready: Locator, hash?: string) => {
  useAppModeStore.setState({ currentMode: AI_APP_MODE });
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
  );
  const screen = await renderApp(
    `/my-data#${hash ?? `access-control${subPath ? `/${subPath}` : ''}`}`,
    ADMIN_USER,
    {
      router: (
        <HashSynced>
          <ProfilePage />
        </HashSynced>
      ),
      wrap: (app) => (
        <>
          <ToastProvider />
          {app}
        </>
      ),
    }
  );

  await expect.element(ready, { timeout: scaled(60_000) }).toBeVisible();

  return screen;
};

const header = () => page.getByTestId('profile-content-header');
const headerSave = () => header().getByRole('button', { name: 'Save' });
const toast = (text: RegExp) =>
  page.getByRole('alertdialog').or(page.getByRole('alert')).filter({
    hasText: text,
  });
const editor = () => page.getByCSS('.om-block-editor[contenteditable="true"]');
const tab = (name: RegExp) => page.getByRole('tab', { name });
const rolesList = () => page.getByTestId('roles-list-container');
const policiesList = () => page.getByTestId('policies-list-container');
const roleDetail = () => page.getByTestId('role-detail-container');
const policyDetail = () => page.getByTestId('policy-detail-container');

/** Picks `option` in a core Autocomplete and waits for its chip. */
const pick = async (field: Locator, option: string, filter = option) => {
  const choice = page.getByRole('option', { name: option, exact: true });
  await userEvent.fill(field.getByRole('combobox'), filter);
  await userEvent.click(choice);

  await expect
    .element(
      field
        .getByTestId('autocomplete-selected-item')
        .filter({ hasText: option })
    )
    .toBeVisible();
};

const closeListbox = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

const pickAllResourcesAndOperations = async () => {
  const form = page.getByTestId('rule-form');

  await expect
    .element(form.getByRole('checkbox', { name: 'All assets' }))
    .toBeChecked();

  await userEvent.click(form.getByText('Do anything', { exact: true }));
};

const ROLE = role('AaPW%Roles-1', 1, [DATA_CONSUMER_POLICY], {
  displayName: 'AaPW Roles 1',
  description: 'playwright for roles description',
});
const roleHash = (r: Role) =>
  `roles/${encodeURIComponent(r.fullyQualifiedName ?? r.name)}`;

const POLICY = policy('AaPW%Policy-1', 11, {
  displayName: 'AaPW Policy 1',
  description: 'playwright for policy description',
});
const policyHash = (p: Policy) =>
  `policies/${encodeURIComponent(p.fullyQualifiedName ?? p.name)}`;

describe('Access Control › landing', suiteTimeout(150_000), () => {
  test('shows the four cards and each opens its panel', async () => {
    serveAccessControl({ roles: [ROLE] });
    const auditLogCalls: URL[] = [];
    worker.use(
      http.get('/api/v1/search/query', () =>
        HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
      ),
      http.get('/api/v1/audit/logs', ({ request }) => {
        auditLogCalls.push(new URL(request.url));

        return HttpResponse.json({ data: [], paging: { total: 0 } });
      })
    );
    const nav = page.getByTestId('profile-nav-access-control');
    await mount('', nav, 'profile');
    await userEvent.click(nav);

    await expect
      .element(page.getByTestId('access-control-card-roles'))
      .toBeVisible();

    for (const card of ['policies', 'permission-debugger', 'audit-logs']) {
      await expect
        .element(page.getByTestId(`access-control-card-${card}`))
        .toBeVisible();
    }

    const backToLanding = async () => {
      await userEvent.click(
        header()
          .getByLabelText('Breadcrumb')
          .getByRole('link', { name: 'Access Control', exact: true })
      );

      await expect
        .element(page.getByTestId('access-control-card-roles'))
        .toBeVisible();
    };

    await userEvent.click(page.getByTestId('access-control-card-roles'));

    await expect
      .element(rolesList().getByTestId(`role-${ROLE.displayName}`))
      .toBeVisible();

    await backToLanding();
    await userEvent.click(page.getByTestId('access-control-card-policies'));

    await expect
      .element(
        policiesList().getByTestId(`policy-${DATA_CONSUMER_POLICY.displayName}`)
      )
      .toBeVisible();

    await backToLanding();
    await userEvent.click(
      page.getByTestId('access-control-card-permission-debugger')
    );

    await expect
      .element(page.getByTestId('admin-permission-debugger'))
      .toBeVisible();

    await backToLanding();
    await userEvent.click(page.getByTestId('access-control-card-audit-logs'));

    await expect.element(page.getByTestId('audit-logs-page')).toBeVisible();
    await expect.poll(() => auditLogCalls.length).toBeGreaterThan(0);
  });
});

describe('Access Control › policy enforcement', suiteTimeout(150_000), () => {
  const row = (surface: string) =>
    page.getByTestId(`policy-enforcement-${surface}`);
  const status = (surface: string) =>
    page.getByTestId(`policy-enforcement-${surface}-status`);
  const toggle = (surface: string) =>
    page.getByTestId(`policy-enforcement-${surface}-switch`);

  test('shows each surface with its status and how many are enforced', async () => {
    serveAccessControl();
    serveRbacPreferences({
      policyEnforcement: {
        ...RBAC_PREFERENCES_OFF.policyEnforcement,
        search: { enabled: true },
      },
    });
    await mount('', page.getByTestId('policy-enforcement'));

    await expect.element(status('search')).toHaveTextContent('Enforced');
    await expect
      .element(status('knowledgeGraph'))
      .toHaveTextContent('Not enforced');
    await expect.element(status('listApis')).toHaveTextContent('Not enforced');
    await expect
      .element(page.getByTestId('policy-enforcement-count'))
      .toHaveTextContent('1 of 3 enforced');
    await expect
      .element(row('search'))
      .toHaveTextContent('/api/v1/search/query');
  });

  test('switches one surface and leaves the others', async () => {
    serveAccessControl();
    const preferences = serveRbacPreferences();
    await mount('', page.getByTestId('policy-enforcement'));

    await expect
      .poll(
        () =>
          (
            toggle('listApis')
              .element()
              .querySelector('input') as HTMLInputElement
          ).disabled
      )
      .toBe(false);

    await userEvent.click(toggle('listApis'));

    await expect.element(status('listApis')).toHaveTextContent('Enforced');
    await expect
      .element(page.getByTestId('policy-enforcement-count'))
      .toHaveTextContent('1 of 3 enforced');
    expect(preferences.patches).toEqual([
      [
        {
          op: 'replace',
          path: '/policyEnforcement/listApis/enabled',
          value: true,
        },
      ],
    ]);
    expect(preferences.current().policyEnforcement?.search?.enabled).toBe(
      false
    );
  });
});

// The matrix loads every cursor page before applying its rule and assignment
// filters. The hash still needs to restore pages linked by the old list.
interface AccessControlListSpec {
  name: string;
  listPath: string;
  container: () => Locator;
  rowTestId: (label: string) => string;
  searchTestId: string;
  deletePopoverTestId: string;
  serve: (names: string[]) => ReturnType<typeof serveAccessControl>;
}

const PAGE_SIZE = 15;
// 20 Alpha then 20 Beta: list page 2 mixes both, so search hits cannot pass
// for the list page they replaced.
const ALPHA = Array.from(
  { length: 20 },
  (_, i) => `AaPW-Alpha-${String(i).padStart(2, '0')}`
);
const BETA = Array.from(
  { length: 20 },
  (_, i) => `AaPW-Beta-${String(i).padStart(2, '0')}`
);
const LISTED = [...ALPHA, ...BETA];

const hashParams = () => new URLSearchParams(location.hash.split('?')[1]);
const pageIndicator = (list: Locator) => list.getByText(/^Page \d+ of \d+$/);

const stopRecorders: (() => void)[] = [];

afterEach(() => stopRecorders.splice(0).forEach((stop) => stop()));

const recordRequests = (path: string) => {
  const queries: URLSearchParams[] = [];
  const record = ({ request }: { request: Request }) => {
    const url = new URL(request.url);
    if (url.pathname === path) {
      queries.push(url.searchParams);
    }
  };
  worker.events.on('request:start', record);
  stopRecorders.push(() =>
    worker.events.removeListener('request:start', record)
  );

  return queries;
};

const last = (queries: URLSearchParams[]) => queries[queries.length - 1];

const describeAccessControlList = (spec: AccessControlListSpec) => {
  const row = (label: string) =>
    spec.container().getByTestId(spec.rowTestId(label));
  const subPath = spec.name;
  const pageTwoHash = `access-control/${subPath}?page=2&cursorType=after&cursor=${encodeCursor(
    PAGE_SIZE
  )}`;

  describe(
    `Access Control › ${spec.name} pagination and search`,
    suiteTimeout(150_000),
    () => {
      test('collects server pages once and keeps next and previous in the hash', async () => {
        spec.serve([
          ...LISTED,
          ...Array.from({ length: 81 }, (_, i) => 'Extra-' + i),
        ]);
        const list = recordRequests(spec.listPath);
        await mount(subPath, row(LISTED[0]));

        await expect
          .element(spec.container().getByTestId('previous'))
          .toBeDisabled();
        expect(last(list).get('limit')).toBe('100');
        expect(last(list).get('after')).toBe(encodeCursor(100));

        const loaded = list.length;

        await userEvent.click(spec.container().getByTestId('next'));

        await expect.element(row(LISTED[PAGE_SIZE])).toBeVisible();
        await expect.element(row(LISTED[0])).not.toBeInTheDocument();
        expect(list).toHaveLength(loaded);
        expect(hashParams().get('page')).toBe('2');
        expect(hashParams().get('cursor')).toBeNull();

        await userEvent.click(spec.container().getByTestId('previous'));

        await expect.element(row(LISTED[0])).toBeVisible();
        expect(list).toHaveLength(loaded);
        expect(hashParams().get('page')).toBe('1');
      });

      test('reload restores page 2 from a legacy after-cursor link', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount('', row(LISTED[PAGE_SIZE]), pageTwoHash);

        await expect.element(row(LISTED[0])).not.toBeInTheDocument();
        expect(last(list).get('after')).toBeNull();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 2 of /);
      });

      test('reload restores a legacy before-cursor link beyond the first server batch', async () => {
        const names = Array.from(
          { length: 126 },
          (_, i) => `Access-${String(i).padStart(3, '0')}`
        );
        spec.serve(names);
        const list = recordRequests(spec.listPath);
        const params = new URLSearchParams({
          page: '5',
          pageSize: '25',
          cursorType: 'before',
          cursor: encodeCursor(125),
        });

        await mount('', row(names[100]), `access-control/${subPath}?${params}`);

        expect(last(list).get('after')).toBe(encodeCursor(100));
        await expect.element(row(names[99])).not.toBeInTheDocument();
        await expect.element(row(names[124])).toBeVisible();
        await expect.element(row(names[125])).not.toBeInTheDocument();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 5 of 6$/);

        await userEvent.click(spec.container().getByTestId('previous'));

        await expect.element(row(names[75])).toBeVisible();
        await expect.element(row(names[100])).not.toBeInTheDocument();
        expect(hashParams().get('pageSize')).toBe('25');
        expect(hashParams().get('page')).toBe('4');
        expect(hashParams().get('cursor')).toBeNull();
      });

      test('Previous after a reload on page 3 drops the old cursor', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount(
          '',
          row(LISTED[2 * PAGE_SIZE]),
          `access-control/${subPath}?page=3&cursorType=after&cursor=${encodeCursor(
            2 * PAGE_SIZE
          )}`
        );

        await userEvent.click(spec.container().getByTestId('previous'));

        await expect.element(row(LISTED[PAGE_SIZE])).toBeVisible();
        await expect
          .element(row(LISTED[2 * PAGE_SIZE]))
          .not.toBeInTheDocument();
        expect(last(list).get('before')).toBeNull();
        expect(hashParams().get('page')).toBe('2');
        expect(hashParams().get('cursorType')).toBeNull();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 2 of /);
      });

      test('page size change restores the new limit in the hash', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount(subPath, row(LISTED[0]));

        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent('Page 1 of 3');
        await expect.element(row(LISTED[14])).toBeVisible();
        await expect.element(row(LISTED[PAGE_SIZE])).not.toBeInTheDocument();

        const records = spec
          .container()
          .getByRole('button', { name: 'Records' });
        await userEvent.click(records);

        await expect
          .element(page.getByTestId('rows-per-page-option-25'))
          .toBeInTheDocument();

        await userEvent.keyboard('{ArrowDown}{Enter}');

        await expect.poll(() => hashParams().get('pageSize')).toBe('25');
        expect(last(list).get('limit')).toBe('100');
        await expect.element(row(LISTED[24])).toBeVisible();
      });

      test('a page size change keeps the term and restarts at page one', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount(
          '',
          row(BETA[PAGE_SIZE]),
          `access-control/${subPath}?search=beta&page=2`
        );

        await userEvent.click(
          spec.container().getByRole('button', { name: 'Records' })
        );

        await expect
          .element(page.getByTestId('rows-per-page-option-25'))
          .toBeInTheDocument();

        await userEvent.keyboard('{ArrowDown}{Enter}');

        await expect.poll(() => hashParams().get('pageSize')).toBe('25');
        expect(last(list).get('limit')).toBe('100');
        await expect.element(row(BETA[0])).toBeVisible();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 1 of /);
        expect(hashParams().get('search')).toBe('beta');
        expect(hashParams().get('page')).toBe('1');
      });

      test('a delete during a search reloads page 1 of the hits with the term kept', async () => {
        const server = spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount(
          '',
          row(BETA[PAGE_SIZE]),
          `access-control/${subPath}?search=beta&page=2`
        );
        const before = list.length;

        await userEvent.click(
          spec.container().getByTestId(`delete-action-${BETA[PAGE_SIZE]}`)
        );
        await userEvent.click(
          page.getByTestId(`${spec.deletePopoverTestId}-confirm`)
        );

        await expect.element(row(BETA[0])).toBeVisible();
        await expect.poll(() => list.length).toBeGreaterThan(before);
        expect(last(list).get('after')).toBeNull();
        expect(server.deletes).toHaveLength(1);
        expect(server.deletes[0]).toContain(BETA[PAGE_SIZE]);
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 1 of /);
        expect(hashParams().get('search')).toBe('beta');
        expect(hashParams().get('page')).toBe('1');
      });

      test('search restarts at page 1, pages through hits and survives reload', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        const screen = await mount('', row(LISTED[PAGE_SIZE]), pageTwoHash);

        await userEvent.fill(page.getByTestId(spec.searchTestId), 'beta');

        const loaded = list.length;

        await expect.element(row(BETA[0])).toBeVisible();
        await expect.element(row(ALPHA[PAGE_SIZE])).not.toBeInTheDocument();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 1 of /);
        expect(hashParams().get('search')).toBe('beta');
        expect(hashParams().get('cursor')).toBeNull();

        await userEvent.click(spec.container().getByTestId('next'));

        await expect.poll(() => hashParams().get('page')).toBe('2');
        expect(list).toHaveLength(loaded);
        await expect.element(row(BETA[PAGE_SIZE])).toBeVisible();
        await expect.element(row(BETA[0])).not.toBeInTheDocument();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 2 of /);

        const reloadHash = location.hash.slice(1);
        const beforeReload = list.length;
        await screen.unmount();
        await mount('', row(BETA[PAGE_SIZE]), reloadHash);

        expect(list.length).toBeGreaterThan(beforeReload);
        await expect
          .element(page.getByTestId(spec.searchTestId))
          .toHaveValue('beta');
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 2 of /);
      });

      test('clearing the search returns to the complete list', async () => {
        spec.serve(LISTED);
        const list = recordRequests(spec.listPath);
        await mount('', row(BETA[0]), `access-control/${subPath}?search=beta`);

        await expect.element(row(ALPHA[0])).not.toBeInTheDocument();

        const before = list.length;
        await userEvent.fill(page.getByTestId(spec.searchTestId), '');

        await expect.element(row(ALPHA[0])).toBeVisible();
        expect(list).toHaveLength(before);
        expect(last(list).get('after')).toBeNull();
        expect(hashParams().get('search')).toBeNull();
        await expect
          .element(pageIndicator(spec.container()))
          .toHaveTextContent(/^Page 1 of /);
      });

      test('a search with no hits shows the empty state', async () => {
        spec.serve(LISTED);
        await mount(subPath, row(LISTED[0]));

        await userEvent.fill(
          page.getByTestId(spec.searchTestId),
          'no-such-entry'
        );

        await expect
          .element(spec.container().getByText(/no .* found/i))
          .toBeVisible();
        await expect.element(row(LISTED[0])).not.toBeInTheDocument();
      });
    }
  );
};

describeAccessControlList({
  name: 'roles',
  listPath: '/api/v1/roles',
  container: () => rolesList(),
  rowTestId: (label) => `role-${label}`,
  searchTestId: 'roles-search',
  deletePopoverTestId: 'delete-role-popover',
  serve: (names) =>
    serveAccessControl({
      roles: names.map((name, i) =>
        role(name, 100 + i, [DATA_CONSUMER_POLICY])
      ),
    }),
});

describeAccessControlList({
  name: 'policies',
  listPath: '/api/v1/policies',
  container: () => policiesList(),
  rowTestId: (label) => `policy-${label}`,
  searchTestId: 'policies-search',
  deletePopoverTestId: 'delete-policy-popover',
  serve: (names) =>
    serveAccessControl({
      policies: names.map((name, i) => policy(name, 100 + i)),
    }),
});

describe('Access Control › roles', suiteTimeout(150_000), () => {
  test('creates a role from the form and lands on its detail', async () => {
    const server = serveAccessControl();
    await mount('roles', header().getByTestId('add-role'));
    await userEvent.click(header().getByTestId('add-role'));

    await expect.element(page.getByTestId('add-role-container')).toBeVisible();

    await userEvent.fill(
      page.getByTestId('role-name-input').getByRole('textbox'),
      'Aa PW-AC-Role'
    );
    await pick(
      page.getByTestId('role-policies-select'),
      DATA_CONSUMER_POLICY.displayName ?? '',
      'Data Consumer'
    );
    await closeListbox();
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.element(toast(/successfully/i)).toBeVisible();

    await userEvent.click(tab(/policies/i));

    await expect
      .element(roleDetail().getByTestId(DATA_CONSUMER_POLICY.displayName ?? ''))
      .toBeVisible();

    expect(server.roleCreates).toEqual([
      {
        name: 'Aa PW-AC-Role',
        description: '',
        policies: [DATA_CONSUMER_POLICY.fullyQualifiedName],
      },
    ]);
  });

  test('the role detail lists its policies, teams and users', async () => {
    const user = member(1, [ROLE]);
    serveAccessControl({ roles: [ROLE], users: [user] });
    await mount('roles', rolesList().getByTestId(`role-${ROLE.displayName}`));
    await userEvent.click(
      rolesList()
        .getByTestId(`role-${ROLE.displayName}`)
        .getByTestId('role-name')
    );

    await expect.element(roleDetail()).toBeVisible();
    await expect
      .element(
        roleDetail().getByRole('rowheader', { name: 'Task', exact: true })
      )
      .toBeVisible();

    await userEvent.click(tab(/policies/i));

    await expect
      .element(roleDetail().getByText(DATA_CONSUMER_POLICY.displayName ?? ''))
      .toBeVisible();

    await userEvent.click(tab(/who has it/i));

    await expect.element(page.getByText('No Teams Found')).toBeVisible();

    await expect
      .element(page.getByRole('rowheader', { name: user.displayName }))
      .toBeVisible();
  });

  test('edits the role description', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleHash(ROLE), roleDetail());
    await openPicker(page.getByTestId('edit-description-btn'), editor());
    await userEvent.click(editor());
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
    await userEvent.keyboard('Updated role description');
    await userEvent.click(roleDetail().getByRole('button', { name: 'Save' }));

    await expect.element(editor()).not.toBeInTheDocument();
    await expect
      .element(roleDetail().getByText('Updated role description'))
      .toBeVisible();

    expect(server.role(ROLE.name)?.description).toBe(
      '<p>Updated role description</p>'
    );
  });

  test('renames the role from the header', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleHash(ROLE), roleDetail());
    await userEvent.click(header().getByTestId('rename-role-btn'));
    const input = header().getByTestId('rename-input').getByRole('textbox');
    await userEvent.fill(input, 'Renamed Role');
    await userEvent.click(headerSave());

    await expect
      .element(header().getByTestId('rename-input'))
      .not.toBeInTheDocument();
    await expect
      .poll(() => page.getByText('Renamed Role').all())
      .toHaveLength(2);

    expect(server.patches).toEqual([
      {
        target: `roles:${ROLE.name}`,
        ops: [{ op: 'replace', path: '/displayName', value: 'Renamed Role' }],
      },
    ]);
  });

  test('adds a policy to the role', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleHash(ROLE), roleDetail());
    await userEvent.click(tab(/policies/i));
    await userEvent.click(roleDetail().getByTestId('add-policy'));
    await pick(
      page.getByTestId('add-policy-select'),
      AUTO_CLASSIFICATION_BOT_POLICY.displayName ?? ''
    );
    await closeListbox();
    await userEvent.click(roleDetail().getByRole('button', { name: 'Save' }));

    await expect
      .element(roleDetail().getByText(AUTO_CLASSIFICATION_BOT_POLICY.name))
      .toBeVisible();

    expect(
      server.role(ROLE.name)?.policies?.map((p) => p.fullyQualifiedName)
    ).toEqual([
      DATA_CONSUMER_POLICY.fullyQualifiedName,
      AUTO_CLASSIFICATION_BOT_POLICY.fullyQualifiedName,
    ]);
  });

  test('removes a policy from the role', async () => {
    const extra = policy('AaPW%Policy-2', 12, { displayName: 'AaPW Policy 2' });
    const withTwo = {
      ...ROLE,
      policies: [ref(DATA_CONSUMER_POLICY, 'policy'), ref(extra, 'policy')],
    };
    const server = serveAccessControl({
      roles: [withTwo],
      policies: [...SEEDED_POLICIES, extra],
    });
    await mount(roleHash(ROLE), roleDetail());
    await userEvent.click(tab(/policies/i));
    await userEvent.click(page.getByTestId(`remove-${extra.displayName}`));

    await expect
      .element(page.getByTestId('remove-entity-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('remove-entity-popover-confirm'));

    await expect
      .element(roleDetail().getByText(extra.displayName ?? ''))
      .not.toBeInTheDocument();

    expect(
      server.role(ROLE.name)?.policies?.map((p) => p.fullyQualifiedName)
    ).toEqual([DATA_CONSUMER_POLICY.fullyQualifiedName]);
  });

  test('removes a user from the role from Who has it', async () => {
    const user = member(1, [ROLE]);
    const server = serveAccessControl({ roles: [ROLE], users: [user] });
    await mount(roleHash(ROLE), roleDetail());
    await userEvent.click(tab(/who has it/i));

    await expect
      .element(page.getByRole('rowheader', { name: user.displayName }))
      .toBeVisible();

    await userEvent.click(page.getByTestId(`remove-${user.displayName}`));

    await expect
      .element(page.getByTestId('remove-entity-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('remove-entity-popover-confirm'));

    await expect
      .element(page.getByRole('rowheader', { name: user.displayName }))
      .not.toBeInTheDocument();

    expect(server.user(user.id)?.roles).toEqual([]);
  });

  test('deletes a role from the roles list', async () => {
    const kept = role('AaPW%Roles-3', 3, [DATA_CONSUMER_POLICY], {
      displayName: 'AaPW Roles 3',
    });
    const server = serveAccessControl({ roles: [ROLE, kept] });
    await mount('roles', rolesList().getByTestId(`role-${ROLE.displayName}`));
    await userEvent.click(
      rolesList().getByTestId(`delete-action-${ROLE.displayName}`)
    );

    await expect.element(page.getByTestId('delete-role-popover')).toBeVisible();

    await userEvent.click(page.getByTestId('delete-role-popover-confirm'));

    await expect.element(toast(/successfully/i)).toBeVisible();
    // The list reloads after the delete; the kept row marks it loaded.
    await expect
      .element(rolesList().getByTestId(`role-${kept.displayName}`))
      .toBeVisible();
    await expect
      .element(rolesList().getByTestId(`role-${ROLE.displayName}`))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      `roles:${ROLE.name}?hardDelete=true&recursive=false`,
    ]);
  });

  test('deletes a role from its detail header and returns to the list', async () => {
    const kept = role('AaPW%Roles-3', 3, [DATA_CONSUMER_POLICY], {
      displayName: 'AaPW Roles 3',
    });
    const server = serveAccessControl({ roles: [ROLE, kept] });
    await mount('roles', rolesList().getByTestId(`role-${ROLE.displayName}`));
    await userEvent.click(
      rolesList()
        .getByTestId(`role-${ROLE.displayName}`)
        .getByTestId('role-name')
    );
    await userEvent.click(header().getByTestId('delete-role-btn'));

    await expect.element(page.getByTestId('delete-role-popover')).toBeVisible();

    await userEvent.click(page.getByTestId('delete-role-popover-confirm'));

    // The kept row marks the list as loaded.
    await expect
      .element(rolesList().getByTestId(`role-${kept.displayName}`))
      .toBeVisible();
    await expect
      .element(rolesList().getByTestId(`role-${ROLE.displayName}`))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      `roles:${ROLE.name}?hardDelete=true&recursive=false`,
    ]);
  });
});

describe('Access Control › policies', suiteTimeout(150_000), () => {
  test('creates a policy from the form and lands on its detail', async () => {
    const server = serveAccessControl();
    await mount('policies', header().getByTestId('add-policy'));
    await userEvent.click(header().getByTestId('add-policy'));

    await expect
      .element(page.getByTestId('add-policy-container'))
      .toBeVisible();

    await userEvent.fill(
      page.getByTestId('policy-name-input').getByRole('textbox'),
      'Aa PW-AC-Policy'
    );
    await userEvent.fill(
      page.getByTestId('rule-name').getByRole('textbox'),
      'Aa PW-Rule'
    );
    await pickAllResourcesAndOperations();
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.element(toast(/successfully/i)).toBeVisible();
    await expect.element(policyDetail()).toBeVisible();
    await expect.element(page.getByTestId('rule-Aa PW-Rule')).toBeVisible();

    expect(server.policyCreates).toHaveLength(1);
    expect(server.policyCreates[0]).toMatchObject({
      name: 'Aa PW-AC-Policy',
      rules: [
        {
          name: 'Aa PW-Rule',
          resources: ['all'],
          operations: [Operation.All],
          effect: Effect.Allow,
        },
      ],
    });
  });

  test('the policy detail lists its rules, roles and teams', async () => {
    const linkedRole = role('AaPW%Roles-2', 2, [POLICY], {
      displayName: 'AaPW Roles 2',
    });
    serveAccessControl({
      roles: [linkedRole],
      policies: [POLICY],
      teams: [{ ...ORGANIZATION, policies: [ref(POLICY, 'policy')] }],
    });
    await mount(
      'policies',
      policiesList().getByTestId(`policy-${POLICY.displayName}`)
    );
    await userEvent.click(
      policiesList()
        .getByTestId(`policy-${POLICY.displayName}`)
        .getByTestId('policy-name')
    );

    await expect
      .element(page.getByTestId(`rule-${VIEW_ALL_RULE.name}`))
      .toBeVisible();

    await userEvent.click(tab(/roles/i));

    await expect
      .element(page.getByTestId(linkedRole.displayName ?? ''))
      .toBeVisible();

    await userEvent.click(tab(/teams/i));

    await expect.element(page.getByTestId(ORGANIZATION.name)).toBeVisible();
  });

  test('edits the policy description', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());
    await openPicker(page.getByTestId('edit-description-btn'), editor());
    await userEvent.click(editor());
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
    await userEvent.keyboard('Updated policy description');
    await userEvent.click(policyDetail().getByRole('button', { name: 'Save' }));

    await expect.element(editor()).not.toBeInTheDocument();
    await expect
      .element(policyDetail().getByText('Updated policy description'))
      .toBeVisible();

    expect(server.policy(POLICY.name)?.description).toBe(
      '<p>Updated policy description</p>'
    );
  });

  test('renames the policy from the header', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(header().getByTestId('rename-policy-btn'));
    const input = header().getByTestId('rename-input').getByRole('textbox');
    await userEvent.fill(input, 'Renamed Policy');
    await userEvent.click(headerSave());

    await expect
      .element(header().getByTestId('rename-input'))
      .not.toBeInTheDocument();
    await expect
      .poll(() => page.getByText('Renamed Policy').all())
      .toHaveLength(2);

    expect(server.policy(POLICY.name)?.displayName).toBe('Renamed Policy');
  });

  test('adds a rule inline and keeps the existing one', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());

    await expect
      .element(page.getByTestId(`rule-${VIEW_ALL_RULE.name}`))
      .toBeVisible();

    await userEvent.click(page.getByTestId('add-rule'));

    await expect.element(page.getByTestId('rule-form')).toBeVisible();
    await expect.element(policyDetail()).toBeVisible();

    await userEvent.fill(
      page.getByTestId('rule-name').getByRole('textbox'),
      'Aa PW-Rule-2'
    );
    await pickAllResourcesAndOperations();
    await userEvent.click(page.getByTestId('save-rule'));

    await expect.element(policyDetail()).toBeVisible();
    await expect.element(page.getByTestId('rule-Aa PW-Rule-2')).toBeVisible();
    await expect
      .element(page.getByTestId(`rule-${VIEW_ALL_RULE.name}`))
      .toBeVisible();

    expect(server.policy(POLICY.name)?.rules?.map((r) => r.name)).toEqual([
      VIEW_ALL_RULE.name,
      'Aa PW-Rule-2',
    ]);
  });

  test('offers readable resources and leaves internal ones out', async () => {
    serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(page.getByTestId('add-rule'));
    await userEvent.click(page.getByText('All assets', { exact: true }));

    await expect
      .element(page.getByRole('checkbox', { name: 'Knowledge Graph (SPARQL)' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('checkbox', { name: 'Agent Strategy' }))
      .not.toBeInTheDocument();
  });

  test('finds a resource by the name the API uses', async () => {
    serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(page.getByTestId('add-rule'));
    await userEvent.click(page.getByText('All assets', { exact: true }));
    await userEvent.fill(
      page.getByRole('textbox', { name: 'Asset Type' }),
      'rdf'
    );

    await expect
      .element(page.getByRole('checkbox', { name: 'Knowledge Graph (SPARQL)' }))
      .toBeVisible();
  });

  test('shows an internal resource an existing rule already names', async () => {
    const internalRule = {
      ...VIEW_ALL_RULE,
      resources: ['agentStrategy'],
    };
    serveAccessControl({ policies: [{ ...POLICY, rules: [internalRule] }] });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(page.getByTestId(`edit-rule-${internalRule.name}`));

    await expect
      .element(page.getByRole('checkbox', { name: 'Agent Strategy' }))
      .toBeChecked();
  });

  test('edits a rule inline, prefilled', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(page.getByTestId(`edit-rule-${VIEW_ALL_RULE.name}`));
    const ruleName = page.getByTestId('rule-name').getByRole('textbox');

    await expect.element(page.getByTestId('rule-form')).toBeVisible();
    await expect.element(ruleName).toHaveValue(VIEW_ALL_RULE.name);

    await userEvent.fill(ruleName, `${VIEW_ALL_RULE.name}-Updated`);
    await userEvent.click(page.getByTestId('save-rule'));

    await expect.element(policyDetail()).toBeVisible();
    await expect
      .element(page.getByTestId(`rule-${VIEW_ALL_RULE.name}-Updated`))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`rule-${VIEW_ALL_RULE.name}`))
      .not.toBeInTheDocument();

    expect(server.policy(POLICY.name)?.rules?.map((r) => r.name)).toEqual([
      `${VIEW_ALL_RULE.name}-Updated`,
    ]);
  });

  test('deletes a rule only once the removal is confirmed', async () => {
    const extraRule = { ...VIEW_ALL_RULE, name: 'Aa PW-Extra-Rule' };
    const server = serveAccessControl({
      policies: [{ ...POLICY, rules: [VIEW_ALL_RULE, extraRule] }],
    });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(page.getByTestId(`delete-rule-${extraRule.name}`));

    await expect.element(page.getByTestId('delete-rule-popover')).toBeVisible();

    await userEvent.click(page.getByTestId('delete-rule-popover-cancel'));

    await expect
      .element(page.getByTestId('delete-rule-popover'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId(`rule-${extraRule.name}`))
      .toBeVisible();

    expect(server.patches).toEqual([]);

    await userEvent.click(page.getByTestId(`delete-rule-${extraRule.name}`));
    await userEvent.click(page.getByTestId('delete-rule-popover-confirm'));

    await expect
      .element(page.getByTestId(`rule-${extraRule.name}`))
      .not.toBeInTheDocument();

    expect(server.policy(POLICY.name)?.rules?.map((r) => r.name)).toEqual([
      VIEW_ALL_RULE.name,
    ]);
  });

  test('removes a role from the policy from the Roles tab', async () => {
    const linkedRole = role('AaPW%Roles-2', 2, [POLICY, DATA_CONSUMER_POLICY], {
      displayName: 'AaPW Roles 2',
    });
    const server = serveAccessControl({
      roles: [linkedRole],
      policies: [...SEEDED_POLICIES, POLICY],
    });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(tab(/roles/i));

    await expect
      .element(page.getByTestId(linkedRole.displayName ?? ''))
      .toBeVisible();

    await userEvent.click(page.getByTestId(`remove-${linkedRole.displayName}`));
    await userEvent.click(page.getByTestId('remove-entity-popover-confirm'));

    await expect
      .element(page.getByTestId(linkedRole.displayName ?? ''))
      .not.toBeInTheDocument();

    expect(
      server.role(linkedRole.name)?.policies?.map((p) => p.fullyQualifiedName)
    ).toEqual([DATA_CONSUMER_POLICY.fullyQualifiedName]);
  });

  test('removes a team from the policy from the Teams tab', async () => {
    const server = serveAccessControl({
      policies: [POLICY],
      teams: [{ ...ORGANIZATION, policies: [ref(POLICY, 'policy')] }],
    });
    await mount(policyHash(POLICY), policyDetail());
    await userEvent.click(tab(/teams/i));

    await expect.element(page.getByTestId(ORGANIZATION.name)).toBeVisible();

    await userEvent.click(page.getByTestId(`remove-${ORGANIZATION.name}`));
    await userEvent.click(page.getByTestId('remove-entity-popover-confirm'));

    await expect
      .element(page.getByTestId(ORGANIZATION.name))
      .not.toBeInTheDocument();

    expect(server.team(ORGANIZATION.name)?.policies).toEqual([]);
  });

  test('deletes a policy from the policies list', async () => {
    const server = serveAccessControl({
      policies: [POLICY, DATA_CONSUMER_POLICY],
    });
    await mount(
      'policies',
      policiesList().getByTestId(`policy-${POLICY.displayName}`)
    );
    await userEvent.click(
      policiesList().getByTestId(`delete-action-${POLICY.displayName}`)
    );

    await expect
      .element(page.getByTestId('delete-policy-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-policy-popover-confirm'));

    await expect.element(toast(/successfully/i)).toBeVisible();
    // The list reloads after the delete; the kept row marks it loaded.
    await expect
      .element(
        policiesList().getByTestId(`policy-${DATA_CONSUMER_POLICY.displayName}`)
      )
      .toBeVisible();
    await expect
      .element(policiesList().getByTestId(`policy-${POLICY.displayName}`))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      `policies:${POLICY.name}?hardDelete=true&recursive=false`,
    ]);
  });

  test('deletes a policy from its detail header and returns to the list', async () => {
    const server = serveAccessControl({
      policies: [POLICY, DATA_CONSUMER_POLICY],
    });
    await mount(
      'policies',
      policiesList().getByTestId(`policy-${POLICY.displayName}`)
    );
    await userEvent.click(
      policiesList()
        .getByTestId(`policy-${POLICY.displayName}`)
        .getByTestId('policy-name')
    );
    await userEvent.click(header().getByTestId('delete-policy-btn'));

    await expect
      .element(page.getByTestId('delete-policy-popover'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-policy-popover-confirm'));

    // The kept row marks the list as loaded.
    await expect
      .element(
        policiesList().getByTestId(`policy-${DATA_CONSUMER_POLICY.displayName}`)
      )
      .toBeVisible();
    await expect
      .element(policiesList().getByTestId(`policy-${POLICY.displayName}`))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      `policies:${POLICY.name}?hardDelete=true&recursive=false`,
    ]);
  });
});

describe('Access Control › permission debugger', suiteTimeout(150_000), () => {
  const mountClassicDebugger = async () => {
    useAppModeStore.getState().reset();
    worker.use(
      http.get('/api/v1/users/loggedInUser', () =>
        HttpResponse.json(ADMIN_USER)
      ),
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    await renderApp('/settings/access/permission-debugger', ADMIN_USER);

    await expect
      .element(page.getByTestId('admin-permission-debugger'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('debugger-question'))
      .not.toBeInTheDocument();
  };

  const debugInfo = (name: string) => ({
    user: { id: ADMIN_USER.id, type: 'user', name },
    directRoles: [],
    teamPermissions: [],
    inheritedPermissions: [],
    summary: {
      totalRoles: 5,
      totalPolicies: 0,
      totalRules: 0,
      directRoles: 2,
      inheritedRoles: 3,
      teamCount: 0,
      maxHierarchyDepth: 0,
      effectiveOperations: [],
      deniedOperations: [],
    },
  });

  const evaluation = (url: URL) => ({
    user: {
      id: ADMIN_USER.id,
      type: 'user',
      name: url.searchParams.get('user'),
    },
    resource: url.searchParams.get('resource'),
    operation: url.searchParams.get('operation'),
    allowed: true,
    finalDecision: 'ALLOW',
    evaluationSteps: [
      {
        stepNumber: 1,
        source: 'ROLE',
        sourceEntity: { id: ROLE.id, type: 'role', name: ROLE.name },
        policy: {
          id: DATA_CONSUMER_POLICY.id,
          type: 'policy',
          name: DATA_CONSUMER_POLICY.name,
        },
        rule: VIEW_ALL_RULE.name,
        effect: 'ALLOW',
        matched: true,
        matchReason: 'Rule matches the resource and operation',
        conditionEvaluations: [],
      },
    ],
    summary: {
      totalPoliciesEvaluated: 1,
      totalRulesEvaluated: 1,
      matchingRules: 1,
      denyRules: 0,
      allowRules: 1,
      appliedPolicies: [DATA_CONSUMER_POLICY.name],
      reasonsForDecision: [],
      evaluationTimeMs: 3,
    },
  });

  test('explains the granting team for a person and rechecks the same asset for the team in AI settings', async () => {
    serveAccessControl();
    const person = member(23);
    const team = { name: 'Growth', type: 'team' };
    const user = { name: person.name, type: 'user' };
    const check = {
      resource: 'table',
      assetFqn: 'prod.sales',
      operation: Operation.ViewAll,
    };
    const grant = {
      path: ['Organization', 'Analytics', team.name, person.name],
      policy: 'Shared tables',
      role: 'Analyst',
      rule: 'View sales',
    };
    const analyst = { name: 'Analyst', id: ROLE.id };
    const calls: unknown[] = [];
    const searches = serveSearch('user', [{ ...person, entityType: 'user' }]);
    serveSearch('team', [{ ...team, entityType: 'team' }]);
    serveSearch('dataAsset', [
      { entityType: check.resource, fullyQualifiedName: check.assetFqn },
    ]);
    worker.use(
      http.get('/api/v1/permissions/debug/user/' + person.name, () =>
        HttpResponse.json({
          ...debugInfo(person.name),
          teamPermissions: [
            {
              team,
              teamHierarchy: [
                team,
                { name: 'Analytics' },
                { name: 'Organization' },
              ],
              hierarchyLevel: 0,
            },
            {
              team: { name: 'Organization' },
              teamHierarchy: [{ name: 'Organization' }],
              hierarchyLevel: 2,
              rolePermissions: [{ role: analyst, policies: [] }],
            },
          ],
        })
      ),
      http.get('/api/v1/permissions/debug/team/Growth', () =>
        HttpResponse.json(debugInfo(team.name))
      ),
      http.post('/api/v1/permissions/debug/evaluate', async ({ request }) => {
        const body = (await request.json()) as {
          principals: { type: string }[];
        };
        calls.push(body);
        const allowed = {
          decision: 'Allow',
          reason: 'Rule',
          decidedBy: grant,
          steps: [{ source: grant, effect: 'allow', matched: true }],
        };
        const result =
          body.principals[0].type === 'user'
            ? {
                principal: user,
                saved: allowed,
                members: [],
                membersChecked: 0,
                membersTotal: 0,
              }
            : {
                principal: team,
                saved: { decision: 'Deny', reason: 'NoRule' },
                members: [{ principal: user, saved: allowed }],
                membersChecked: 2,
                membersTotal: 2,
              };

        return HttpResponse.json({ results: [{ ...result, check }] });
      })
    );
    const panel = page.getByTestId('admin-permission-debugger');
    await mount('permission-debugger', panel);
    const subject = panel.getByRole('combobox', { name: 'Team or person' });
    await openPicker(
      subject,
      page.getByRole('option', { name: /PW Member 23/ })
    );

    expect(searches[0].searchParams.get('q')).toBe('*');

    await userEvent.keyboard('{ArrowDown}{Enter}');
    const action = page.getByRole('option', { name: 'View All' });
    await openPicker(panel.getByRole('button', { name: /Action/i }), action);
    await userEvent.click(action);

    expect(calls).toHaveLength(0);

    const asset = page.getByRole('option', { name: /prod.sales/ });
    await openPicker(panel.getByRole('combobox', { name: 'Asset' }), asset);
    await userEvent.click(asset);
    const verdict = panel.getByTestId('debugger-verdict');

    await expect
      .element(verdict)
      .toHaveTextContent('View sales allows this action');

    const inheritance = panel.getByTestId('inheritance');

    await expect
      .element(inheritance)
      .toHaveTextContent('Analyst → Shared tables → View sales');
    await expect.element(inheritance).toHaveTextContent('Deciding rule');

    await userEvent.click(panel.getByRole('tab', { name: 'Rules checked' }));

    await expect
      .element(panel.getByTestId('rules-checked'))
      .toHaveTextContent(
        'Organization → Analytics → Growth → ' +
          person.name +
          ' → Analyst → Shared tables'
      );

    await userEvent.fill(subject, 'Growth');

    await expect.element(verdict).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('option', { name: /Growth/ }));

    await expect
      .element(verdict)
      .toHaveTextContent('No rule grants this access');
    await expect
      .element(panel.getByTestId('debugger-members'))
      .toHaveTextContent(person.name);
    expect(calls).toEqual(
      [user, team].map((principal) => ({
        principals: [principal],
        checks: [check],
        includeSteps: true,
      }))
    );
    expect(window.location.hash).toBe('#access-control/permission-debugger');
  });

  test('picks a user before typing and distinguishes allow and deny in both themes', async () => {
    serveAccessControl();
    const person = member(17, [ROLE]);
    const searches = serveSearch('user', [{ ...person, entityType: 'user' }]);
    const deny = {
      ...VIEW_ALL_RULE,
      name: 'Block deletion',
      operations: [Operation.Delete],
      effect: Effect.Deny,
    };
    const mixed = policy('Mixed policy', 17, { rules: [VIEW_ALL_RULE, deny] });
    worker.use(
      http.get(`/api/v1/permissions/debug/user/${person.name}`, () =>
        HttpResponse.json({
          ...debugInfo(person.name),
          user: ref(person, 'user'),
          directRoles: [
            {
              role: ref(ROLE, 'role'),
              policies: [
                {
                  policy: ref(mixed, 'policy'),
                  effect: 'MIXED',
                  rules: mixed.rules,
                },
              ],
            },
          ],
        })
      )
    );
    const panel = page.getByTestId('admin-permission-debugger');
    await mountClassicDebugger();
    await openPicker(
      panel.getByRole('combobox'),
      page.getByRole('option', { name: /PW Member 17/ })
    );

    expect(searches[0].searchParams.get('q')).toBe('*');

    await userEvent.keyboard('{ArrowDown}{Enter}');
    await userEvent.click(panel.getByRole('button', { name: /Mixed policy/ }));

    const allowRule = panel.getByText(VIEW_ALL_RULE.name, { exact: true });
    const denyRule = panel.getByText(deny.name, { exact: true });

    await expect.element(allowRule).toBeVisible();
    await expect.element(denyRule).toBeVisible();

    const root = document.documentElement;
    const wasDark = root.classList.contains('dark-mode');
    try {
      for (const dark of [false, true]) {
        root.classList.toggle('dark-mode', dark);
        const allowed = getComputedStyle(allowRule.element()).color;
        const denied = getComputedStyle(denyRule.element()).color;

        expect(allowed).not.toBe(denied);
        await expect.element(allowRule).toHaveClass('tw:text-success-primary');
        await expect.element(denyRule).toHaveClass('tw:text-error-primary');
      }
    } finally {
      root.classList.toggle('dark-mode', wasDark);
    }
  });

  test('retains the classic user lookup and evaluation', async () => {
    serveAccessControl();
    // A user_search_index hit carries the user document and its entityType.
    const adminHit: User & { entityType: string } = {
      ...ADMIN_USER,
      entityType: 'user',
    };
    const searches = serveSearch('user', [adminHit]);
    const evaluations: URL[] = [];
    const debugLookups: string[] = [];
    worker.use(
      http.get('/api/v1/permissions/debug/user/:name', ({ params }) => {
        debugLookups.push(String(params.name));

        return HttpResponse.json(debugInfo(String(params.name)));
      }),
      http.get('/api/v1/permissions/debug/evaluate', ({ request }) => {
        const url = new URL(request.url);
        evaluations.push(url);

        return HttpResponse.json(evaluation(url));
      })
    );
    const debuggerPanel = page.getByTestId('admin-permission-debugger');
    await mountClassicDebugger();

    await expect
      .element(page.getByTestId('evaluate-permission-button'))
      .not.toBeInTheDocument();

    await userEvent.fill(page.getByPlaceholder(/search.*user/i), 'admin');
    await userEvent.click(page.getByRole('option', { name: /admin/i }));

    await expect
      .element(page.getByTestId('evaluate-permission-button'))
      .toBeVisible();
    // The user's own permissions, from the debug lookup's summary.
    await expect
      .element(debuggerPanel)
      .toHaveTextContent('2 direct, 3 inherited');

    expect(debugLookups).toEqual(['admin']);

    expect(searches.at(-1)?.searchParams.get('q')).toContain('admin');

    await userEvent.click(
      debuggerPanel.getByRole('button', { name: /select.*resource/i })
    );
    await userEvent.click(
      page.getByRole('option', { name: 'table', exact: true })
    );
    await userEvent.click(
      debuggerPanel.getByRole('button', { name: /select.*operation/i })
    );
    await userEvent.click(
      page.getByRole('option', { name: 'ViewAll', exact: true })
    );
    await userEvent.click(page.getByTestId('evaluate-permission-button'));
    const result = page.getByTestId('evaluation-result');

    await expect.element(result).toHaveTextContent(/allowed/i);
    await expect.element(result).toHaveTextContent(/policies.*evaluated/i);
    await expect.element(result).toHaveTextContent(/rules.*evaluated/i);
    await expect.element(result).toHaveTextContent(/step 1/i);

    expect(Object.fromEntries(evaluations[0].searchParams)).toEqual({
      user: 'admin',
      resource: 'table',
      operation: 'ViewAll',
    });
  });
});

describe('Access Control › audit logs', suiteTimeout(150_000), () => {
  test('searches, filters, clears and exports the audit logs', async () => {
    serveAccessControl();
    const lists: URL[] = [];
    const exports: URL[] = [];
    worker.use(
      http.get('/api/v1/audit/logs', ({ request }) => {
        lists.push(new URL(request.url));

        return HttpResponse.json({ data: [], paging: { total: 0 } });
      }),
      http.get('/api/v1/audit/logs/export', ({ request }) => {
        exports.push(new URL(request.url));

        return HttpResponse.json({ jobId: 'export-1', message: 'Started' });
      }),
      // The export runs as a job; it is still running when the test ends.
      http.get('/api/v1/audit/logs/export/:jobId', () =>
        HttpResponse.json({ jobId: 'export-1', status: 'IN_PROGRESS' })
      )
    );
    await mount('audit-logs', page.getByTestId('audit-logs-page'));
    const lastList = () => lists.at(-1)?.searchParams;
    const search = page.getByTestId('audit-log-search');

    await expect.poll(() => lists.length).toBeGreaterThan(0);

    await userEvent.fill(search, 'admin');

    await expect.poll(() => lastList()?.get('q')).toBe('admin');

    await userEvent.clear(search);

    await expect.poll(() => lastList()?.has('q')).toBe(false);

    const filters = page.getByTestId('audit-log-filters');
    await userEvent.click(
      filters.getByRole('button', { name: /entity.type/i })
    );
    await userEvent.click(page.getByTestId('table').getByText('Table'));

    await expect.poll(() => lastList()?.get('entityType')).toBe('table');
    await expect
      .element(page.getByTestId('filter-chip-entityType'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('remove-filter-entityType'));

    await expect.poll(() => lastList()?.has('entityType')).toBe(false);
    await expect
      .element(page.getByTestId('filter-chip-entityType'))
      .not.toBeInTheDocument();

    await userEvent.fill(search, 'test');

    await expect.poll(() => lastList()?.get('q')).toBe('test');

    await userEvent.click(page.getByTestId('clear-filters'));

    await expect.poll(() => lastList()?.has('q')).toBe(false);
    await expect
      .element(page.getByTestId('filter-selection-container'))
      .not.toBeInTheDocument();

    await userEvent.click(header().getByTestId('export-audit-logs-button'));
    const confirm = page.getByTestId('export-audit-logs-popover-confirm');

    await expect
      .element(page.getByTestId('export-audit-logs-popover'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('export-date-range-picker'))
      .toBeVisible();
    await expect.element(confirm).toBeDisabled();

    await userEvent.click(
      page
        .getByTestId('export-date-range-picker')
        .getByRole('button', { name: 'Calendar Date range picker' })
    );
    const today = new Date().toDateString();
    await userEvent.click(
      page.getByRole('button', { name: 'Today', exact: true })
    );
    await userEvent.click(page.getByRole('button', { name: 'Apply' }));

    await expect.element(confirm).toBeEnabled();

    await userEvent.click(confirm);

    await expect.poll(() => exports.length).toBe(1);

    const startTs = Number(exports[0].searchParams.get('startTs'));
    const endTs = Number(exports[0].searchParams.get('endTs'));

    expect(new Date(startTs).toDateString()).toBe(today);
    expect(new Date(endTs).toDateString()).toBe(today);
    expect(endTs).toBeGreaterThan(startTs);
  });
});
