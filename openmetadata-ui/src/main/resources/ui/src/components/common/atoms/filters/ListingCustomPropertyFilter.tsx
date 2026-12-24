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
import { lazy } from 'react';
import { useIsRouteVisible } from '../../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { EntityType } from '../../../../enums/entity.enum';
import { useEntityTypeCustomProperties } from '../../../../hooks/useEntityTypeCustomProperties';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';

const ListingCustomPropertyFilterContent = withSuspenseFallback(
  lazy(() => import('./ListingCustomPropertyFilterContent')),
  null
);

export interface ListingCustomPropertyFilterProps {
  entityType: EntityType;
  value?: string;
  onApply: (value: string) => void;
}

/**
 * Explore's Custom Properties filter for a listing of one entity type. Sits in a wrapping row: the trigger beside the
 * other filters, the applied filter's text on a line of its own. The query builder loads only when there is a property
 * to filter on, or an applied filter to show and clear.
 */
const ListingCustomPropertyFilter = ({
  entityType,
  value = '',
  onApply,
}: ListingCustomPropertyFilterProps) => {
  // A listing AI mode keeps mounted in the background still sees the URL, and would read Explore's filters as its own.
  const isRouteVisible = useIsRouteVisible();
  const { customProperties } = useEntityTypeCustomProperties(entityType);

  return isRouteVisible && (customProperties.length > 0 || value) ? (
    <ListingCustomPropertyFilterContent
      entityType={entityType}
      value={value}
      onApply={onApply}
    />
  ) : null;
};

export default ListingCustomPropertyFilter;
