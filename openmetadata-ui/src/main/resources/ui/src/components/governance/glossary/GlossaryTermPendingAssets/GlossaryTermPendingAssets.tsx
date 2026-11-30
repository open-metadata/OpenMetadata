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
  Badge,
  Box,
  ButtonUtility,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityReference } from '../../../../generated/type/entityReference';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../../utils/EntityUtilClassBase';

export interface GlossaryTermPendingAssetsProps {
  termName: string;
  assets: EntityReference[];
  hasMore: boolean;
  canRemove: boolean;
  onRemove: (asset: EntityReference) => void;
}

const GlossaryTermPendingAssets = ({
  termName,
  assets,
  hasMore,
  canRemove,
  onRemove,
}: GlossaryTermPendingAssetsProps) => {
  const { t } = useTranslation();

  return (
    <Card data-testid="glossary-term-pending-assets">
      <Card.Header
        subtitle={t('message.glossary-term-pending-assets-description', {
          term: termName,
        })}
        title={
          <Box align="center" gap={2}>
            {t('label.pending-approval')}
            <Badge
              color="warning"
              data-testid="glossary-term-pending-assets-count"
              size="sm"
              type="pill-color">
              {hasMore ? `${assets.length}+` : assets.length}
            </Badge>
          </Box>
        }
      />
      <Card.Content>
        <ul aria-label={t('label.pending-approval')}>
          {assets.map((asset) => (
            <li
              className="tw:flex tw:items-center tw:justify-between tw:gap-3 tw:py-2"
              data-testid={`pending-asset-${asset.fullyQualifiedName}`}
              key={asset.id}>
              <Box direction="col">
                <Link
                  className="tw:text-link"
                  to={entityUtilClassBase.getEntityLink(
                    asset.type,
                    asset.fullyQualifiedName ?? ''
                  )}>
                  {getEntityName(asset)}
                </Link>
                <Typography color="secondary" size="text-xs">
                  {asset.fullyQualifiedName}
                </Typography>
              </Box>
              {canRemove && (
                <ButtonUtility
                  color="tertiary"
                  data-testid={`remove-pending-asset-${asset.fullyQualifiedName}`}
                  icon={Trash01}
                  size="sm"
                  tooltip={t('label.remove-entity', {
                    entity: getEntityName(asset),
                  })}
                  onPress={() => onRemove(asset)}
                />
              )}
            </li>
          ))}
        </ul>
        {hasMore && (
          <Typography color="secondary" size="text-xs">
            {t('message.glossary-term-pending-assets-first-page', {
              count: assets.length,
            })}
          </Typography>
        )}
      </Card.Content>
    </Card>
  );
};

export default GlossaryTermPendingAssets;
