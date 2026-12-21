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
import entityUtilClassBase from '../../EntityUtilClassBase';
import type { HoverCardConfig } from './hoverCard.types';

/**
 * Where the card's View more leads.
 * - A type with a hover-card config: its `viewMoreHref` if it has one (a
 *   column opens its table's schema tab), else `getEntityLink`, which a
 *   downstream build already overrides to route its own types.
 * - A type without one: `getEntityLink` only when `hasEntityLink` says the type
 *   has a route; otherwise no View more, rather than the Table fallback route
 *   with an FQN that is not a table.
 */
export const getHoverCardViewMoreHref = (
  entityType: string,
  fqn: string,
  config: HoverCardConfig | undefined,
  entity?: unknown
): string | undefined => {
  let href: string | undefined;

  if (config?.viewMoreHref) {
    href = config.viewMoreHref(fqn, entity);
  } else if (config || entityUtilClassBase.hasEntityLink(entityType)) {
    href = entityUtilClassBase.getEntityLink(entityType, fqn);
  }

  return href;
};

/**
 * The page of an entity the card names (a tag chip, an owner's team), or none
 * when its type has no route, rather than the Table fallback route.
 */
export const getEntityPageHref = (
  entityType: string | undefined,
  fqn: string | undefined
): string | undefined =>
  entityType && fqn && entityUtilClassBase.hasEntityLink(entityType)
    ? entityUtilClassBase.getEntityLink(entityType, fqn)
    : undefined;

/**
 * View more for a type OpenMetadata has no page for: none, rather than the
 * Table fallback route, unless a downstream build routes the type
 * (`hasEntityLink`), as Collate does for its AI asset pages.
 */
export const getRoutedViewMoreHref =
  (entityType: string) =>
  (fqn: string): string | undefined =>
    getEntityPageHref(entityType, fqn);
