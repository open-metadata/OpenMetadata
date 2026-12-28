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
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../../../../../../hooks/authHooks';

import { getLandingIconColor } from '../../../../../../constants/LandingIcon.constants';
import type { AccessControlView, LandingCard } from './AccessControl.types';
import { isAccessControlViewAllowed } from './AccessControl.utils';
import { AccessControlFindings } from './AccessControlFindings';
import PolicyEnforcementSection from './PolicyEnforcementSection';

const LANDING_CARDS: LandingCard[] = [
  {
    id: 'roles',
    icon: RoleIcon,
    titleKey: 'label.role-plural',
    descriptionKey: 'message.page-sub-header-for-roles',
    view: { type: 'roles' },
  },
  {
    id: 'policies',
    icon: PolicyIcon,
    titleKey: 'label.policy-plural',
    descriptionKey: 'message.page-sub-header-for-policies',
    view: { type: 'policies' },
  },
  {
    id: 'permission-debugger',
    icon: PermissionDebuggerIcon,
    titleKey: 'label.permission-debugger',
    descriptionKey: 'message.page-sub-header-for-permission-debugger',
    view: { type: 'permission-debugger' },
  },
  {
    id: 'audit-logs',
    icon: AuditLogsIcon,
    titleKey: 'label.audit-log-plural',
    descriptionKey: 'message.page-sub-header-for-audit-logs',
    view: { type: 'audit-logs' },
  },
];

interface AccessControlLandingProps {
  onNavigate: (view: AccessControlView) => void;
}

const AccessControlLanding: FC<AccessControlLandingProps> = ({
  onNavigate,
}) => {
  const { t } = useTranslation();
  const { isAdminUser } = useAuth();
  const cards = LANDING_CARDS.filter((card) =>
    isAccessControlViewAllowed(card.view.type, Boolean(isAdminUser))
  );

  return (
    <Box direction="col" gap={2}>
      <Box
        className="tw:grid tw:grid-cols-1 tw:sm:grid-cols-2 tw:gap-5 tw:pt-2 tw:px-8 tw:pb-8"
        data-testid="access-control-landing">
        {cards.map((card, index) => {
          const Icon = card.icon;

          return (
            <Card
              isClickable
              key={card.id}
              role="button"
              size="md"
              tabIndex={0}
              variant="muted"
              onClick={() => onNavigate(card.view)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  onNavigate(card.view);
                }
              }}>
              <Card.Content className="tw:px-3">
                <Box
                  align="start"
                  data-testid={`access-control-card-${card.id}`}
                  direction="row"
                  gap={4}>
                  <Box
                    align="center"
                    className={`tw:mt-1 tw:shrink-0 tw:rounded-lg tw:h-10 tw:w-10 ${getLandingIconColor(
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
                      className="tw:text-tertiary tw:line-clamp-2"
                      size="text-sm"
                      weight="regular">
                      {t(card.descriptionKey)}
                    </Typography>
                  </Box>
                </Box>
              </Card.Content>
            </Card>
          );
        })}
      </Box>
      {isAdminUser && <PolicyEnforcementSection />}
      {isAdminUser && <AccessControlFindings onNavigate={onNavigate} />}
    </Box>
  );
};

export default AccessControlLanding;
