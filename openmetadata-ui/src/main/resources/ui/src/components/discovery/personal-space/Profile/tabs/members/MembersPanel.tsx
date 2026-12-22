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

import { Box } from '@openmetadata/ui-core-components';
import { Lock01 } from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import React, { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { usePermissionProvider } from '../../../../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../../../../context/PermissionProvider/PermissionProvider.interface';
import { Operation } from '../../../../../../generated/entity/policies/policy';
import { useAuth } from '../../../../../../hooks/authHooks';
import { useSettingsHash } from '../../../../../../hooks/useSettingsHash';
import { EXTENSION_POINTS } from '../../../../../../utils/extensionPoints';
import type {
  MembersSectionContribution,
  TabContribution,
} from '../../../../../../utils/ExtensionPointTypes';
import { checkPermission } from '../../../../../../utils/PermissionsUtils';
import {
  settingsHashOptions,
  SettingsNavigateOptions,
} from '../../../../../../utils/SettingsHistory.utils';
import PermissionPlaceholder from '../../../../../common/EmptyPlaceholder/PermissionPlaceholder';
import { EntityExportModalProvider } from '../../../../../Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { useApplicationsProvider } from '../../../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import type { ProfileHeaderOverride } from '../../profileNavConfig';
import type { MembersPanelProps, MembersView } from './Members.types';
import {
  buildMembersHeaderMaps,
  getMembersAccess,
  isMembersViewAllowed,
  isTeamsOrDetailView,
  makeBreadcrumbAction,
} from './Members.utils';
import MembersAddTeamForm from './MembersAddTeamForm';
import MembersCreateUserForm from './MembersCreateUserForm';
import MembersImportForm from './MembersImportForm';
import MembersLanding from './MembersLanding';
import MembersOnlineUsersPanel from './MembersOnlineUsersPanel';
import { hashSubPathToView, viewToSubPath } from './membersRoute.utils';
import MembersTeamDetail from './MembersTeamDetail';
import MembersUserDetail from './MembersUserDetail';
import MembersUsersPanel from './MembersUsersPanel';

const TEAM_DETAIL = 'team-detail' as const;
const TEAMS_ADD = 'teams-add' as const;
const TEAMS_IMPORT = 'teams-import' as const;
const USER_CREATE = 'user-create' as const;
const SECTION = 'section' as const;
const USER_DETAIL = 'user-detail' as const;
const TEAM_TAB_SUBPAGE = 'team-tab-subpage' as const;

const MembersPanel: FC<MembersPanelProps> = ({ onHeaderChange }) => {
  const { t } = useTranslation();
  const { state: hashState, setHash } = useSettingsHash();
  const { permissions } = usePermissionProvider();
  const { isAdminUser } = useAuth();
  const { getContributions } = useApplicationsProvider();

  // Create permissions gate the form views directly, since those views are
  // reachable by deep-linking the hash even when the create button is hidden.
  // Admins bypass the resource check (user/team creation is admin-gated).
  const canCreateTeam = useMemo(
    () =>
      isAdminUser ||
      (!isEmpty(permissions) &&
        checkPermission(Operation.Create, ResourceEntity.TEAM, permissions)),
    [isAdminUser, permissions]
  );
  const canCreateUser = useMemo(
    () =>
      isAdminUser ||
      (!isEmpty(permissions) &&
        checkPermission(Operation.Create, ResourceEntity.USER, permissions)),
    [isAdminUser, permissions]
  );

  // Hash-synced navigation (same pattern as NotificationPanel / AccessControlPanel):
  // the view is derived from the hash sub-path and every navigation writes the hash,
  // so deep links, browser back, and shareable URLs all work.
  const view = useMemo<MembersView>(
    () => hashSubPathToView(hashState.subPath),
    [hashState.subPath]
  );

  const onNavigate = useCallback(
    (nextView: MembersView, options?: SettingsNavigateOptions) => {
      setHash(
        'members',
        viewToSubPath(nextView),
        undefined,
        settingsHashOptions(view, nextView, options)
      );
    },
    [setHash, view]
  );

  // The contribution backing the active `section` view, if any. A hash naming an
  // unknown key (stale deep link, app uninstalled) resolves to undefined and
  // falls through to the landing view rather than rendering a blank panel.
  const activeSection = useMemo(() => {
    if (view.type !== SECTION) {
      return undefined;
    }

    return getContributions<MembersSectionContribution>(
      EXTENSION_POINTS.MEMBERS_LANDING_SECTIONS
    ).find((contribution) => contribution.key === view.key);
  }, [view, getContributions]);

  // A form view reached without the matching create permission (e.g. via a deep
  // link) renders the lock placeholder instead of the form.
  const isDeniedFormView = useMemo(() => {
    if (view.type === TEAMS_ADD) {
      return !canCreateTeam;
    }
    if (view.type === TEAMS_IMPORT) {
      return !(view.importType === 'users' ? canCreateUser : canCreateTeam);
    }
    if (view.type === USER_CREATE) {
      return view.isAdmin ? !isAdminUser : !canCreateUser;
    }

    return false;
  }, [view, canCreateTeam, canCreateUser, isAdminUser]);

  // Stable no-op for the Organization view (its name isn't editable) so the
  // team-detail's fetch effect, which depends on onRename, can't re-fire.
  const noopRename = useCallback(() => undefined, []);

  const [panelHeaderActions, setPanelHeaderActions] =
    useState<React.ReactNode>(undefined);
  const [detailHeaderTitleInput, setDetailHeaderTitleInput] =
    useState<React.ReactNode>(undefined);
  const [detailHeaderTitleSuffix, setDetailHeaderTitleSuffix] =
    useState<React.ReactNode>(undefined);
  // The team-detail view's sub-path only carries the FQN; MembersTeamDetail
  // reports the fetched team's display name back here so the header/breadcrumb
  // show it (and update live on rename) instead of the raw FQN.
  const [resolvedName, setResolvedName] = useState('');
  // Header slots owned by the user-detail view (avatar, name, tabs, kebab…),
  // merged over the members header while that view is active.
  const [userDetailHeader, setUserDetailHeader] =
    useState<Partial<ProfileHeaderOverride>>();

  // One header setter for the children: a partial patch merged into the three
  // slots (only the keys present are touched, so a panel that owns just `actions`
  // can't clobber the title slots).
  const setPanelHeader = useCallback(
    (patch: {
      actions?: React.ReactNode;
      titleInput?: React.ReactNode;
      titleSuffix?: React.ReactNode;
    }) => {
      if ('actions' in patch) {
        setPanelHeaderActions(patch.actions);
      }
      if ('titleInput' in patch) {
        setDetailHeaderTitleInput(patch.titleInput);
      }
      if ('titleSuffix' in patch) {
        setDetailHeaderTitleSuffix(patch.titleSuffix);
      }
    },
    []
  );

  // A team tab's sub-page may name itself and add header actions; the team
  // header keeps its own trail. The override is tagged with the sub-page that
  // set it so a later sub-page that sets nothing never shows a stale title.
  const subPageKey =
    view.type === TEAM_TAB_SUBPAGE
      ? `${view.fqn}/${view.key}/${view.subPath ?? ''}`
      : '';
  const [tabSubPageHeader, setTabSubPageHeader] = useState<{
    owner: string;
    title?: string;
    description?: string;
    actions?: React.ReactNode;
  } | null>(null);
  const handleTabSubPageHeader = useCallback(
    (override: ProfileHeaderOverride | null) =>
      setTabSubPageHeader(
        override
          ? {
              owner: subPageKey,
              title: override.title,
              description: override.description,
              actions: override.actions,
            }
          : null
      ),
    [subPageKey]
  );
  const activeSubPageHeader =
    subPageKey && tabSubPageHeader?.owner === subPageKey
      ? tabSubPageHeader
      : null;

  // Identifies the detail team so switching between two teams also resets the
  // header slots.
  const teamFqn = view.type === TEAM_DETAIL ? view.fqn : undefined;

  useEffect(() => {
    // Header actions are owned by each child panel (set + unmount-cleanup), so
    // the parent must NOT clear them here: React runs child effects before the
    // parent's, so clearing would clobber a button the child just set in the
    // same commit (the add-user button vanishing when isAdmin is already loaded).
    setDetailHeaderTitleInput(undefined);
    setDetailHeaderTitleSuffix(undefined);
    setResolvedName('');
  }, [view.type, teamFqn]);

  useEffect(() => {
    if (!onHeaderChange) {
      return;
    }

    const { crumbsByType, titleByType, iconByType, descByType } =
      buildMembersHeaderMaps(
        view,
        t,
        resolvedName,
        activeSection && {
          title: t(activeSection.titleKey),
          description: activeSection.descriptionKey
            ? t(activeSection.descriptionKey)
            : undefined,
          icon: activeSection.icon,
        },
        activeSubPageHeader
      );
    const pick = (node: React.ReactNode) =>
      isTeamsOrDetailView(view) ? node : undefined;

    onHeaderChange({
      breadcrumbs: crumbsByType[view.type],
      title: titleByType[view.type],
      description: descByType[view.type],
      icon: iconByType[view.type],
      onBreadcrumbAction: makeBreadcrumbAction(onNavigate, view),
      actions: activeSubPageHeader?.actions ?? panelHeaderActions,
      titleInput: pick(detailHeaderTitleInput),
      titleSuffix: pick(detailHeaderTitleSuffix),
      ...(view.type === USER_DETAIL ? userDetailHeader : undefined),
    });
  }, [
    view,
    onHeaderChange,
    onNavigate,
    t,
    panelHeaderActions,
    detailHeaderTitleInput,
    detailHeaderTitleSuffix,
    resolvedName,
    activeSection,
    userDetailHeader,
    activeSubPageHeader,
  ]);

  const permissionPlaceholder = (
    <Box
      className="tw:relative tw:h-full"
      data-testid="permission-error-placeholder">
      <PermissionPlaceholder
        description={t('message.no-permission-for-action')}
        icon={<Lock01 />}
        title={t('label.no-access')}
      />
    </Box>
  );

  // The two team forms share a "go back to where you came from" ternary; split
  // out of renderView so those branches don't count against its budget.
  const renderTeamForm = () => {
    if (view.type === TEAMS_ADD) {
      const parentFqn = view.parentFqn;
      const back = () =>
        parentFqn
          ? onNavigate({ type: TEAM_DETAIL, fqn: parentFqn, name: parentFqn })
          : onNavigate({ type: 'teams' });

      return (
        <MembersAddTeamForm
          parentTeamFqn={parentFqn}
          onCancel={back}
          onSave={back}
        />
      );
    }

    if (view.type !== TEAMS_IMPORT) {
      return null;
    }

    const { fqn, importType } = view;
    const back = () =>
      fqn === 'Organization'
        ? onNavigate({ type: 'teams' })
        : onNavigate({ type: TEAM_DETAIL, fqn, name: fqn });

    return (
      <MembersImportForm fqn={fqn} importType={importType} onClose={back} />
    );
  };

  // A contributed team tab's own sub-page, rendered where the team detail would
  // be so it replaces the team chrome rather than nesting inside that tab — the
  // same shape the team forms above use. The tab resolves its own route from
  // `subPath`, and `onNavigate(undefined)` returns to the team.
  const renderTeamTabSubPage = () => {
    if (view.type !== TEAM_TAB_SUBPAGE) {
      return null;
    }

    const { fqn, teamId, key, subPath } = view;
    // Match MembersTeamDetail's own filter: a tab whose `condition` is false,
    // or that is hidden, is not offered there, so a deep link must not open its
    // sub-page either.
    const tab = getContributions<TabContribution>(
      EXTENSION_POINTS.TEAM_DETAILS_TABS
    ).find((contribution) => {
      const isVisible = contribution.condition
        ? contribution.condition({ teamId })
        : !contribution.isHidden;

      return contribution.key === key && isVisible;
    });

    // A key that is unknown, hidden, or whose condition is now false (a stale
    // link, or a plugin that is no longer registered) has no component to
    // render, so fall back to the team it belongs to.
    if (!tab) {
      return (
        <MembersTeamDetail
          fqn={fqn}
          key={fqn}
          onNavigate={onNavigate}
          onRename={setResolvedName}
          onSetHeader={setPanelHeader}
        />
      );
    }

    const TabComponent = tab.component;

    return (
      // `flex-1`/`min-h-0`, not the section wrapper's auto height: the tab owns
      // a full page here, so a sticky footer inside it needs a bounded height
      // to pin against. Padding matches the profile panel's content body, so a
      // page written for one host lays out the same in the other.
      <Box className="tw:min-h-0 tw:flex-1 tw:px-8 tw:pb-8" direction="col">
        <TabComponent
          subPath={subPath}
          teamId={teamId}
          onHeaderChange={handleTabSubPageHeader}
          onNavigate={(next?: string) =>
            onNavigate(
              next
                ? { type: TEAM_TAB_SUBPAGE, fqn, teamId, key, subPath: next }
                : { type: TEAM_DETAIL, fqn, name: fqn }
            )
          }
        />
      </Box>
    );
  };

  // Split out of renderView so its branches don't count against that function's
  // complexity budget.
  const renderSection = () => {
    if (view.type !== SECTION || !activeSection) {
      return <MembersLanding onNavigate={onNavigate} />;
    }

    const { component: SectionComponent, key } = activeSection;

    // Gutters match the other Members views (MembersLanding, team detail), so a
    // contributed section doesn't have to re-derive the panel's padding.
    return (
      <div className="tw:px-8 tw:pb-8">
        <SectionComponent
          subPath={view.subPath}
          onClose={() => onNavigate({ type: 'landing' })}
          onNavigate={(subPath) => onNavigate({ type: SECTION, key, subPath })}
          onSetHeaderActions={(actions) => setPanelHeaderActions(actions)}
        />
      </div>
    );
  };

  // The tail of the view chain, split out so neither half exceeds the
  // complexity budget. A dispatch map would collapse the branching, but it
  // defines its renderers during render, which react/no-unstable-nested-
  // components rejects.
  const renderSecondaryView = () => {
    if (view.type === USER_DETAIL) {
      return (
        <MembersUserDetail
          key={view.name}
          view={view}
          onNavigate={onNavigate}
          onSetHeader={setUserDetailHeader}
        />
      );
    }

    if (view.type === USER_CREATE) {
      return (
        <MembersCreateUserForm isAdmin={view.isAdmin} onNavigate={onNavigate} />
      );
    }

    if (view.type === 'online-users') {
      return <MembersOnlineUsersPanel onNavigate={onNavigate} />;
    }

    if (view.type === SECTION) {
      return renderSection();
    }

    return null;
  };

  const renderView = () => {
    if (view.type === 'landing') {
      return <MembersLanding onNavigate={onNavigate} />;
    }

    if (view.type === 'teams') {
      return (
        <MembersTeamDetail
          fqn="Organization"
          key="Organization"
          onNavigate={onNavigate}
          onRename={noopRename}
          onSetHeader={setPanelHeader}
        />
      );
    }

    if (view.type === TEAM_DETAIL) {
      return (
        <MembersTeamDetail
          fqn={view.fqn}
          key={view.fqn}
          onNavigate={onNavigate}
          onRename={setResolvedName}
          onSetHeader={setPanelHeader}
        />
      );
    }

    if (view.type === TEAMS_ADD || view.type === TEAMS_IMPORT) {
      return renderTeamForm();
    }

    if (view.type === TEAM_TAB_SUBPAGE) {
      return renderTeamTabSubPage();
    }

    if (view.type === 'users' || view.type === 'admins') {
      // Keyed so switching Users <-> Admins remounts the panel: both render the
      // same component type, and its fetch effects don't depend on isAdmin, so
      // without a key React would keep the instance and show the stale list.
      return (
        <MembersUsersPanel
          isAdmin={view.type === 'admins'}
          key={view.type}
          onNavigate={onNavigate}
          onSetHeader={setPanelHeader}
        />
      );
    }

    return renderSecondaryView();
  };

  // A deep link to a view the landing would not offer this viewer.
  const isDeniedView = !isMembersViewAllowed(
    view,
    getMembersAccess(permissions, Boolean(isAdminUser))
  );
  const content =
    isDeniedFormView || isDeniedView ? permissionPlaceholder : renderView();

  return (
    <EntityExportModalProvider>
      {/* `flex flex-col` so a child sizing itself with `flex-1` (the team views)
          gets a bounded height to scroll within. */}
      <div className="tw:flex tw:flex-col tw:flex-1 tw:min-h-0 tw:overflow-y-auto">
        {content}
      </div>
    </EntityExportModalProvider>
  );
};

export default MembersPanel;
