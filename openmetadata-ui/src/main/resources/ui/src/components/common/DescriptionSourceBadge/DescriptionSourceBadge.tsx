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

import { Box, Tooltip } from '@openmetadata/ui-core-components';
import {
  AiSuggestionOmd as AISuggestionIcon,
  Automated,
  CheckCircleFilled,
  Propagated,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { ChangeSource } from '../../../generated/type/changeSummaryMap';
import {
  formatDate,
  getShortRelativeTime,
} from '../../../utils/date-time/DateTimeUtils';
import UserPopOverCard from '../PopOverCard/UserPopOverCard';
import { DescriptionSourceBadgeProps } from './DescriptionSourceBadge.interface';

interface BadgeConfig {
  tooltipKey: string;
  icon: React.ReactNode;
  testId: string;
}

const BADGE_CONFIG: Partial<Record<ChangeSource, BadgeConfig>> = {
  [ChangeSource.Suggested]: {
    tooltipKey: 'label.ai-generated-description',
    icon: <AISuggestionIcon size={14} />,
    testId: 'ai-suggested-badge',
  },
  [ChangeSource.Automated]: {
    tooltipKey: 'label.automated-description',
    icon: <Automated className="tw:text-utility-gray-500" size={16} />,
    testId: 'automated-badge',
  },
  [ChangeSource.Propagated]: {
    tooltipKey: 'label.description-inherited-from-parent-entity',
    icon: <Propagated className="tw:text-utility-gray-500" size={16} />,
    testId: 'propagated-badge',
  },
};

const getRelativeTime = (changedAt?: number) => {
  if (!changedAt) {
    return '';
  }

  return getShortRelativeTime(changedAt) || formatDate(changedAt);
};

interface ActorInfoProps {
  showAcceptedBy: boolean;
  changedBy?: string;
  config: BadgeConfig | null;
  actorLabel: string;
}

const ActorInfo = ({
  showAcceptedBy,
  changedBy,
  config,
  actorLabel,
}: ActorInfoProps) => {
  if (!showAcceptedBy || !changedBy) {
    return null;
  }

  return (
    <span
      className={classNames(
        'description-source-text tw:inline-flex tw:items-center tw:gap-1 tw:text-[length:var(--tw-text-xs)] tw:font-medium',
        {
          'description-source-text-success': Boolean(config),
        }
      )}
      data-testid="source-actor">
      {config ? (
        <CheckCircleFilled className="tw:text-fg-brand-primary" size={12} />
      ) : null}
      <span className="d-flex items-center gap-1">
        <span className="text-grey-500">{actorLabel}</span>

        <UserPopOverCard
          showUserName
          className="text-grey-900 actor-username tw:max-w-50"
          profileWidth={16}
          showUserProfile={false}
          userName={changedBy}
        />
      </span>
    </span>
  );
};

const DescriptionSourceBadge = ({
  changeSummaryEntry,
  showAcceptedBy = true,
  showBadge = true,
  showTimestamp = true,
}: DescriptionSourceBadgeProps) => {
  const { t } = useTranslation();

  const config = useMemo(() => {
    if (!changeSummaryEntry?.changeSource) {
      return null;
    }

    return BADGE_CONFIG[changeSummaryEntry.changeSource] ?? null;
  }, [changeSummaryEntry?.changeSource]);

  const renderTooltipContent = useMemo(() => {
    if (!showBadge || !config) {
      return '';
    }

    return (
      <Tooltip title={t(config.tooltipKey)}>
        <output
          aria-live="polite"
          className="description-source-icon tw:mr-1 tw:flex"
          data-testid={config.testId}>
          {config.icon}
        </output>
      </Tooltip>
    );
  }, [showBadge, config, t]);

  const hasNothingToShow = useMemo(() => {
    const isManualChange =
      changeSummaryEntry?.changeSource === ChangeSource.Manual;

    return !config && !isManualChange;
  }, [changeSummaryEntry?.changeSource, config]);

  const actorLabel = config ? t('label.accepted-by') : t('label.authored-by');
  const relativeTime = getRelativeTime(changeSummaryEntry?.changedAt);
  const hasActorInfo = useMemo(
    () => showAcceptedBy && Boolean(changeSummaryEntry?.changedBy),
    [showAcceptedBy, changeSummaryEntry?.changedBy]
  );
  const hasTimestampInfo = useMemo(
    () => showTimestamp && Boolean(relativeTime),
    [showTimestamp, relativeTime]
  );

  const actorInfo = (
    <ActorInfo
      actorLabel={actorLabel}
      changedBy={changeSummaryEntry?.changedBy}
      config={config}
      showAcceptedBy={showAcceptedBy}
    />
  );

  const timestampInfo = hasTimestampInfo ? (
    <span
      className="description-source-time tw:text-[length:var(--tw-text-xs)] tw:font-medium tw:text-utility-gray-500"
      data-testid="source-timestamp">
      {relativeTime}
    </span>
  ) : null;

  const hasNoContentToRender = useMemo(
    () => !showBadge && !hasActorInfo && !hasTimestampInfo,
    [showBadge, hasActorInfo, hasTimestampInfo]
  );

  const hasMetadata = hasActorInfo || hasTimestampInfo;
  const showSeparator = hasActorInfo && hasTimestampInfo;

  if (hasNothingToShow) {
    return null;
  }

  if (hasNoContentToRender) {
    return null;
  }

  return (
    <Box
      inline
      align="start"
      className="description-source-container"
      data-testid="description-source-container"
      gap={2}
      wrap="nowrap">
      {renderTooltipContent}
      {hasMetadata && (
        <Box
          inline
          align="center"
          className="description-source-metadata tw:gap-1.5"
          wrap="wrap">
          {actorInfo}
          {showSeparator && (
            <span className="description-source-separator tw:text-xs tw:leading-none tw:text-utility-gray-400">
              •
            </span>
          )}
          {timestampInfo}
        </Box>
      )}
    </Box>
  );
};

export default DescriptionSourceBadge;
