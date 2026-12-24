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
import { isEqual, omitBy } from 'lodash';
import {
  ImpactGroup,
  ImpactSort,
  LineageChange,
  LineageDirection,
  UnmappedEdges,
  type LineageQuery,
  type LineageRoot,
} from '../../../generated/api/lineage/lineageQuery';
import type { QueryFieldInterface } from '../../../interface/queryFilter.interface';
import { getQuickFilterQuery } from '../../../utils/ExplorePureUtils';
import Fqn from '../../../utils/Fqn';
import { getSearchNameEsQuery } from '../../../utils/Lineage/LineagePureUtils';
import { EntityFields } from '../../../enums/AdvancedSearch.enum';
import type { ExploreQuickFilterField } from '../../Explore/ExplorePage.interface';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import {
  ImpactView,
  type ImpactOptions,
  type ImpactRow,
  type ImpactTableRow,
} from './ImpactAnalysis.types';

/** The link's parameter with the options that are not the default. */
export const IMPACT_OPTIONS_PARAM = 'impact';

/** These two have a parameter of their own, which links made before 2.2 use. */
export const IMPACT_DIRECTION_PARAM = 'dir';
export const IMPACT_DEPTH_PARAM = 'depth';

/** Opens the comparison with the lineage as it was at this time. */
export const IMPACT_SINCE_PARAM = 'since';

/** More than this cannot be told apart on a canvas. */
export const MAX_ASSETS_IN_GRAPH = 200;

export const DEFAULT_IMPACT_OPTIONS: ImpactOptions = {
  view: ImpactView.Table,
  level: EImpactLevel.TableLevel,
  direction: LineageDirection.Downstream,
  change: LineageChange.Unspecified,
  columns: [],
  sort: ImpactSort.Depth,
  groupBy: ImpactGroup.EntityType,
  results: [],
  endpointsOnly: false,
  failingTests: false,
  includeDeleted: false,
  withoutColumns: UnmappedEdges.PossiblyAffected,
  sources: [],
  stopAt: [],
  passThrough: [],
};

const parseOptions = (text: string | null): Partial<ImpactOptions> => {
  try {
    const parsed: unknown = JSON.parse(text ?? '{}');

    return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
      ? (parsed as Partial<ImpactOptions>)
      : {};
  } catch {
    // A link that was cut off or edited by hand still opens, with the defaults.
    return {};
  }
};

export const readImpactOptions = (search: string): ImpactOptions => {
  const params = new URLSearchParams(search);
  const depth = Number(params.get(IMPACT_DEPTH_PARAM));

  return {
    ...DEFAULT_IMPACT_OPTIONS,
    ...parseOptions(params.get(IMPACT_OPTIONS_PARAM)),
    toDepth: Number.isInteger(depth) && depth > 0 ? depth : undefined,
    direction:
      params.get(IMPACT_DIRECTION_PARAM) === LineageDirection.Upstream
        ? LineageDirection.Upstream
        : LineageDirection.Downstream,
  };
};

/** Other options have another answer, so its first page is the one to show. */
const PAGE_PARAMS = ['currentPage', 'cursorType', 'cursorValue'];

/** The link's query with these options in it, and everything else as it was. */
export const writeImpactOptions = (search: string, options: ImpactOptions) => {
  const params = new URLSearchParams(search);
  const { direction, toDepth, ...rest } = options;
  const chosen = omitBy(
    rest,
    (value, key) =>
      value === undefined ||
      isEqual(value, DEFAULT_IMPACT_OPTIONS[key as keyof ImpactOptions])
  );
  PAGE_PARAMS.forEach((param) => params.delete(param));
  params.set(IMPACT_DIRECTION_PARAM, direction);
  if (toDepth) {
    params.set(IMPACT_DEPTH_PARAM, String(toDepth));
  } else {
    params.delete(IMPACT_DEPTH_PARAM);
  }
  if (Object.keys(chosen).length > 0) {
    params.set(IMPACT_OPTIONS_PARAM, JSON.stringify(chosen));
  } else {
    params.delete(IMPACT_OPTIONS_PARAM);
  }

  return `?${params.toString()}`;
};

const parseFilter = (filter?: string): QueryFieldInterface[] => {
  const query = filter ? JSON.parse(filter).query : undefined;

  return query ? [query] : [];
};

interface ImpactFilterParts {
  quickFilters: ExploreQuickFilterField[];
  search: string;
}

/** The filter bar, the search box and the chosen group as one search query. */
export const getImpactFilter = (
  options: ImpactOptions,
  { quickFilters, search }: ImpactFilterParts
) => {
  const quickFilterQuery = getQuickFilterQuery(
    quickFilters.filter(({ key }) => key !== EntityFields.COLUMN)
  );
  const isAssetSearch = search && options.level === EImpactLevel.TableLevel;
  const must: QueryFieldInterface[] = [
    ...(quickFilterQuery?.query?.bool?.must ?? []),
    ...(isAssetSearch ? [getSearchNameEsQuery(search)] : []),
    ...(options.group
      ? [{ term: { [options.group.field]: options.group.value } }]
      : []),
    ...parseFilter(options.savedFilter),
  ];

  return must.length > 0
    ? JSON.stringify({ query: { bool: { must } } })
    : undefined;
};

