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

import { Badge, Box, Card, Typography } from '@openmetadata/ui-core-components';

import classNames from 'classnames';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { getLandingIconColor } from '../../../constants/LandingIcon.constants';
import { SettingMenuItem } from '../../../utils/GlobalSettingsUtils';

interface SettingMenuItemProps {
  data: SettingMenuItem;
  onClick: (key: string) => void;
  className?: string;
  // Position in the grid; picks the tile colour the same way the settings modal landings do.
  index?: number;
}

const SettingItemCard = ({
  data,
  onClick,
  className,
  index = 0,
}: SettingMenuItemProps) => {
  const { t } = useTranslation();
  const handleOnClick = useCallback(
    () => onClick(data.key),
    [onClick, data.key]
  );

  const SettingIcon = data.icon;

  return (
    <Card
      isClickable
      className={classNames('setting-card-item tw:h-full tw:w-full', className)}
      data-testid={data.key}
      onClick={handleOnClick}>
      <Card.Content>
        <Box align="center" gap={4}>
          <div className="setting-card-icon tw:relative tw:flex-none">
            <Box
              align="center"
              className={classNames(
                'tw:size-22.5 tw:rounded-[28px]',
                data.iconClassName ?? getLandingIconColor(index)
              )}
              justify="center">
              <SettingIcon className="tw:size-8" />
            </Box>
            {Boolean(data?.isBeta) && (
              <Badge
                className="service-beta-tag tw:absolute tw:top-[10%] tw:-right-[15%]"
                color="brand"
                size="sm">
                {t('label.beta')}
              </Badge>
            )}
          </div>
          <div className="setting-card-content tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:gap-2 tw:leading-5">
            <Typography
              className="setting-card-title tw:text-secondary"
              weight="semibold">
              {data.category ?? data.label}
            </Typography>
            <Typography
              as="p"
              className="setting-card-description tw:mb-0 tw:text-secondary"
              ellipsis={{ rows: 2 }}
              size="text-sm"
              weight="regular">
              {data.description}
            </Typography>
          </div>
        </Box>
      </Card.Content>
    </Card>
  );
};

export default SettingItemCard;
