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

import type { BreadcrumbItemType } from '@openmetadata/ui-core-components';
import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import {
  AuditLogs as AuditLogsIcon,
  Lock01,
  PermissionDebugger as AccessControlIcon,
  Policy as PoliciesIcon,
  Role as RolesIcon,
} from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import type { Key } from 'react';
import React, { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useApplicationsProvider } from '../../../../../../context/ApplicationsProvider/ApplicationsContext';
import { usePermissionProvider } from '../../../../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../../../../enums/permissions.enum';
import { Operation } from '../../../../../../generated/entity/policies/policy';
import { useAuth } from '../../../../../../hooks/authHooks';
import { useIsAiMode } from '../../../../../../hooks/useAppMode';
import { useSettingsHash } from '../../../../../../hooks/useSettingsHash';
import { EXTENSION_POINTS } from '../../../../../../utils/extensionPoints';
import type {
  AccessControlActionContribution,
  AccessControlExtensionContext,
  AccessControlLandingSectionContribution,
  AccessControlServiceAgentTypeContribution,
  AccessControlViewContribution,
} from '../../../../../../utils/ExtensionPointTypes';
import { checkPermission } from '../../../../../../utils/PermissionsUtils';
import {
  settingsHashOptions,
  SettingsNavigateOptions,
} from '../../../../../../utils/SettingsHistory.utils';
import PermissionPlaceholder from '../../../../../common/EmptyPlaceholder/PermissionPlaceholder';
import Loader from '../../../../../common/Loader/Loader';
import type { ProfileHeaderOverride } from '../../profileNavConfig';
import type { AccessControlView } from './AccessControl.types';
import {
  getDetailHeaderNames,
  hashSubPathToView,
  isAccessControlViewAllowed,
  viewToSubPath,
} from './AccessControl.utils';
import AccessControlAddPolicyForm from './AccessControlAddPolicyForm';
import AccessControlAddRoleForm from './AccessControlAddRoleForm';
import AccessControlAuditLogsPanel from './AccessControlAuditLogsPanel';
import { AccessControlDebuggerActions } from './AccessControlDebuggerActions';
import AccessControlDebuggerPanel from './AccessControlDebuggerPanel';
import {
  AccessControlExtensionsContext,
  AccessSequence,
  AccessSequenceContext,
} from './AccessControlExtensions.context';
import AccessControlLanding from './AccessControlLanding';
import AccessControlPoliciesPanel from './AccessControlPoliciesPanel';
import AccessControlPolicyDetail from './AccessControlPolicyDetail';
import AccessControlRoleDetail from './AccessControlRoleDetail';
import AccessControlRolesPanel from './AccessControlRolesPanel';

export type { AccessControlView };

const HASH_TAB = 'access-control';
const ROLES_DETAIL = 'roles-detail' as const;
const POLICIES_DETAIL = 'policies-detail' as const;
const POLICIES_ADD = 'policies-add' as const;
const POLICIES_RULE = 'policies-rule' as const;
const POLICY_DETAIL_CRUMB = 'policy-detail';

// Views whose page needs nothing but navigation.
const SIMPLE_VIEWS: Partial<
  Record<
    AccessControlView['type'],
    FC<{ onNavigate: (view: AccessControlView) => void }>
  >
> = {
  landing: AccessControlLanding,
  roles: AccessControlRolesPanel,
  'roles-add': AccessControlAddRoleForm,
  policies: AccessControlPoliciesPanel,
  [POLICIES_ADD]: AccessControlAddPolicyForm,
};

