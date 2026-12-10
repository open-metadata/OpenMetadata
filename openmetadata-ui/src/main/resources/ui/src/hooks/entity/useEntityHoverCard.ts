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
import { useQueries, useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { ClientErrors } from '../../enums/Axios.enum';
import {
  HOVER_CARD_ENTITY_STALE_TIME_MS,
  HOVER_CARD_FACT_STALE_TIME_MS,
  HOVER_CARD_GC_TIME_MS,
  HOVER_CARD_QUERY_KEY,
  MINIMAL_HOVER_CARD_FIELDS,
} from '../../utils/entity/hover-card/hoverCard.constants';
import type {
  HoverCardConfig,
  HoverCardFactResult,
  HoverCardView,
} from '../../utils/entity/hover-card/hoverCard.types';
import {
  applyHoverCardFacts,
  getHoverCardViewFromFqn,
  getMinimalHoverCardView,
  HoverCardEntityFields,
  HoverCardFactState,
} from '../../utils/entity/hover-card/hoverCard.utils';
import { getHoverCardViewMoreHref } from '../../utils/entity/hover-card/hoverCardViewMore.utils';
import entityUtilClassBase from '../../utils/EntityUtilClassBase';

const isForbidden = (error: unknown) =>
  (error as AxiosError | null)?.response?.status === ClientErrors.FORBIDDEN;

// Two placeholder pills keep the card's shape while the entity loads.
const LOADING_PILLS = [
  { id: 'loading-1', label: '', isLoading: true },
  { id: 'loading-2', label: '', isLoading: true },
];

export interface EntityHoverCardData {
  view: HoverCardView;
  isForbidden: boolean;
  /** The entity request failed for another reason (not found, server error). */
  isUnavailable: boolean;
  /** The view is the entity's own, not the header built from the FQN. */
  isLoaded: boolean;
  viewMoreHref?: string;
}

interface FactQuery {
  isLoadingError: boolean;
  isPending: boolean;
  error: unknown;
  data?: HoverCardFactResult | null;
}

const toFactState = (
  query: FactQuery,
  t: TFunction
): HoverCardFactState | undefined => {
  let state: HoverCardFactState | undefined;

  // A failed background refetch keeps the fact it already loaded.
  if (query.isLoadingError) {
    state = {
      state: 'error',
      reason: isForbidden(query.error)
        ? t('message.no-permission-to-view')
        : t('message.hover-card-fact-unavailable'),
    };
  } else if (query.isPending) {
    state = { state: 'loading' };
  } else if (query.data) {
    state = { state: 'success', result: query.data };
  }

  return state;
};

/**
 * The card as data: the header from the FQN while the entity loads (with
 * skeleton pills), then the config's view, or the minimal card, with the facts.
 */
const buildView = ({
  entityType,
  fqn,
  config,
  entity,
  isPending,
  factStates,
  t,
}: {
  entityType: string;
  fqn: string;
  config?: HoverCardConfig;
  entity: unknown;
  isPending: boolean;
  factStates: Array<HoverCardFactState | undefined>;
  t: TFunction;
}): HoverCardView => {
  let view = getHoverCardViewFromFqn(entityType, fqn);

  if (entity !== undefined) {
    const base = config
      ? config.toCard(entity, fqn, t)
      : getMinimalHoverCardView(
          entity as HoverCardEntityFields,
          entityType,
          fqn,
          t
        );
    view = applyHoverCardFacts(base, config?.liveFacts ?? [], factStates, t);
  } else if (isPending) {
    view = { ...view, pills: LOADING_PILLS };
  }

  return view;
};

/**
 * A type's config, loaded once per session. It never changes, and a failed
 * chunk load leaves the type on the minimal card rather than blocking the
 * entity request.
 */
const useHoverCardConfig = (entityType: string) => {
  const configQuery = useQuery({
    queryKey: [HOVER_CARD_QUERY_KEY, 'config', entityType],
    queryFn: async () =>
      (await entityUtilClassBase.getHoverCardConfig(entityType)) ?? null,
    staleTime: Infinity,
    gcTime: HOVER_CARD_GC_TIME_MS,
    retry: false,
  });

  return {
    config: configQuery.data ?? undefined,
    isConfigSettled: configQuery.isSuccess || configQuery.isError,
  };
};

/**
 * Loads one hover card: its type's config (once per session), the entity
 * through that config (or the minimal card's fields), then each live fact in
 * parallel. Everything is cached by React Query for the lifetimes in
 * ADR:2026-12-03-hover-card-data-lives-in-react-query.
 */
export const useEntityHoverCard = (
  entityType: string,
  fqn: string
): EntityHoverCardData => {
  const { t } = useTranslation();
  const { config, isConfigSettled } = useHoverCardConfig(entityType);
  const fields = config?.fields ?? MINIMAL_HOVER_CARD_FIELDS;

  const entityQuery = useQuery<unknown>({
    queryKey: [HOVER_CARD_QUERY_KEY, entityType, fqn, fields],
    queryFn: async () => {
      const request = config?.fetch
        ? config.fetch(fqn, fields)
        : entityUtilClassBase.getEntityByFqn(entityType, fqn, fields);

      // A type with no fetch handler has nothing to read; the card keeps its header.
      return request ? await request : null;
    },
    enabled: Boolean(fqn) && isConfigSettled,
    staleTime: HOVER_CARD_ENTITY_STALE_TIME_MS,
    gcTime: HOVER_CARD_GC_TIME_MS,
  });

  const entity = entityQuery.data ?? undefined;
  const facts = config?.liveFacts ?? [];

  const factQueries = useQueries({
    queries: facts.map((fact) => ({
      queryKey: [HOVER_CARD_QUERY_KEY, entityType, fqn, 'fact', fact.id],
      queryFn: async () => {
        const request = entity ? fact.load(entity, fqn, t) : null;

        // null: the fact does not apply to this entity (a table with no tests).
        return request ? await request : null;
      },
      enabled: entity !== undefined,
      staleTime: HOVER_CARD_FACT_STALE_TIME_MS,
      gcTime: HOVER_CARD_GC_TIME_MS,
    })),
  });

  const factStates = factQueries.map((query) => toFactState(query, t));

  const view = buildView({
    entityType,
    fqn,
    config,
    entity,
    isPending: entityQuery.isPending,
    factStates,
    t,
  });

  // A failed background refetch keeps the stale card the ADR promises, so only
  // a request that never loaded counts as a failure.
  const entityFailed = entityQuery.isLoadingError;

  return {
    view,
    isForbidden: entityFailed && isForbidden(entityQuery.error),
    isUnavailable: entityFailed && !isForbidden(entityQuery.error),
    isLoaded: entity !== undefined,
    viewMoreHref: isConfigSettled
      ? getHoverCardViewMoreHref(entityType, fqn, config, entity)
      : undefined,
  };
};
