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

import classNames from 'classnames';
import { Badge, BadgeWithDot } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import {
  EntityIconSize,
  getEntityIcon,
} from '../../../../utils/EntityIconUtils';
import {
  getEntityName,
  getEntityNameLabel,
} from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import {
  HEALTH_BADGE_COLORS,
  HEALTH_LABEL_KEYS,
} from '../ProcessCanvas/linkedData.constants';
import { healthOf, LinkedAsset } from './linkedAssets.utils';

interface LinkedAssetCardProps {
  asset: LinkedAsset;
  /** the line under the badges: why the health reads as it does, or where the asset is used */
  note: string;
}

/** A linked asset with its type, tier and health; it opens the asset, where every process using it is listed. */
const LinkedAssetCard = ({ asset, note }: LinkedAssetCardProps) => {
  const { t } = useTranslation();
  const { entity, tier } = asset;
  const health = healthOf(asset);

  return (
    <Link
      className={classNames(
        'tw:flex tw:flex-col tw:gap-2 tw:rounded-[10px] tw:border tw:border-secondary',
        'tw:bg-primary tw:p-3 tw:outline-focus-ring tw:hover:border-utility-brand-300 tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2'
      )}
      data-testid={`linked-asset-${entity.id}`}
      to={getEntityDetailsPath(
        entity.type as EntityType,
        entity.fullyQualifiedName ?? ''
      )}>
      <span className="tw:flex tw:w-full tw:min-w-0 tw:items-center tw:gap-2.5">
        <span className="tw:flex tw:size-8 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:bg-utility-brand-50">
          {getEntityIcon(
            entity.type,
            'tw:text-utility-brand-600',
            undefined,
            EntityIconSize.Size16
          )}
        </span>
        <span className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col">
          <span className="tw:truncate tw:text-sm tw:font-semibold tw:text-primary">
            {getEntityName(entity)}
          </span>
          <span className="tw:truncate tw:font-mono tw:text-[11px] tw:text-tertiary">
            {entity.fullyQualifiedName}
          </span>
        </span>
      </span>
      <span className="tw:flex tw:flex-wrap tw:gap-1.5">
        <Badge color="gray" size="sm" type="pill-color">
          {getEntityNameLabel(entity.type)}
        </Badge>
        {tier && (
          <Badge color="gray" size="sm" type="pill-color">
            {tier}
          </Badge>
        )}
        <BadgeWithDot
          color={HEALTH_BADGE_COLORS[health]}
          data-testid="linked-asset-health"
          size="sm"
          type="pill-color">
          {t(HEALTH_LABEL_KEYS[health])}
        </BadgeWithDot>
      </span>
      <span className="tw:text-[13px] tw:text-secondary">{note}</span>
    </Link>
  );
};

export default LinkedAssetCard;
