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

import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import {
  AuditLogs as AuditLogsIcon,
  PermissionDebugger as PermissionDebuggerIcon,
  Policy as PolicyIcon,
  Role as RoleIcon,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useContext, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../../../../../../hooks/authHooks';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import {
  accessRows,
  findings,
  loadPolicies,
  loadRoles,
} from './AccessList.utils';

import { getLandingIconColor } from '../../../../../../constants/LandingIcon.constants';
import type { AccessControlView, LandingCard } from './AccessControl.types';
import { isAccessControlViewAllowed } from './AccessControl.utils';
import { AccessControlExtensionsContext } from './AccessControlExtensions.context';
import { AccessControlFindings } from './AccessControlFindings';
import PolicyEnforcementSection from './PolicyEnforcementSection';

const LANDING_CARDS: LandingCard[] = [
  {
    id: 'permission-debugger',
    icon: PermissionDebuggerIcon,
    titleKey: 'label.permission-debugger',
    descriptionKey: 'label.access-card-debug',
    view: { type: 'permission-debugger' },
  },
  {
    id: 'roles',
    icon: RoleIcon,
    titleKey: 'label.role-plural',
    descriptionKey: 'label.access-card-roles',
    view: { type: 'roles' },
  },
  {
    id: 'policies',
    icon: PolicyIcon,
    titleKey: 'label.policy-plural',
    descriptionKey: 'label.access-card-policies',
    view: { type: 'policies' },
  },
  {
    id: 'audit-logs',
    icon: AuditLogsIcon,
    titleKey: 'label.audit-log-plural',
    descriptionKey: 'label.access-card-audit',
    view: { type: 'audit-logs' },
  },
];

interface AccessControlLandingProps {
  onNavigate: (view: AccessControlView) => void;
}

function useAccessSummary(enabled: boolean) {
  const [catalog, setCatalog] = useState<{
    items: ReturnType<typeof findings>;
    roles: number;
    bots: number;
    policies: number;
    rules: number;
  }>();
  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    const controller = new AbortController();
    Promise.all([loadPolicies(controller.signal), loadRoles(controller.signal)])
      .then(([policies, roles]) => {
        if (!controller.signal.aborted) {
          const bots = accessRows(roles, policies, true).filter(
            (row) => row.scope === 'bot-plural'
          ).length;
          setCatalog({
            items: findings(policies, roles),
            roles: roles.length - bots,
            bots,
            policies: policies.length,
            rules: policies.reduce((sum, p) => sum + p.rules.length, 0),
          });
        }
      })
      .catch((err: AxiosError) => {
        if (!controller.signal.aborted) {
          showErrorToast(err);
        }
      });

    return () => controller.abort();
  }, [enabled]);

  return enabled ? catalog : undefined;
}

const AccessControlLanding: FC<AccessControlLandingProps> = ({
  onNavigate,
}) => {
  const { t } = useTranslation();
  const { isAdminUser } = useAuth();
  const summary = useAccessSummary(Boolean(isAdminUser));
  const details: Record<string, string> = {
    'permission-debugger': t('label.access-check-person'),
    roles: summary
      ? t('label.access-role-counts', {
          people: summary.roles,
          bots: summary.bots,
        })
      : '',
    policies: summary
      ? t('label.access-policy-counts', {
          policies: summary.policies,
          rules: summary.rules,
        })
      : '',
    'audit-logs': t('label.access-browse-changes'),
  };
  const extensions = useContext(AccessControlExtensionsContext);
  const cards = LANDING_CARDS.filter((card) =>
    isAccessControlViewAllowed(card.view.type, Boolean(isAdminUser))
  );

  return (
    <Box direction="col" gap={2}>
      {extensions?.sections.map(({ key, component: Section }) => (
        <Section key={key} onNavigate={extensions.onNavigate} />
      ))}
      <Box
        className="tw:grid tw:grid-cols-1 tw:sm:grid-cols-2 tw:xl:grid-cols-4 tw:gap-4 tw:pt-2 tw:px-8 tw:pb-6"
        data-testid="access-control-landing">
        {cards.map((card, index) => {
          const Icon = card.icon;

          return (
            <Card
              isClickable
              key={card.id}
              role="button"
              tabIndex={0}
              variant="muted"
              onClick={() => onNavigate(card.view)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  onNavigate(card.view);
                }
              }}>
              <Box
                align="start"
                className="tw:p-4"
                data-testid={`access-control-card-${card.id}`}
                direction="row"
                gap={3}>
                <Box
                  align="center"
                  className={`tw:shrink-0 tw:rounded-lg tw:size-10 ${getLandingIconColor(
                    index
                  )}`}
                  justify="center">
                  <Icon className="tw:size-6" />
                </Box>
                <Box className="tw:min-w-0" direction="col" gap={1}>
                  <Typography
                    className="tw:text-primary"
                    size="text-sm"
                    weight="semibold">
                    {t(card.titleKey)}
                  </Typography>
                  <Typography
                    className="tw:text-tertiary tw:line-clamp-3"
                    size="text-sm"
                    weight="regular">
                    {t(card.descriptionKey)}
                  </Typography>
                  {details[card.id] && (
                    <Typography size="text-sm" weight="medium">
                      {details[card.id]}
                    </Typography>
                  )}
                </Box>
              </Box>
            </Card>
          );
        })}
      </Box>
      {summary && (
        <AccessControlFindings items={summary.items} onNavigate={onNavigate} />
      )}
      {isAdminUser && <PolicyEnforcementSection />}
    </Box>
  );
};

export default AccessControlLanding;