function DetailNavigation({
  view,
  sequence,
  onNavigate,
}: {
  view: AccessControlView;
  sequence?: AccessSequence;
  onNavigate: (view: AccessControlView) => void;
}) {
  const { t } = useTranslation();
  const page = view.type === POLICIES_RULE ? POLICIES_DETAIL : view.type;
  if (!sequence || sequence.kind !== page || !('fqn' in view)) {
    return null;
  }
  const { entries, kind } = sequence;
  const index = entries.findIndex((item) => item.fqn === view.fqn);
  if (index < 0) {
    return null;
  }
  const move = (offset: number) =>
    onNavigate({ type: kind, ...entries[index + offset] });

  return (
    <Box align="center" gap={2}>
      <Typography className="tw:text-tertiary" size="text-sm">
        {t('label.current-of-total', {
          current: index + 1,
          total: entries.length,
        })}
      </Typography>
      <Button
        color="secondary"
        data-testid="detail-previous"
        isDisabled={index === 0}
        size="xs"
        onPress={() => move(-1)}>
        {t('label.previous')}
      </Button>
      <Button
        color="secondary"
        data-testid="detail-next"
        isDisabled={index === entries.length - 1}
        size="xs"
        onPress={() => move(1)}>
        {t('label.next')}
      </Button>
    </Box>
  );
}
interface AccessControlPanelProps {
  onHeaderChange?: (override: ProfileHeaderOverride | null) => void;
}

