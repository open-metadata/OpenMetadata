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
import { isEmpty } from 'lodash';
import { Column } from '../../../generated/entity/data/table';
import { TagFilterParams } from '../../../interface/table.interface';
import { getTagFilterParams } from '../../../utils/ChildFieldFilterUtils';
import { ColumnFilterItem } from '../../common/Table/Table.interface';

export interface SchemaColumnFilter {
  tags: string[];
  glossaryTerms: string[];
  missingDescription: boolean;
  dataTypes: string[];
}

export interface SchemaColumnFilterParams extends TagFilterParams {
  hasDescription?: boolean;
  dataTypes?: string;
}

/** Column search params for the active header filters; empty when none is set. */
export const getColumnFilterParams = ({
  tags,
  glossaryTerms,
  missingDescription,
  dataTypes,
}: SchemaColumnFilter): SchemaColumnFilterParams => ({
  ...getTagFilterParams({ tags, glossaryTerms }),
  ...(missingDescription ? { hasDescription: false } : {}),
  ...(isEmpty(dataTypes) ? {} : { dataTypes: dataTypes.join(',') }),
});

/** One filter option per distinct column data type, nested columns included. */
export const getDataTypeFilterOptions = (
  columns: Pick<Column, 'dataType' | 'children'>[]
): ColumnFilterItem[] => {
  const dataTypes = new Set<string>();
  const collect = (items: Pick<Column, 'dataType' | 'children'>[]) =>
    items.forEach(({ dataType, children }) => {
      if (dataType) {
        dataTypes.add(dataType);
      }
      collect(children ?? []);
    });
  collect(columns);

  return [...dataTypes].sort().map((dataType) => ({
    text: dataType,
    value: dataType,
  }));
};

/** The last page holding any of `total` rows; page 1 when there are none. */
export const getLastPage = (total: number, pageSize: number) =>
  Math.max(1, Math.ceil(total / pageSize));
