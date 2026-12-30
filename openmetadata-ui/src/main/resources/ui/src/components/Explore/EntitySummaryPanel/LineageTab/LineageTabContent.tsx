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
  Card,
  Owner,
  Tabs,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  LineageDownstream,
  LineageUpstream,
} from '@openmetadata/ui-core-components/icons';
import { capitalize } from 'lodash';
import React, { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { EntityReference } from '../../../../generated/entity/type';
import { getServiceLogo } from '../../../../utils/EntityDisplayUtils';
import { getUpstreamDownstreamNodesEdges } from '../../../../utils/EntityLineageNodeUtils';
import { getEntityLinkFromType } from '../../../../utils/EntityLinkUtils';
import {
  getEntityName,
  getEntityNameLabel,
} from '../../../../utils/EntityNameUtils';
import { FormattedDatabaseServiceType } from '../../../../utils/EntityUtils.interface';
import { renderTruncatedPath } from '../../../../utils/Lineage/LineageUtils';
import searchClassBase from '../../../../utils/SearchClassBase';
import PanelEmptyPlaceholder from '../../../common/EmptyPlaceholder/PanelEmptyPlaceholder';
import SearchBarComponent from '../../../common/SearchBarComponent/SearchBar.component';
import { BULLET_SEPARATOR } from './LineageTabContent.constants';
import { LineageTabContentProps } from './LineageTabContent.interface';

const LineageTabContent: React.FC<LineageTabContentProps> = ({
  lineageData,
  entityFqn,
  filter,
  onFilterChange,
}) => {
  const { t } = useTranslation();
  const [searchText, setSearchText] = useState<string>('');

  const { upstreamNodes, downstreamNodes, upstreamCount, downstreamCount } =
    useMemo(() => {
      const { upstreamNodes: upstream, downstreamNodes: downstream } =
        getUpstreamDownstreamNodesEdges(
          [
            ...Object.values(lineageData.downstreamEdges || {}),
            ...Object.values(lineageData.upstreamEdges || {}),
          ],
          Object.values(lineageData.nodes || {}).map(
            (nodeData) => nodeData.entity
          ),
          entityFqn
        );

      return {
        upstreamNodes: upstream,
        downstreamNodes: downstream,
        upstreamCount: upstream.length,
        downstreamCount: downstream.length,
      };
    }, [lineageData, entityFqn]);

  const lineageItems = useMemo(() => {
    const items: Array<{
      entity: EntityReference & {
        serviceType?: FormattedDatabaseServiceType;
        entityType?: EntityType;
        owners?: EntityReference[];
      };
      direction: 'upstream' | 'downstream';
      path: string;
      owners?: EntityReference[];
    }> = [];

    if (filter === 'upstream') {
      for (const entity of upstreamNodes) {
        if (entity.fullyQualifiedName !== entityFqn) {
          const pathParts = entity.fullyQualifiedName?.split('.') || [];
          const path = pathParts.slice(0, -1).join(' > ');
          const nodeData = lineageData.nodes?.[entity.id];
          const owners = (
            nodeData?.entity as EntityReference & {
              owners?: EntityReference[];
            }
          )?.owners;
          items.push({
            entity,
            direction: 'upstream',
            path,
            owners,
          });
        }
      }
    }

    if (filter === 'downstream') {
      for (const entity of downstreamNodes) {
        if (entity.fullyQualifiedName !== entityFqn) {
          const pathParts = entity.fullyQualifiedName?.split('.') || [];
          const path = pathParts.slice(0, -1).join(' > ');
          const nodeData = lineageData.nodes?.[entity.id];
          const owners = (
            nodeData?.entity as EntityReference & {
              owners?: EntityReference[];
            }
          )?.owners;
          items.push({
            entity,
            direction: 'downstream',
            path,
            owners,
          });
        }
      }
    }

    return items;
  }, [filter, upstreamNodes, downstreamNodes, lineageData, entityFqn]);

  const filteredLineageItems = useMemo(() => {
    if (!searchText) {
      return lineageItems;
    }

    const searchLower = searchText.toLowerCase();

    return lineageItems.filter((item) => {
      const entityName = getEntityName(item.entity)?.toLowerCase() || '';
      const entityFqn = item.entity.fullyQualifiedName?.toLowerCase() || '';

      return (
        entityName.includes(searchLower) || entityFqn.includes(searchLower)
      );
    });
  }, [lineageItems, searchText]);

  const renderEntityTypeInfo = (entityType: string | undefined) => {
    if (!entityType) {
      return null;
    }

    return (
      <>
        {searchClassBase.getEntityIcon(entityType) && (
          <span className="w-4 d-inline-flex align-middle entity-type-icon tw:text-quaternary">
            {searchClassBase.getEntityIcon(entityType)}
          </span>
        )}
        <Typography
          className="item-entity-type-text tw:content-center tw:leading-4.5"
          color="quaternary"
          size="text-xs"
          weight="regular">
          {getEntityNameLabel(entityType)}
        </Typography>
      </>
    );
  };

  const renderOwnerInfo = (owners: EntityReference[] | undefined) => {
    if (owners && owners.length > 0) {
      return (
        <Owner
          avatarSize={16}
          className="item-owner-label-text"
          isCompactView={false}
          owners={owners}
          showLabel={false}
        />
      );
    }

    return <Owner className="item-owner-label-text" owners={[]} />;
  };

  return (
    <div className="lineage-tab-content">
      <Tabs
        className="tw:sticky tw:top-0 tw:z-2 tw:mb-3 tw:pt-2"
        selectedKey={filter}
        onSelectionChange={(key) =>
          onFilterChange(key as LineageTabContentProps['filter'])
        }>
        <Tabs.List fullWidth size="sm" type="button-border">
          {(['upstream', 'downstream'] as const).map((direction) => (
            <Tabs.Item
              badge={direction === 'upstream' ? upstreamCount : downstreamCount}
              data-testid={`${direction}-button-${
                filter === direction ? 'active' : ''
              }`}
              id={direction}
              key={direction}>
              <span data-testid={`${direction}-button-text`}>
                {t(`label.${direction}`)}
              </span>
            </Tabs.Item>
          ))}
        </Tabs.List>
      </Tabs>
      <div className="tw:mb-2.5">
        <SearchBarComponent
          removeMargin
          containerClassName="searchbar-container"
          placeholder={t('label.search-for-type', {
            type: t('label.entity-plural'),
          })}
          searchValue={searchText}
          typingInterval={350}
          onSearch={setSearchText}
        />
      </div>
      {/* Lineage Items */}
      <div className="lineage-items-list">
        {filteredLineageItems.length > 0 ? (
          filteredLineageItems.map((item) => (
            <Link
              className="lineage-item-link no-underline"
              key={
                item.entity.id ||
                item.entity.fullyQualifiedName ||
                `${item.direction}-${item.path}`
              }
              rel="noopener noreferrer"
              target="_blank"
              to={getEntityLinkFromType(
                item.entity.fullyQualifiedName ?? '',
                item.entity.entityType as EntityType
              )}>
              <Card
                isClickable
                className="lineage-item-card tw:mb-4"
                key={
                  item.entity.id ||
                  item.entity.fullyQualifiedName ||
                  `${item.direction}-${item.path}`
                }
                variant="tile">
                <div className="lineage-item-header tw:flex tw:items-center tw:justify-between tw:px-3 tw:pt-2">
                  <div className="d-flex align-items-center gap-1 tw:min-w-0 tw:flex-1">
                    <div className="service-icon tw:flex tw:items-center tw:justify-center">
                      {getServiceLogo(
                        capitalize(item.entity.serviceType) ?? '',
                        'service-icon-lineage tw:size-3'
                      )}
                    </div>
                    <div className="item-path-container tw:flex tw:h-4.5 tw:min-w-0 tw:items-center tw:overflow-hidden">
                      {item.path && renderTruncatedPath(item.path)}
                    </div>
                  </div>
                  <div className="lineage-item-direction tw:flex tw:shrink-0 tw:items-center tw:justify-center">
                    {item.direction === 'upstream' ? (
                      <Tooltip
                        placement="top"
                        title={t('label.upstream')}
                        triggerClassName="tw:inline-flex">
                        <LineageUpstream size={18} />
                      </Tooltip>
                    ) : (
                      <Tooltip
                        placement="top"
                        title={t('label.downstream')}
                        triggerClassName="tw:inline-flex">
                        <LineageDownstream size={18} />
                      </Tooltip>
                    )}
                  </div>
                </div>
                <div className="lineage-card-content tw:px-3 tw:pt-2 tw:pb-3">
                  <Typography
                    className="item-name-text tw:pt-2"
                    size="text-sm"
                    weight="semibold">
                    {getEntityName(item.entity)}
                  </Typography>
                  <div className="d-flex align-items-center gap-1 lineage-info-container tw:pt-3">
                    {renderEntityTypeInfo(item.entity.entityType)}
                    <span className="item-bullet-separator tw:mr-1 tw:content-center tw:leading-4.5 tw:text-fg-quaternary">
                      {BULLET_SEPARATOR}
                    </span>
                    {renderOwnerInfo(item.entity.owners)}
                  </div>
                </div>
              </Card>
            </Link>
          ))
        ) : (
          <PanelEmptyPlaceholder
            searchText={searchText}
            title={t('label.lineage-not-found')}
          />
        )}
      </div>
    </div>
  );
};

export default LineageTabContent;
