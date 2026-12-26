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
  Alert,
  Badge,
  Box,
  Card,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { FC, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getLandingIconColor } from '../../../../../../constants/LandingIcon.constants';
import { PolicyEnforcement } from '../../../../../../generated/configuration/rbacPreferences';
import { useIsAiMode } from '../../../../../../hooks/useAppMode';
import {
  getRbacPreferences,
  PolicyEnforcementSurface,
  setPolicyEnforcement,
} from '../../../../../../rest/rbacPreferencesAPI';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import {
  PolicyEnforcementRow,
  POLICY_ENFORCEMENT_ROWS,
} from './PolicyEnforcement.constants';

const ENFORCEMENT_TILE_INDEX = 4;

interface EnforcementRowProps {
  enabled: boolean;
  isDisabled: boolean;
  row: PolicyEnforcementRow;
  onChange: (surface: PolicyEnforcementSurface, enabled: boolean) => void;
}

const EnforcementRow: FC<EnforcementRowProps> = ({
  enabled,
  isDisabled,
  row,
  onChange,
}) => {
  const { t } = useTranslation();
  const Icon = row.icon;
  const title = t(row.titleKey);

  return (
    <Box
      align="center"
      className="tw:px-5 tw:py-4"
      data-testid={`policy-enforcement-${row.surface}`}
      direction="row"
      gap={4}>
      <Box
        align="center"
        className={`tw:shrink-0 tw:rounded-lg tw:h-10 tw:w-10 ${getLandingIconColor(
          ENFORCEMENT_TILE_INDEX
        )}`}
        justify="center">
        <Icon className="tw:size-5" />
      </Box>
      <Box className="tw:min-w-0 tw:flex-1" direction="col" gap={1}>
        <Box align="center" direction="row" gap={2}>
          <Typography
            className="tw:text-primary"
            size="text-sm"
            weight="semibold">
            {title}
          </Typography>
          <Badge
            color={enabled ? 'success' : 'gray'}
            data-testid={`policy-enforcement-${row.surface}-status`}
            size="sm"
            type="pill-color">
            {enabled ? t('label.enforced') : t('label.not-enforced')}
          </Badge>
        </Box>
        <Typography className="tw:text-secondary" size="text-sm">
          {t(row.descriptionKey)}
        </Typography>
        <Typography className="tw:text-tertiary tw:font-mono" size="text-xs">
          {row.scope.join(' · ')}
        </Typography>
      </Box>
      <Toggle
        aria-label={title}
        data-testid={`policy-enforcement-${row.surface}-switch`}
        isDisabled={isDisabled}
        isSelected={enabled}
        onChange={(next) => onChange(row.surface, next)}
      />
    </Box>
  );
};

/**
 * Where roles and policies are enforced when metadata is returned, one toggle per surface of
 * `/v1/rbac/preferences`. Admin only.
 */
interface PolicyEnforcementSectionProps {
  className?: string;
}

const PolicyEnforcementSection: FC<PolicyEnforcementSectionProps> = ({
  className = 'tw:px-8 tw:pb-8',
}) => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const [enforcement, setEnforcement] = useState<PolicyEnforcement>();
  const [savingSurface, setSavingSurface] =
    useState<PolicyEnforcementSurface>();

  useEffect(() => {
    getRbacPreferences()
      .then((preferences) =>
        setEnforcement(preferences.policyEnforcement ?? {})
      )
      .catch((error: AxiosError) => showErrorToast(error));
  }, []);

  const handleChange = async (
    surface: PolicyEnforcementSurface,
    enabled: boolean
  ) => {
    setSavingSurface(surface);
    try {
      const preferences = await setPolicyEnforcement(surface, enabled);
      setEnforcement(preferences.policyEnforcement ?? {});
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setSavingSurface(undefined);
    }
  };

  const isEnabled = (surface: PolicyEnforcementSurface) =>
    Boolean(enforcement?.[surface]?.enabled);
  const enforcedCount = POLICY_ENFORCEMENT_ROWS.filter(({ surface }) =>
    isEnabled(surface)
  ).length;

  return (
    <Box
      className={className}
      data-testid="policy-enforcement"
      direction="col"
      gap={3}>
      <Typography
        className="tw:px-1 tw:text-primary tw:uppercase"
        size="text-xs"
        weight="medium">
        {t('label.policy-enforcement')}
      </Typography>
      <Box align="start" direction="row" gap={4} justify="between">
        <Typography className="tw:px-1 tw:text-secondary" size="text-sm">
          {t('message.policy-enforcement-description')}
        </Typography>
        <Typography
          className="tw:shrink-0 tw:text-secondary"
          data-testid="policy-enforcement-count"
          size="text-sm">
          {t('message.n-of-m-enforced', {
            count: enforcedCount,
            total: POLICY_ENFORCEMENT_ROWS.length,
          })}
        </Typography>
      </Box>
      {isAiMode && enforcement && !isEnabled('search') ? (
        <Alert
          data-testid="search-enforcement-off-warning"
          title={t('message.search-enforcement-off')}
          variant="warning">
          {t('message.search-enforcement-off-description')}
        </Alert>
      ) : null}
      <Card
        className="tw:flex tw:flex-col tw:divide-y tw:divide-secondary"
        variant="muted">
        {POLICY_ENFORCEMENT_ROWS.map((row) => (
          <EnforcementRow
            enabled={isEnabled(row.surface)}
            isDisabled={enforcement === undefined || Boolean(savingSurface)}
            key={row.surface}
            row={row}
            onChange={handleChange}
          />
        ))}
      </Card>
      <Typography className="tw:px-1 tw:text-tertiary" size="text-xs">
        {t('message.policy-enforcement-moved-from-search')}
      </Typography>
    </Box>
  );
};

export default PolicyEnforcementSection;
