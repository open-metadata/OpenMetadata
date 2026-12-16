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
import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { toString } from 'lodash';
import { forwardRef } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { useUserProfile } from '../../../hooks/user-profile/useUserProfile';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getUserPath } from '../../../utils/RouterUtils';
import { getSettingsLink } from '../../../utils/SettingsModalLinkUtils';
import UserPopOverCard from '../../common/PopOverCard/UserPopOverCard';
import { VersionButtonProps } from './EntityVersionTimeline.interface';
import { getInteractiveProps } from './VersionButton.utils';

const VersionAuthor = ({
  updatedBy,
  impersonatedBy,
  updatedAt,
}: Pick<
  VersionButtonProps['version'],
  'updatedBy' | 'impersonatedBy' | 'updatedAt'
>) => {
  const { t } = useTranslation();
  // Older CSV imports stored the importer's name in both writer fields.
  const impersonatingBot =
    impersonatedBy === updatedBy ? undefined : impersonatedBy;
  const [, , user] = useUserProfile({
    permission: Boolean(updatedBy),
    name: updatedBy,
  });
  const [, , impersonator] = useUserProfile({
    permission: Boolean(impersonatingBot),
    name: impersonatingBot ?? '',
  });

  return (
    <>
      {updatedBy ? (
        <Box align="center" gap={2} wrap="wrap">
          <UserPopOverCard profileWidth={16} userName={updatedBy}>
            <Link
              className="tw:text-xs tw:font-medium"
              to={getSettingsLink(getUserPath(updatedBy))}>
              {getEntityName(user)}
            </Link>
          </UserPopOverCard>
          <Typography color="quaternary" size="text-xs">
            ·
          </Typography>
          <Typography color="quaternary" size="text-xs">
            {formatDateTime(updatedAt)}
          </Typography>
        </Box>
      ) : null}
      {impersonatingBot ? (
        <Box
          align="center"
          data-testid="version-impersonated-by"
          gap={1}
          wrap="wrap">
          <Typography size="text-xs">
            {t('label.impersonated-by-with-colon')}
          </Typography>
          <UserPopOverCard profileWidth={16} userName={impersonatingBot}>
            <Link
              className="tw:text-xs"
              to={getSettingsLink(getUserPath(impersonatingBot))}>
              {getEntityName(impersonator) || impersonatingBot}
            </Link>
          </UserPopOverCard>
        </Box>
      ) : null}
    </>
  );
};

/**
 * One row of a version-history timeline: dot and connector, version title with
 * Major / Current badges, change summary, author and date. Shared by the entity
 * version timeline and the Persona AI context version history. Without
 * `onVersionSelect` the row is read-only.
 */
export const VersionButton = forwardRef<HTMLDivElement, VersionButtonProps>(
  (
    {
      version,
      onVersionSelect,
      selected = false,
      isMajorVersion = false,
      isCurrent = false,
      hasNext = false,
      label,
      action,
      className,
      summary,
    },
    ref
  ) => {
    const { t } = useTranslation();
    const number = Number.parseFloat(toString(version.version)).toFixed(1);
    const versionText = `v${number}`;
    const select = onVersionSelect
      ? () => onVersionSelect(toString(version.version))
      : undefined;

    return (
      <div
        aria-label={label ? `${label} ${versionText}` : versionText}
        className={classNames(
          'tw:group tw:flex tw:gap-3',
          { 'tw:cursor-pointer': select },
          className
        )}
        data-testid={`version-entry-${versionText}`}
        ref={ref}
        {...getInteractiveProps(select)}>
        <Box align="center" className="tw:shrink-0" direction="col">
          <span
            className={classNames(
              'tw:mt-0.5 tw:flex tw:size-4.5 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:border-3',
              selected ? 'tw:border-brand-solid' : 'tw:border-utility-brand-200'
            )}
            data-testid={`version-selector-${versionText}`}>
            {selected ? (
              <span className="tw:size-2 tw:rounded-full tw:bg-brand-solid" />
            ) : null}
          </span>
          <span
            className={classNames(
              'tw:w-0.5 tw:flex-1 tw:bg-utility-brand-200',
              {
                'tw:group-last:hidden': !hasNext,
              }
            )}
            data-testid={`version-connector-${versionText}`}
          />
        </Box>
        <Box className="tw:min-w-0 tw:flex-1 tw:pb-5" direction="col" gap={1}>
          <Box align="center" gap={2} justify="between">
            <Box align="center" gap={2} wrap="wrap">
              <Typography
                color={selected ? 'brand' : undefined}
                size="text-sm"
                weight="semibold">
                {label ?? versionText}
                {label ? (
                  <span className="tw:ml-1.5 tw:text-xs tw:font-normal tw:text-tertiary">
                    {versionText}
                  </span>
                ) : null}
              </Typography>
              {isMajorVersion ? (
                <Badge color="gray" size="sm">
                  {t('label.major')}
                </Badge>
              ) : null}
              {isCurrent ? (
                <Badge color="brand" size="sm">
                  {t('label.current')}
                </Badge>
              ) : null}
            </Box>
            {action}
          </Box>
          <div
            className="tw:text-xs tw:text-secondary tw:wrap-break-word"
            data-testid="version-change-description">
            {summary}
          </div>
          <VersionAuthor
            impersonatedBy={version.impersonatedBy}
            updatedAt={version.updatedAt}
            updatedBy={version.updatedBy}
          />
        </Box>
      </div>
    );
  }
);

VersionButton.displayName = 'VersionButton';
