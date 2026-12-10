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
import { Column } from '../../../generated/entity/data/table';
import { Field } from '../../../generated/entity/data/topic';
import { CustomProperty } from '../../../generated/type/customProperty';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getCustomPropertyColumnKey } from '../../../utils/TablePureUtils';
import { ColumnsType } from '../../common/Table/Table.interface';
import {
  ColumnCustomPropertyCell,
  ColumnCustomPropertyCellProps,
} from './ColumnCustomPropertyCell';

/** One table column per custom property of a child type (table columns, topic schema fields). */
export const getCustomPropertyColumns = <T extends Column | Field>(
  properties: CustomProperty[],
  {
    canEdit,
    onExtensionUpdate,
  }: {
    canEdit: boolean;
    onExtensionUpdate: ColumnCustomPropertyCellProps<T>['onExtensionUpdate'];
  }
): ColumnsType<T> =>
  properties.map((property) => ({
    title: getEntityName(property),
    dataIndex: 'extension',
    key: getCustomPropertyColumnKey(property.name),
    width: 230,
    render: (_: T['extension'], record: T) => (
      <ColumnCustomPropertyCell<T>
        hasEditPermissions={canEdit}
        property={property}
        record={record}
        onExtensionUpdate={onExtensionUpdate}
      />
    ),
  }));
