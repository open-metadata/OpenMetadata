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
  Utils as QbUtils,
  type Config,
  type JsonTree,
} from '@react-awesome-query-builder/ui';
import { isEmpty } from 'lodash';
import { EntityReferenceFields } from '../../../../enums/AdvancedSearch.enum';
import { parseExploreQueryFilterParam } from '../../../../utils/ExplorePureUtils';
import { getJsonTreeFromQueryFilter } from '../../../../utils/QueryBuilderPureUtils';
import type { QueryBuilderNode } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.types';
import { countRules } from '../../../common/QueryBuilder/QueryBuilderCanvas/QueryBuilderCanvas.utils';

/** Whether the advanced-search config has any custom property to filter on. */
export const hasCustomPropertyFields = (config: Config): boolean =>
  !isEmpty(
    (
      config.fields[EntityReferenceFields.EXTENSION] as
        | { subfields?: unknown }
        | undefined
    )?.subfields
  );

/** The conditions a serialised filter applies, read back the way the builder reloads it. */
export const countFilterConditions = (
  value: string,
  fields: Config['fields']
): number => {
  const { queryFilter } = parseExploreQueryFilterParam(value);
  const tree = queryFilter && getJsonTreeFromQueryFilter(queryFilter, fields);

  return isEmpty(tree)
    ? 0
    : countRules(
        QbUtils.getTree(QbUtils.loadTree(tree as JsonTree)) as QueryBuilderNode
      );
};

/** The applied filter as the SQL-like text the advanced search shows, or '' when it holds no condition. */
export const getCustomPropertyFilterText = (
  value: string,
  config: Config
): string => {
  const { queryFilter } = parseExploreQueryFilterParam(value);
  const tree =
    queryFilter && getJsonTreeFromQueryFilter(queryFilter, config.fields);

  if (isEmpty(tree)) {
    return '';
  }

  try {
    return QbUtils.sqlFormat(QbUtils.loadTree(tree as JsonTree), config) ?? '';
  } catch {
    // The value comes from the URL; one the config cannot read shows no text rather than breaking Explore.
    return '';
  }
};

/**
 * In AI mode the Custom Properties filter waits in "More filters" until it is
 * opened or applied; classic mode always keeps it on the bar.
 */
export const isCustomPropertyFilterOnBar = ({
  isAiMode,
  hasValue,
  isOpen,
}: {
  isAiMode: boolean;
  hasValue: boolean;
  isOpen: boolean;
}): boolean => !isAiMode || hasValue || isOpen;
