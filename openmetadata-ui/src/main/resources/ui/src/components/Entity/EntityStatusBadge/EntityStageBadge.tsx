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
import { Tooltip } from '@openmetadata/ui-core-components';
import { lazy } from 'react';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { getEntityFeedLink } from '../../../utils/EntityPureUtils';
import { getEntityStatusClass } from '../../../utils/EntityStatusUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import StatusBadge from '../../common/StatusBadge/StatusBadge.component';

// The tooltip mounts these only while it is open, so the lookup and its chunk load on hover.
const EntityStatusDecisionTitle = withSuspenseFallback(
  lazy(() =>
    import('./EntityStatusDecision').then((module) => ({
      default: module.EntityStatusDecisionTitle,
    }))
  )
);
const EntityStatusDecisionDescription = withSuspenseFallback(
  lazy(() =>
    import('./EntityStatusDecision').then((module) => ({
      default: module.EntityStatusDecisionDescription,
    }))
  )
);

export interface EntityStageBadgeProps {
  status: EntityStatus;
  /** With {@link entityId} and {@link fqn}, hovering the badge shows who set the status. */
  entityType?: string;
  entityId?: string;
  fqn?: string;
}

/** The asset's lifecycle stage, with who set it on hover when the asset is known. */
export const EntityStageBadge = ({
  status,
  entityType,
  entityId,
  fqn,
}: EntityStageBadgeProps) => {
  const badge = (
    <StatusBadge label={status} status={getEntityStatusClass(status)} />
  );

  return entityType && entityId && fqn ? (
    <Tooltip
      description={
        <EntityStatusDecisionDescription
          entityId={entityId}
          entityLink={getEntityFeedLink(entityType, fqn)}
          entityType={entityType}
          status={status}
        />
      }
      placement="bottom start"
      title={
        <EntityStatusDecisionTitle
          entityId={entityId}
          entityLink={getEntityFeedLink(entityType, fqn)}
          entityType={entityType}
          status={status}
        />
      }
      triggerClassName="tw:cursor-default tw:rounded-md tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2"
      variant="light">
      <span data-testid="entity-status-badge-trigger">{badge}</span>
    </Tooltip>
  ) : (
    badge
  );
};
