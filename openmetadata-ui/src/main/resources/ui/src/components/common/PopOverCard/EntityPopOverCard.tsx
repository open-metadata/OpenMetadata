/*
 *  Copyright 2022 Collate.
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

import { ContextHoverCard } from '@openmetadata/ui-core-components';
import { FC, HTMLAttributes, ReactNode } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import { useEntityHoverCard } from '../../../hooks/entity/useEntityHoverCard';
import { getHoverCardFamily } from '../../../utils/entity/hover-card/hoverCard.utils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { EntityHoverCardBody } from '../../Entity/EntityHoverCardBody/EntityHoverCardBody';

interface Props extends HTMLAttributes<HTMLDivElement> {
  entityType: string;
  entityFQN: string;
  extraInfo?: ReactNode;
}

export const PopoverContent: FC<{
  entityFQN: string;
  entityType: string;
  extraInfo?: ReactNode;
}> = ({ entityFQN, entityType, extraInfo }) => {
  const { view, isForbidden, isUnavailable } = useEntityHoverCard(
    entityType,
    entityFQN
  );

  return (
    <EntityHoverCardBody
      extraInfo={extraInfo}
      isForbidden={isForbidden}
      isUnavailable={isUnavailable}
      view={view}
      viewMoreHref={entityUtilClassBase.getEntityLink(
        entityType as EntityType,
        entityFQN
      )}
    />
  );
};

const EntityPopOverCard: FC<Props> = ({
  children,
  entityType,
  entityFQN,
  extraInfo,
}) => {
  const config = entityUtilClassBase.getHoverCardConfig(entityType);

  return (
    <ContextHoverCard
      card={
        <PopoverContent
          entityFQN={entityFQN}
          entityType={entityType}
          extraInfo={extraInfo}
        />
      }
      family={config?.family ?? getHoverCardFamily(entityType)}
      tone={config?.tone}>
      {children as ReactNode}
    </ContextHoverCard>
  );
};

export default EntityPopOverCard;
