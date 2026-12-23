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

import { Box, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import { classifyApplication, RegistryRow } from './RegistryBrowse.utils';
import { getRegistryPresentation } from './RegistryPresentation.constants';

interface RegistryAssetTitleProps {
  row: RegistryRow;
  trailing?: ReactNode;
}

export default function RegistryAssetTitle({
  row,
  trailing,
}: RegistryAssetTitleProps) {
  const { t } = useTranslation();
  const {
    icon: Icon,
    className,
    labelKey,
  } = getRegistryPresentation(row.entityType, row.applicationType);
  const label = t(labelKey);
  const subtype =
    row.entityType === 'aiApplication' &&
    !classifyApplication(row.applicationType)
      ? row.applicationType
      : undefined;
  const name = getEntityName(row);

  return (
    <Box align="start" gap={3}>
      <span
        className={classNames(
          'tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg',
          className
        )}>
        <Icon aria-hidden className="tw:size-4.5" />
      </span>
      <Box className="tw:min-w-0 tw:flex-1" direction="col">
        <Link
          className="tw:truncate tw:text-sm tw:font-semibold tw:text-primary tw:hover:text-brand-secondary"
          title={name}
          to={getAIRegistryDetailPath(row.entityType, row.fullyQualifiedName)}>
          {name}
        </Link>
        <Typography ellipsis color="secondary" size="text-xs">
          {subtype ? `${label} · ${subtype}` : label}
        </Typography>
      </Box>
      {trailing}
    </Box>
  );
}
