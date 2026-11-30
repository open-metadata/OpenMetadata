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
import type { AsyncFetchListValuesFn } from '@react-awesome-query-builder/ui';
import type { SearchIndex } from '../../enums/search.enum';

// Whether the user may create their own bracketed sub-groups.
export const QUERY_BUILDER_GROUP_MODE = {
  NESTED: 'nested',
  FLAT: 'flat',
} as const;

export type GroupMode =
  (typeof QUERY_BUILDER_GROUP_MODE)[keyof typeof QUERY_BUILDER_GROUP_MODE];

// Which ground the group card sits on.
export const QUERY_BUILDER_SURFACE = {
  // White — for a card sitting on a tinted or grouped background.
  PLAIN: 'plain',
  // Tinted — for a card sitting on white.
  SUBTLE: 'subtle',
} as const;

export type QueryBuilderSurface =
  (typeof QUERY_BUILDER_SURFACE)[keyof typeof QUERY_BUILDER_SURFACE];

// How each surface paints its card.
export const QUERY_BUILDER_SURFACE_CLASS: Record<
  QueryBuilderSurface,
  { card: string; header: string }
> = {
  [QUERY_BUILDER_SURFACE.PLAIN]: {
    card: 'tw:bg-surface tw:border tw:border-primary',
    header: 'tw:bg-utility-gray-blue-50 tw:border-b tw:border-primary',
  },
  [QUERY_BUILDER_SURFACE.SUBTLE]: {
    card: 'tw:bg-secondary',
    header: 'tw:border-b tw:border-secondary',
  },
};

// The conjunction values RAQB itself uses as tree keys.
export const QUERY_BUILDER_CONJUNCTION = {
  AND: 'AND',
  OR: 'OR',
} as const;

// How the AND/OR control behaves.
export const QUERY_BUILDER_CONJUNCTION_MODE = {
  EDITABLE: 'editable',
  AND: 'and',
  OR: 'or',
} as const;

export type ConjunctionMode =
  (typeof QUERY_BUILDER_CONJUNCTION_MODE)[keyof typeof QUERY_BUILDER_CONJUNCTION_MODE];

// The jobs `isExplorePage` used to conflate, as separate inputs.
export interface QueryBuilderConfigModes {
  // Renders the "Fields:" / "Condition:" / "Criteria:" column labels.
  showLabels?: boolean;
  // `is` / `is not` / `is set` instead of `equal` / `not equal` / `not null`.
  useFriendlyOperatorLabels?: boolean;
}

// A long option in the narrow field/value columns reads as ellipses, so let the
// option text wrap, capped at three lines. The selector is the only reach core
// offers: the label is core's own <Text slot="label"> and carries its `truncate`.
export const QUERY_BUILDER_POPOVER_CLASS =
  'tw:[&_[slot=label]]:line-clamp-3 tw:[&_[slot=label]]:whitespace-normal';

// Where a rule's value options come from once the other rules narrow it: the rule's own field, aggregated over the
// assets the builder searches, filtered by what the rest of the tree already requires.
export interface QueryBuilderValueScope {
  searchIndex: SearchIndex | SearchIndex[];
  field: string;
  // Serialised Elasticsearch filter, `{ "query": … }`.
  queryFilter: string;
  // Draw from deleted assets; the lookup applies this flag on top of the filter.
  deleted?: boolean;
}

// What the canvas tells each rule about its scope, when the caller opts in to narrowing value options.
export interface QueryBuilderRuleScopeSource {
  searchIndex: SearchIndex | SearchIndex[];
  // The serialised filter a rule's options must satisfy, or undefined when nothing narrows it.
  getQueryFilter: (ruleId: string) => string | undefined;
  // Whether those options must come from deleted assets.
  isDeleted: (ruleId: string) => boolean;
}

// An `asyncFetch` whose options can be drawn from the matching assets. Only fields whose option value is the stored
// rule value offer `withScope`; the rest keep their own lookup.
export type ScopableAsyncFetch = AsyncFetchListValuesFn & {
  withScope?: (scope: QueryBuilderValueScope) => AsyncFetchListValuesFn;
};
