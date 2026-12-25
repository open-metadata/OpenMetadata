/*
 *  Copyright 2025 Collate.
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
import type { FC } from 'react';
import { useMemo } from 'react';
import { useLocation } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import type { SourceType } from '../../SearchedData/SearchedData.interface';
import ImpactAnalysis from '../ImpactAnalysis/ImpactAnalysis';
import LineageComponent from '../Lineage.component';
import { Lineage } from '../Lineage/Lineage';
import { useLineageFilterLink } from './useLineageFilterLink';

interface EntityLineageTabProps {
  deleted: boolean;
  entity: SourceType;
  entityType: EntityType;
  hasEditAccess: boolean;
}

export const EntityLineageTab: FC<EntityLineageTabProps> = ({
  deleted,
  entity,
  entityType,
  hasEditAccess,
}) => {
  // Extract mode from search params
  const location = useLocation();
  const viewMode = useMemo(() => {
    const searchParams = new URLSearchParams(location.search);

    return searchParams.get('mode') === 'impact_analysis'
      ? 'impact_analysis'
      : 'lineage';
  }, [location.search]);

  const lineageTab = useMemo(
    () => (
      <LineageComponent
        deleted={deleted}
        entity={entity}
        entityType={entityType}
        hasEditAccess={hasEditAccess}
        showControls={viewMode === 'lineage'}
      />
    ),
    [deleted, entity, entityType, hasEditAccess, viewMode]
  );

  const isLinkRead = useLineageFilterLink();
  const impactAnalysis = useMemo(
    () => <ImpactAnalysis entity={entity} entityType={entityType} />,
    [entity, entityType]
  );

  return (
    <Lineage
      entity={entity}
      entityFqn={entity.fullyQualifiedName ?? ''}
      entityType={entityType}
      isPlatformLineage={false}>
      <div
        aria-hidden={viewMode !== 'lineage'}
        style={{ display: viewMode === 'lineage' ? undefined : 'none' }}>
        {lineageTab}
      </div>
      {viewMode === 'impact_analysis' && isLinkRead ? impactAnalysis : null}
    </Lineage>
  );
};
