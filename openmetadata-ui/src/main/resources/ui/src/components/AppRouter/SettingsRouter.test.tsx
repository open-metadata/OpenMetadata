/*
 *  Copyright 2024 Collate.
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
import { act, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { ROUTES } from '../../constants/constants';
import { useLimitStore } from '../../context/LimitsProvider/useLimitsStore';
import { AuthProvider } from '../../generated/settings/settings';
import type { LimitConfig } from '../../interface/platform/limits.interface';
import connectionsRouterClassBase from '../../utils/ConnectionsRouterClassBase';
import globalSettingsClassBase from '../../utils/GlobalSettingsClassBase';
import SettingsRouter from './SettingsRouter';

jest.mock('../../pages/AddObservabilityPage/AddObservabilityPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>AddNotificationPage</div>),
}));

jest.mock('../../pages/AlertDetailsPage/AlertDetailsPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>AlertDetailsPage</div>),
}));

jest.mock('../../pages/Application/ApplicationPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>ApplicationPage</div>),
}));

jest.mock('../../pages/BotsPageV1/BotsPageV1.component', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>BotsPageV1</div>),
}));

jest.mock(
  '../../pages/Configuration/EditLoginConfiguration/EditLoginConfigurationPage',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>EditLoginConfigurationPage</div>),
  })
);

jest.mock(
  '../../pages/Configuration/LoginConfigurationDetails/LoginConfigurationPage',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>LoginConfigurationPage</div>),
  })
);

jest.mock('../../pages/CustomPropertiesPageV1/CustomPropertiesPageV1', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>CustomPropertiesPageV1</div>),
}));

jest.mock(
  '../../pages/EditEmailConfigPage/EditEmailConfigPage.component',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>EditEmailConfigPage</div>),
  })
);

jest.mock(
  '../../pages/EmailConfigSettingsPage/EmailConfigSettingsPage.component',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>EmailConfigSettingsPage</div>),
  })
);

jest.mock(
  '../../pages/GlobalSettingPage/GlobalSettingCategory/GlobalSettingCategoryPage',
  () => {
    // Surfaces the route param because the real page resolves all of its content from it. A mock
    // that ignores params renders the same for a working route and for one that dropped
    // `:settingCategory` — which is exactly how a blank settings page slipped through.
    const { useParams } = jest.requireActual('react-router-dom');

    // Named, uppercase, so react-hooks/rules-of-hooks recognises it as a component rather than a
    // bare arrow calling a hook.
    const GlobalSettingCategoryPageMock = () => (
      <div>GlobalSettingCategoryPage:{useParams().settingCategory}</div>
    );

    return {
      __esModule: true,
      default: GlobalSettingCategoryPageMock,
    };
  }
);

jest.mock('../../pages/GlobalSettingPage/GlobalSettingPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>GlobalSettingPage</div>),
}));

jest.mock(
  '../../pages/platform/settings/SystemAnnouncementsPage/SystemAnnouncementsPage',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>SystemAnnouncementsPage</div>),
  })
);

jest.mock(
  '../../pages/platform/settings/SystemAnnouncementFormPage/SystemAnnouncementFormPage',
  () => ({
    __esModule: true,
    default: jest
      .fn()
      .mockImplementation(({ mode }: { mode: string }) => (
        <div>{`SystemAnnouncementFormPage:${mode}`}</div>
      )),
  })
);

jest.mock('../../pages/NotificationListPage/NotificationListPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>NotificationListPage</div>),
}));

jest.mock('../../pages/Persona/PersonaDetailsPage/PersonaDetailsPage', () => ({
  __esModule: true,
  PersonaDetailsPage: jest.fn().mockReturnValue(<div>PersonaDetailsPage</div>),
}));

jest.mock('../../pages/Persona/PersonaListPage/PersonaPage', () => ({
  __esModule: true,
  PersonaPage: jest.fn().mockReturnValue(<div>PersonaPage</div>),
}));

jest.mock('../../pages/PoliciesPage/AddPolicyPage/AddPolicyPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>AddPolicyPage</div>),
}));

jest.mock('../../pages/PoliciesPage/PoliciesDetailPage/AddRulePage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>AddRulePage</div>),
}));

jest.mock('../../pages/PoliciesPage/PoliciesDetailPage/EditRulePage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>EditRulePage</div>),
}));

jest.mock(
  '../../pages/PoliciesPage/PoliciesDetailPage/PoliciesDetailPage',
  () => ({
    __esModule: true,
    default: jest.fn().mockReturnValue(<div>PoliciesDetailPage</div>),
  })
);

jest.mock('../../pages/PoliciesPage/PoliciesListPage/PoliciesListPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>PoliciesListPage</div>),
}));

jest.mock('../../pages/RolesPage/AddRolePage/AddRolePage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>AddRolePage</div>),
}));

jest.mock('../../pages/RolesPage/RolesDetailPage/RolesDetailPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>RolesDetailPage</div>),
}));

jest.mock('../../pages/RolesPage/RolesListPage/RolesListPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>RolesListPage</div>),
}));

jest.mock('../../pages/ServicesPage/ServicesPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>ServicesPage</div>),
}));

jest.mock('../../pages/TeamsPage/ImportTeamsPage/ImportTeamsPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>ImportTeamsPage</div>),
}));

jest.mock('../../pages/TeamsPage/TeamsPage', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>TeamsPage</div>),
}));

jest.mock('../../pages/UserListPage/UserListPageV1', () => ({
  __esModule: true,
  default: jest.fn().mockReturnValue(<div>UserListPageV1</div>),
}));

jest.mock('../../utils/PermissionsUtils', () => ({
  checkPermission: jest.fn().mockReturnValue(true),
  userPermissions: {
    hasViewPermissions: jest.fn(() => true),
  },
}));

jest.mock('./AdminProtectedRoute', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(({ children }) => children),
}));

let mockAuthProvider: AuthProvider = AuthProvider.Basic;

jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn((selector) =>
    selector({ authConfig: { provider: mockAuthProvider } })
  ),
}));

describe('SettingsRouter', () => {
  beforeEach(() => {
    mockAuthProvider = AuthProvider.Basic;
  });

  // SettingsRouter declares its routes relative to ROUTES.SETTINGS (the `/settings` prefix is
  // stripped off each path), so it only resolves them when mounted under a parent route that
  // consumes that prefix — rendering it bare at `/settings/...` matches nothing.
  const renderAtSettingsPath = (entry: string) =>
    render(
      <MemoryRouter initialEntries={[entry]}>
        <Routes>
          <Route element={<SettingsRouter />} path="/settings/*" />
        </Routes>
      </MemoryRouter>
    );

  it('should render GlobalSettingPage component for exact settings route', async () => {
    renderAtSettingsPath('/settings');

    expect(await screen.findByText('GlobalSettingPage')).toBeInTheDocument();
  });

  it('should render AddRolePage component for add role route', async () => {
    renderAtSettingsPath(ROUTES.ADD_ROLE);

    expect(await screen.findByText('AddRolePage')).toBeInTheDocument();
  });

  it('should render RolesDetailPage component for roles details route', async () => {
    renderAtSettingsPath('/settings/access/roles/testRole');

    expect(await screen.findByText('RolesDetailPage')).toBeInTheDocument();
  });

  it('should render RolesListPage component for roles list route', async () => {
    renderAtSettingsPath('/settings/access/roles');

    expect(await screen.findByText('RolesListPage')).toBeInTheDocument();
  });

  it('should render AddPolicyPage component for add policy route', async () => {
    renderAtSettingsPath(ROUTES.ADD_POLICY);

    expect(await screen.findByText('AddPolicyPage')).toBeInTheDocument();
  });

  it('should render AddRulePage component for add rule route', async () => {
    renderAtSettingsPath(ROUTES.ADD_POLICY_RULE);

    expect(await screen.findByText('AddRulePage')).toBeInTheDocument();
  });

  it('should render EditRulePage component for edit rule route', async () => {
    renderAtSettingsPath(ROUTES.EDIT_POLICY_RULE);

    expect(await screen.findByText('EditRulePage')).toBeInTheDocument();
  });

  it('should render PoliciesDetailPage component for policies details route', async () => {
    renderAtSettingsPath('/settings/access/policies/testPolicy');

    expect(await screen.findByText('PoliciesDetailPage')).toBeInTheDocument();
  });

  it('should render PoliciesListPage component for policies list route', async () => {
    renderAtSettingsPath('/settings/access/policies');

    expect(await screen.findByText('PoliciesListPage')).toBeInTheDocument();
  });

  it('should render UserListPageV1 component for user list route', async () => {
    renderAtSettingsPath('/settings/members/users');

    expect(await screen.findByText('UserListPageV1')).toBeInTheDocument();
  });

  it('should render ServicesPage component for services route', async () => {
    renderAtSettingsPath('/settings/services/databases');

    expect(await screen.findByText('ServicesPage')).toBeInTheDocument();
  });

  it('should render TeamsPage component for teams route', async () => {
    renderAtSettingsPath('/settings/members/teams/Organization');

    expect(await screen.findByText('TeamsPage')).toBeInTheDocument();
  });

  it('should render ImportTeamsPage component for import teams route', async () => {
    renderAtSettingsPath(
      '/settings/members/teams/Organization/import?type=teams'
    );

    expect(await screen.findByText('ImportTeamsPage')).toBeInTheDocument();
  });

  it('should render CustomPropertiesPageV1 component for custom properties route', async () => {
    renderAtSettingsPath('/settings/customProperties/table');

    expect(
      await screen.findByText('CustomPropertiesPageV1')
    ).toBeInTheDocument();
  });

  it('should render EmailConfigSettingsPage component for email config settings route', async () => {
    renderAtSettingsPath('/settings/preferences/email');

    expect(
      await screen.findByText('EmailConfigSettingsPage')
    ).toBeInTheDocument();
  });

  it('should render EditEmailConfigPage component for edit email config route', async () => {
    renderAtSettingsPath(ROUTES.SETTINGS_EDIT_EMAIL_CONFIG);

    expect(await screen.findByText('EditEmailConfigPage')).toBeInTheDocument();
  });

  it('should render LoginConfigurationPage component for login configuration details route', async () => {
    renderAtSettingsPath('/settings/preferences/loginConfiguration');

    expect(
      await screen.findByText('LoginConfigurationPage')
    ).toBeInTheDocument();
  });

  it('should render EditLoginConfigurationPage component for edit login configuration route', async () => {
    renderAtSettingsPath(ROUTES.SETTINGS_EDIT_CUSTOM_LOGIN_CONFIG);

    expect(
      await screen.findByText('EditLoginConfigurationPage')
    ).toBeInTheDocument();
  });

  it('should render LoginConfigurationPage component for LDAP, which the server also gates on', async () => {
    mockAuthProvider = AuthProvider.LDAP;

    renderAtSettingsPath('/settings/preferences/loginConfiguration');

    expect(
      await screen.findByText('LoginConfigurationPage')
    ).toBeInTheDocument();
  });

  it('should render NotificationListPage component for notification list route', async () => {
    renderAtSettingsPath(ROUTES.NOTIFICATION_ALERT_LIST);

    expect(await screen.findByText('NotificationListPage')).toBeInTheDocument();
  });

  it('should render AddNotificationPage component for add notification route', async () => {
    renderAtSettingsPath(ROUTES.EDIT_NOTIFICATION_ALERTS);

    expect(await screen.findByText('AddNotificationPage')).toBeInTheDocument();
  });

  it('should render the system announcements list for its settings route', async () => {
    renderAtSettingsPath(ROUTES.SETTINGS_ANNOUNCEMENTS);

    expect(
      await screen.findByText('SystemAnnouncementsPage')
    ).toBeInTheDocument();
  });

  it.each([
    [ROUTES.SETTINGS_ANNOUNCEMENT_ADD, 'create'],
    [ROUTES.SETTINGS_ANNOUNCEMENT_EDIT.replace(':id', 'a1'), 'edit'],
    [ROUTES.SETTINGS_ANNOUNCEMENT_DUPLICATE.replace(':id', 'a1'), 'duplicate'],
  ])(
    'should open the announcement form at %s in %s mode',
    async (path, mode) => {
      renderAtSettingsPath(path);

      expect(
        await screen.findByText(`SystemAnnouncementFormPage:${mode}`)
      ).toBeInTheDocument();
    }
  );

  it('should render PersonaPage component for persona list route', async () => {
    renderAtSettingsPath('/settings/persona');

    expect(await screen.findByText('PersonaPage')).toBeInTheDocument();
  });

  it('should render PersonaDetailsPage component for persona details route', async () => {
    renderAtSettingsPath('/settings/persona/testPersona');

    expect(await screen.findByText('PersonaDetailsPage')).toBeInTheDocument();
  });

  it('should render BotsPageV1 component for bots route', async () => {
    renderAtSettingsPath('/settings/bots');

    expect(await screen.findByText('BotsPageV1')).toBeInTheDocument();
  });

  it('should render ApplicationPage component for application route', async () => {
    renderAtSettingsPath('/settings/apps');

    expect(await screen.findByText('ApplicationPage')).toBeInTheDocument();
  });

  it('should render AlertDetailsPage component for alert details route', async () => {
    renderAtSettingsPath(ROUTES.NOTIFICATION_ALERT_DETAILS_WITH_TAB);

    expect(await screen.findByText('AlertDetailsPage')).toBeInTheDocument();
  });
});

// Mounts a sibling `/404` route so a guard's redirect lands somewhere assertable, rather than
// being inferred from the guarded page merely being absent.
const renderAt = (entry: string) =>
  render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route element={<SettingsRouter />} path="/settings/*" />
        <Route element={<div>NotFound</div>} path="/404" />
      </Routes>
    </MemoryRouter>
  );

// Kept as a separate suite because it additionally spies on connectionsRouterClassBase to
// exercise the services route guard end to end.
describe('SettingsRouter services routes', () => {
  afterEach(() => {
    jest.restoreAllMocks();
  });

  // Both paths, because they are matched by different routes: `services/:tab` by the explicit
  // services route and bare `services` by the generic `/settings/:settingCategory` one. An earlier
  // fix guarded only the first, so `/settings/services` still rendered the listing.
  it.each(['/settings/services/databases', '/settings/services'])(
    'treats %s as not found when an app mode has replaced the listing',
    async (entry) => {
      jest
        .spyOn(connectionsRouterClassBase, 'isServicesSettingsRouteDisabled')
        .mockReturnValue(true);

      renderAt(entry);

      expect(await screen.findByText('NotFound')).toBeInTheDocument();
      expect(screen.queryByText('ServicesPage')).not.toBeInTheDocument();
    }
  );

  it('still renders /settings/services/databases by default', async () => {
    jest
      .spyOn(connectionsRouterClassBase, 'isServicesSettingsRouteDisabled')
      .mockReturnValue(false);

    renderAt('/settings/services/databases');

    expect(await screen.findByText('ServicesPage')).toBeInTheDocument();
    expect(screen.queryByText('NotFound')).not.toBeInTheDocument();
  });

  // The guard must not cost the route its `:settingCategory` param — the category page has nothing
  // to render without it, which looked like a blank settings page rather than a routing mistake.
  it('still renders /settings/services with its category param intact', async () => {
    jest
      .spyOn(connectionsRouterClassBase, 'isServicesSettingsRouteDisabled')
      .mockReturnValue(false);

    renderAt('/settings/services');

    expect(
      await screen.findByText('GlobalSettingCategoryPage:services')
    ).toBeInTheDocument();
    expect(screen.queryByText('NotFound')).not.toBeInTheDocument();
  });

  // Regression: this was gated on isEmbeddedMode(), which is also true while Classic is merely
  // showing an embedded experience. Classic's own Settings > Services 404'd from then on.
  it('keeps the services page while an embedded experience is only being displayed', async () => {
    jest
      .spyOn(connectionsRouterClassBase, 'isEmbeddedMode')
      .mockReturnValue(true);
    jest
      .spyOn(connectionsRouterClassBase, 'isServicesSettingsRouteDisabled')
      .mockReturnValue(false);

    renderAt('/settings/services/databases');

    expect(await screen.findByText('ServicesPage')).toBeInTheDocument();
    expect(screen.queryByText('NotFound')).not.toBeInTheDocument();
  });
});

// The login configuration (failed-attempt lockout, access block time, JWT expiry) is enforced by
// OpenMetadata's own login flow. Under an external IdP those settings are inert, so the pages are
// 404'd rather than left to display placeholders and save values that never take effect.
describe('SettingsRouter login configuration routes', () => {
  // mockAuthProvider is module-scoped and every case here depends on its value, so reset it
  // rather than let a case inherit whatever the previous one left behind.
  beforeEach(() => {
    mockAuthProvider = AuthProvider.Basic;
  });

  it.each([
    [
      'details',
      '/settings/preferences/loginConfiguration',
      'LoginConfigurationPage',
    ],
    [
      'edit',
      ROUTES.SETTINGS_EDIT_CUSTOM_LOGIN_CONFIG,
      'EditLoginConfigurationPage',
    ],
  ])(
    'treats the login configuration %s route as not found under an external SSO provider',
    async (_, entry, pageText) => {
      mockAuthProvider = AuthProvider.Google;

      renderAt(entry);

      expect(await screen.findByText('NotFound')).toBeInTheDocument();
      expect(screen.queryByText(pageText)).not.toBeInTheDocument();
    }
  );

  // `openmetadata` is a second name for the same native-password authenticator as `basic`, so the
  // server enforces the login configuration for it and the route must stay reachable.
  it.each([AuthProvider.Basic, AuthProvider.Openmetadata, AuthProvider.LDAP])(
    'still renders the login configuration page under %s',
    async (provider) => {
      mockAuthProvider = provider;

      renderAt('/settings/preferences/loginConfiguration');

      expect(
        await screen.findByText('LoginConfigurationPage')
      ).toBeInTheDocument();
      expect(screen.queryByText('NotFound')).not.toBeInTheDocument();
    }
  );
});

// SaaS SMTP is managed centrally; an admin editing it there breaks email delivery.
describe('SettingsRouter email routes', () => {
  afterEach(() => {
    jest.restoreAllMocks();
    useLimitStore.setState({ config: null });
  });

  it.each([
    ['details', '/settings/preferences/email', 'EmailConfigSettingsPage'],
    ['edit', ROUTES.SETTINGS_EDIT_EMAIL_CONFIG, 'EditEmailConfigPage'],
  ])(
    'treats the email %s route as not found when email settings are hidden',
    async (_, entry, pageText) => {
      jest
        .spyOn(globalSettingsClassBase, 'isEmailSettingsHidden')
        .mockReturnValue(true);

      renderAt(entry);

      expect(await screen.findByText('NotFound')).toBeInTheDocument();
      expect(screen.queryByText(pageText)).not.toBeInTheDocument();
    }
  );

  // Collate decides from the limits config, which loads after the routes first render.
  it('re-checks the guard once the limits config loads', async () => {
    jest
      .spyOn(globalSettingsClassBase, 'isEmailSettingsHidden')
      .mockImplementation(() => Boolean(useLimitStore.getState().config));

    renderAt('/settings/preferences/email');

    expect(
      await screen.findByText('EmailConfigSettingsPage')
    ).toBeInTheDocument();

    act(() => {
      useLimitStore.getState().setConfig({ enable: true } as LimitConfig);
    });

    expect(await screen.findByText('NotFound')).toBeInTheDocument();
    expect(
      screen.queryByText('EmailConfigSettingsPage')
    ).not.toBeInTheDocument();
  });
});

describe('SettingsRouter unknown routes', () => {
  // Bots live at /bots/<name>, so /settings/bots/<name> matches no settings
  // route and used to render an empty page.
  it('treats an unknown settings path as not found', async () => {
    renderAt('/settings/bots/ingestion-bot');

    expect(await screen.findByText('NotFound')).toBeInTheDocument();
    expect(screen.queryByText('BotsPageV1')).not.toBeInTheDocument();
  });
});