const SettingsAccessControl: FC<AccessControlPanelProps> = ({
  onHeaderChange,
}) => {
  const { t } = useTranslation();
  const { permissions } = usePermissionProvider();
  const { isAdminUser } = useAuth();
  const { state: hashState, setHash } = useSettingsHash();

  const { getContributions, contributionsReady } = useApplicationsProvider();
  const views = useMemo(
    () =>
      isAdminUser && getContributions
        ? getContributions<AccessControlViewContribution>(
            EXTENSION_POINTS.ACCESS_CONTROL_VIEWS
          )
        : [],
    [getContributions, isAdminUser]
  );
  const route = useMemo(
    () => hashSubPathToView(hashState.subPath),
    [hashState.subPath]
  );
  const section =
    route.type === 'section'
      ? views.find(({ key }) => key === route.key)
      : undefined;
  const view = useMemo<AccessControlView>(
    () =>
      route.type === 'section' && isAdminUser && !section
        ? { type: 'landing' }
        : route,
    [route, isAdminUser, section]
  );
  const [launch, setLaunch] = useState<{
    key: string;
    context?: AccessControlExtensionContext;
  }>();
  useEffect(() => {
    if (!section || section.key !== launch?.key) {
      setLaunch(undefined);
    }
  }, [section, launch]);

  // ProfilePage owns the header and can remain mounted through a mode change.
  useEffect(() => () => onHeaderChange?.(null), [onHeaderChange]);

  const onNavigate = useCallback(
    (nextView: AccessControlView, options?: SettingsNavigateOptions) => {
      setHash(
        HASH_TAB,
        viewToSubPath(nextView),
        undefined,
        settingsHashOptions(view, nextView, options)
      );
    },
    [setHash, view]
  );

  const extensions = useMemo(() => {
    if (!isAdminUser || !getContributions) {
      return undefined;
    }

    return {
      sections: getContributions<AccessControlLandingSectionContribution>(
        EXTENSION_POINTS.ACCESS_CONTROL_LANDING_SECTIONS
      ),
      actions: getContributions<AccessControlActionContribution>(
        EXTENSION_POINTS.ACCESS_CONTROL_ACTIONS
      ),
      agentTypes: getContributions<AccessControlServiceAgentTypeContribution>(
        EXTENSION_POINTS.ACCESS_CONTROL_SERVICE_AGENT_TYPES
      ).filter(
        ({ key }) =>
          key === key.trim() &&
          !['', '*', 'ingestionpipeline', 'all'].includes(key.toLowerCase())
      ),
      onNavigate: (key: string, context?: AccessControlExtensionContext) => {
        if (views.some((item) => item.key === key)) {
          setLaunch({ key, context });
          onNavigate({ type: 'section', key });
        }
      },
    };
  }, [getContributions, isAdminUser, onNavigate, views]);

  const isAuditLogsView = view.type === 'audit-logs';

  // Extra actions injected by sub-panels (e.g. audit-logs export button).
  const [panelHeaderActions, setPanelHeaderActions] =
    useState<React.ReactNode>(undefined);

  // Actions and title input injected by detail panels (role/policy detail rename+delete).
  const [detailHeaderActions, setDetailHeaderActions] =
    useState<React.ReactNode>(undefined);
  const [detailHeaderTitleInput, setDetailHeaderTitleInput] =
    useState<React.ReactNode>(undefined);
  const [detailHeaderTitleSuffix, setDetailHeaderTitleSuffix] =
    useState<React.ReactNode>(undefined);
  const [roleDescriptionHost, setRoleDescriptionHost] =
    useState<HTMLDivElement | null>(null);
  const [roleTabHost, setRoleTabHost] = useState<HTMLDivElement | null>(null);
  const [sequence, setSequence] = useState<AccessSequence>();
  const [detailDescription, setDetailDescription] = useState('');
  const [resolvedDetailName, setResolvedDetailName] = useState('');

  const viewFqn =
    view.type === ROLES_DETAIL ||
    view.type === POLICIES_DETAIL ||
    view.type === POLICIES_RULE
      ? view.fqn
      : undefined;

  const headerType = view.type === POLICIES_RULE ? POLICIES_DETAIL : view.type;
  // Clear detail header state when navigating away.
  // Each panel clears its own actions when it unmounts.
  useEffect(() => {
    setDetailHeaderActions(undefined);
    setDetailHeaderTitleInput(undefined);
    setDetailHeaderTitleSuffix(undefined);
    setResolvedDetailName('');
    setDetailDescription('');
  }, [headerType, viewFqn]);

  const canAddRole = useMemo(
    () =>
      !isEmpty(permissions) &&
      checkPermission(Operation.Create, ResourceEntity.ROLE, permissions),
    [permissions]
  );

  const canAddPolicy = useMemo(
    () =>
      !isEmpty(permissions) &&
      checkPermission(Operation.Create, ResourceEntity.POLICY, permissions),
    [permissions]
  );

  const permissionsLoaded = !isEmpty(permissions);

  useEffect(() => {
    if (view.type === 'roles-add' && permissionsLoaded && !canAddRole) {
      onNavigate({ type: 'roles' });
    }
  }, [view.type, permissionsLoaded, canAddRole, onNavigate]);

  useEffect(() => {
    if (view.type === POLICIES_ADD && permissionsLoaded && !canAddPolicy) {
      onNavigate({ type: 'policies' });
    }
  }, [view.type, permissionsLoaded, canAddPolicy, onNavigate]);

  // Push header updates up to ProfilePage whenever the internal view changes.
  useEffect(() => {
    if (!onHeaderChange) {
      return;
    }

    const settingsLabel = t('label.setting-plural');
    const acLabel = t('label.access-control');
    const sectionTitle = section ? t(section.titleKey) : acLabel;
    const rolesLabel = t('label.role-plural');
    const policiesLabel = t('label.policy-plural');
    const debuggerLabel = t('label.permission-debugger');
    const auditLogsLabel = t('label.audit-log-plural');
    const addRole = t('label.add-entity', { entity: t('label.role') });
    const addPolicy = t('label.add-entity', { entity: t('label.policy') });

    const { roleName, policyName, isDetailView } = getDetailHeaderNames(
      view,
      resolvedDetailName
    );

    const settingsItem: BreadcrumbItemType = {
      id: 'settings',
      label: settingsLabel,
    };
    const acItem: BreadcrumbItemType = { id: HASH_TAB, label: acLabel };
    const rolesItem: BreadcrumbItemType = { id: 'roles', label: rolesLabel };
    const policiesItem: BreadcrumbItemType = {
      id: 'policies',
      label: policiesLabel,
    };
    const base = [settingsItem, acItem];

    const crumbsByType: Record<
      AccessControlView['type'],
      BreadcrumbItemType[]
    > = {
      section: [...base, { id: 'current', label: sectionTitle }],
      landing: [settingsItem, { id: 'current', label: acLabel }],
      roles: [...base, { id: 'current', label: rolesLabel }],
      'roles-add': [...base, rolesItem, { id: 'current', label: addRole }],
      [ROLES_DETAIL]: [...base, rolesItem, { id: 'current', label: roleName }],
      policies: [...base, { id: 'current', label: policiesLabel }],
      [POLICIES_ADD]: [
        ...base,
        policiesItem,
        { id: 'current', label: addPolicy },
      ],
      [POLICIES_DETAIL]: [
        ...base,
        policiesItem,
        { id: 'current', label: policyName },
      ],
      [POLICIES_RULE]: [
        ...base,
        policiesItem,
        { id: 'current', label: policyName },
      ],
      'permission-debugger': [...base, { id: 'current', label: debuggerLabel }],
      'audit-logs': [...base, { id: 'current', label: auditLogsLabel }],
    };

    const iconByType: Record<
      AccessControlView['type'],
      FC<{ className?: string }>
    > = {
      section: section?.icon ?? AccessControlIcon,
      landing: AccessControlIcon,
      roles: RolesIcon,
      'roles-add': RolesIcon,
      [ROLES_DETAIL]: RolesIcon,
      policies: PoliciesIcon,
      [POLICIES_ADD]: PoliciesIcon,
      [POLICIES_DETAIL]: PoliciesIcon,
      [POLICIES_RULE]: PoliciesIcon,
      'permission-debugger': AccessControlIcon,
      'audit-logs': AuditLogsIcon,
    };

    const titleByType: Record<AccessControlView['type'], string> = {
      section: sectionTitle,
      landing: acLabel,
      roles: rolesLabel,
      'roles-add': addRole,
      [ROLES_DETAIL]: roleName,
      policies: policiesLabel,
      [POLICIES_ADD]: addPolicy,
      [POLICIES_DETAIL]: policyName,
      [POLICIES_RULE]: policyName,
      'permission-debugger': debuggerLabel,
      'audit-logs': auditLogsLabel,
    };

    const descByType: Record<AccessControlView['type'], string> = {
      section: section?.descriptionKey ? t(section.descriptionKey) : '',
      landing: t('message.access-overview'),
      roles: t('label.access-roles-sub'),
      'roles-add': t('message.page-sub-header-for-roles'),
      [ROLES_DETAIL]: '',
      policies: t('label.access-policies-sub'),
      [POLICIES_ADD]: t('message.page-sub-header-for-policies'),
      [POLICIES_DETAIL]: detailDescription,
      [POLICIES_RULE]: detailDescription,
      'permission-debugger': t('label.debug-description'),
      'audit-logs': t('message.page-sub-header-for-audit-logs'),
    };

    const onBreadcrumbAction = (id: Key) => {
      if (id === HASH_TAB) {
        onNavigate({ type: 'landing' });
      } else if (id === 'roles') {
        onNavigate({ type: 'roles' });
      } else if (id === 'policies') {
        onNavigate({ type: 'policies' });
      } else if (id === POLICY_DETAIL_CRUMB && view.type === POLICIES_RULE) {
        onNavigate({ type: POLICIES_DETAIL, fqn: view.fqn, name: policyName });
      }
    };

    const actionsForView: React.ReactNode = (() => {
      if (view.type === 'roles' && canAddRole) {
        return (
          <Button
            color="primary"
            data-testid="add-role"
            size="xs"
            onPress={() => onNavigate({ type: 'roles-add' })}>
            {t('label.add-entity', { entity: t('label.role-lowercase') })}
          </Button>
        );
      }

      if (view.type === 'policies' && canAddPolicy) {
        return (
          <Button
            color="primary"
            data-testid="add-policy"
            size="xs"
            onPress={() => onNavigate({ type: POLICIES_ADD })}>
            {t('label.add-entity', { entity: t('label.policy-lowercase') })}
          </Button>
        );
      }

      // For audit-logs the export button is injected by the panel via panelHeaderActions.
      if (
        isAuditLogsView ||
        view.type === 'section' ||
        view.type === 'permission-debugger'
      ) {
        return panelHeaderActions;
      }

      // For detail views, rename/delete buttons are injected by the detail panel.
      if (isDetailView || view.type === POLICIES_RULE) {
        return (
          <>
            <DetailNavigation
              sequence={sequence}
              view={view}
              onNavigate={onNavigate}
            />
            {isDetailView && detailHeaderActions}
          </>
        );
      }

      return undefined;
    })();

    const extraActions = extensions?.actions
      .filter(({ placement }) => placement === view.type)
      .map(({ key, component: Action }) => (
        <Action key={key} onNavigate={extensions.onNavigate} />
      ));

    const titleInputForView = isDetailView ? detailHeaderTitleInput : undefined;
    const titleSuffixForView = isDetailView
      ? detailHeaderTitleSuffix
      : undefined;

    onHeaderChange({
      breadcrumbs: crumbsByType[view.type],
      title: titleByType[view.type],
      description: descByType[view.type],
      icon: iconByType[view.type],
      onBreadcrumbAction,
      actions: extraActions?.length ? (
        <>
          {extraActions}
          {actionsForView}
        </>
      ) : (
        actionsForView
      ),
      meta:
        view.type === ROLES_DETAIL ? (
          <div ref={setRoleDescriptionHost} />
        ) : undefined,
      tabs:
        view.type === ROLES_DETAIL ? <div ref={setRoleTabHost} /> : undefined,
      titleInput: titleInputForView,
      titleSuffix: titleSuffixForView,
    });
  }, [
    view,
    section,
    extensions,
    onHeaderChange,
    t,
    canAddRole,
    canAddPolicy,
    isAuditLogsView,
    onNavigate,
    panelHeaderActions,
    detailHeaderActions,
    detailHeaderTitleInput,
    detailHeaderTitleSuffix,
    resolvedDetailName,
    detailDescription,
    sequence,
  ]);

  // A deep link a non-admin audit-log reader may not follow.
  if (!isAccessControlViewAllowed(view.type, Boolean(isAdminUser))) {
    return (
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
  }

  // Audit logs manages its own height/scroll and injects its own header actions.
  if (isAuditLogsView) {
    return (
      <AccessControlAuditLogsPanel onSetHeaderActions={setPanelHeaderActions} />
    );
  }

  // All other views use the page-level padded scroll container.
  const content = (() => {
    if (route.type === 'section' && contributionsReady === false) {
      return <Loader />;
    }

    if (section && extensions) {
      const Section = section.component;

      return (
        <Section
          context={launch?.key === section.key ? launch.context : undefined}
          key={section.key}
          onNavigate={extensions.onNavigate}
          onSetHeaderActions={setPanelHeaderActions}
        />
      );
    }

    const SimpleView = SIMPLE_VIEWS[view.type];
    if (SimpleView) {
      return <SimpleView onNavigate={onNavigate} />;
    }

    if (view.type === ROLES_DETAIL) {
      return (
        <AccessControlRoleDetail
          canAddPolicy={canAddPolicy}
          descriptionHost={roleDescriptionHost}
          fqn={view.fqn}
          key={view.fqn}
          tabHost={roleTabHost}
          onNavigate={onNavigate}
          onRename={setResolvedDetailName}
          onSetHeaderActions={setDetailHeaderActions}
          onSetHeaderTitleInput={setDetailHeaderTitleInput}
          onSetHeaderTitleSuffix={setDetailHeaderTitleSuffix}
        />
      );
    }

    if (view.type === POLICIES_DETAIL || view.type === POLICIES_RULE) {
      return (
        <AccessControlPolicyDetail
          editName={
            view.type === POLICIES_RULE ? view.ruleName ?? '' : undefined
          }
          fqn={view.fqn}
          key={view.fqn}
          onDescription={setDetailDescription}
          onNavigate={onNavigate}
          onRename={setResolvedDetailName}
          onSetHeaderActions={setDetailHeaderActions}
          onSetHeaderTitleInput={setDetailHeaderTitleInput}
          onSetHeaderTitleSuffix={setDetailHeaderTitleSuffix}
        />
      );
    }

    if (view.type === 'permission-debugger') {
      return (
        <AccessControlDebuggerPanel
          resultActions={AccessControlDebuggerActions}
          onSetHeaderActions={setPanelHeaderActions}
        />
      );
    }

    return null;
  })();

  return (
    <AccessSequenceContext.Provider value={setSequence}>
      <AccessControlExtensionsContext.Provider value={extensions}>
        <div
          className={
            section
              ? 'tw:-mt-7 tw:flex-1 tw:overflow-y-auto'
              : 'tw:flex-1 tw:overflow-y-auto'
          }>
          {content}
        </div>
      </AccessControlExtensionsContext.Provider>
    </AccessSequenceContext.Provider>
  );
};

const AccessControlPanel: FC<AccessControlPanelProps> = (props) => {
  const ai = useIsAiMode();

  return ai ? <SettingsAccessControl {...props} /> : null;
};

export default AccessControlPanel;