interface ImpactQueryScope {
  root: Pick<LineageRoot, 'type' | 'id' | 'fullyQualifiedName'>;
  /** Every column of the root, which column level starts at when none is chosen. */
  allColumns: string[];
  filter?: string;
  search?: string;
  seenFrom?: number;
  seenTo?: number;
}

/** What the screen asks, without its page. A saved analysis and the CSV send the same. */
export const getImpactQuery = (
  options: ImpactOptions,
  { root, allColumns, filter, search, seenFrom, seenTo }: ImpactQueryScope
): LineageQuery => {
  const isColumnLevel = options.level === EImpactLevel.ColumnLevel;
  const columns =
    options.columns.length === 0 && isColumnLevel
      ? allColumns
      : options.columns;

  return {
    roots: [columns.length > 0 ? { ...root, columns } : root],
    change: options.change,
    direction: options.direction,
    toDepth: options.toDepth,
    sort: options.sort,
    groupBy: [options.groupBy],
    endpointsOnly: options.endpointsOnly,
    includeDeleted: options.includeDeleted,
    passThrough: options.passThrough,
    stopAt:
      options.stopAt.length > 0 ? { entityTypes: options.stopAt } : undefined,
    edges: {
      sources: options.sources,
      seenFrom,
      seenTo,
      withoutColumns: options.withoutColumns,
    },
    match: {
      filter,
      column: isColumnLevel && search ? search : undefined,
      results: options.results,
      failingTests: options.failingTests,
      through: options.through,
      avoiding: options.avoiding,
    },
  };
};

/** The options a saved query was made with. What this screen cannot show is left out. */
export const getImpactOptions = (query: LineageQuery): ImpactOptions => ({
  ...DEFAULT_IMPACT_OPTIONS,
  ...omitBy(
    {
      direction: query.direction,
      change: query.change,
      columns: query.roots[0]?.columns,
      level: query.roots[0]?.columns?.length
        ? EImpactLevel.ColumnLevel
        : undefined,
      toDepth: query.toDepth,
      sort: query.sort,
      groupBy: query.groupBy?.[0],
      results: query.match?.results,
      endpointsOnly: query.endpointsOnly,
      failingTests: query.match?.failingTests,
      includeDeleted: query.includeDeleted,
      withoutColumns: query.edges?.withoutColumns,
      sources: query.edges?.sources,
      stopAt: query.stopAt?.entityTypes,
      passThrough: query.passThrough,
      through: query.match?.through,
      avoiding: query.match?.avoiding,
      savedFilter: query.match?.filter,
    },
    (value) => value === undefined || value === null
  ),
});

/** How many of the options behind "More options" are set. */
export const countMoreOptions = (options: ImpactOptions) =>
  (
    [
      'results',
      'endpointsOnly',
      'failingTests',
      'includeDeleted',
      'withoutColumns',
      'sources',
      'stopAt',
      'passThrough',
      'through',
      'avoiding',
    ] as const
  ).filter((key) => !isEqual(options[key], DEFAULT_IMPACT_OPTIONS[key])).length;

interface NestedColumn {
  fullyQualifiedName?: string;
  name?: string;
  children?: NestedColumn[];
}

/** The columns of an asset, those inside others included, as the picker lists them. */
export const getColumnOptions = (
  columns: NestedColumn[] = [],
  parents: string[] = []
): { value: string; label: string }[] =>
  columns.flatMap(({ fullyQualifiedName, name = '', children }) => {
    const path = [...parents, name];

    return [
      ...(fullyQualifiedName
        ? [{ value: fullyQualifiedName, label: path.join('.') }]
        : []),
      ...getColumnOptions(children, path),
    ];
  });

/** The name of a column within its asset. */
export const getColumnName = (column = '', assetFqn = '') =>
  column.startsWith(`${assetFqn}.`)
    ? column.slice(assetFqn.length + 1)
    : column;

/** A column of another asset, with just enough of its name to tell which asset. */
export const getShortColumnName = (column: string) =>
  Fqn.split(column).slice(-2).join('.');

/** One row for each asset, or for each affected column of it. */
export const getTableRows = (
  rows: ImpactRow[],
  level: EImpactLevel,
  search = ''
): ImpactTableRow[] =>
  level === EImpactLevel.TableLevel
    ? rows.map((row) => ({ ...row, key: row.asset.id }))
    : rows.flatMap((row) => {
        const columns = (row.columns ?? []).filter(({ name }) =>
          getColumnName(name, row.asset.fullyQualifiedName)
            .toLowerCase()
            .includes(search.toLowerCase())
        );

        // An asset whose columns are not recorded keeps its row, so that it is not lost.
        return columns.length > 0
          ? columns.map((column) => ({
              ...row,
              column,
              key: column.name ?? row.asset.id,
            }))
          : [{ ...row, key: row.asset.id }];
      });
