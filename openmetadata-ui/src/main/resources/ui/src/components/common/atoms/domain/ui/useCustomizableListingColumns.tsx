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
import { AxiosError } from 'axios';
import { ReactNode, useCallback, useEffect, useMemo } from 'react';
import { COMMON_STATIC_TABLE_VISIBLE_COLUMNS } from '../../../../../constants/TableKeys.constants';
import { useIsRouteVisible } from '../../../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { EntityType } from '../../../../../enums/entity.enum';
import { DataProduct } from '../../../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../../../generated/entity/domains/domain';
import { useEntityTypeCustomProperties } from '../../../../../hooks/useEntityTypeCustomProperties';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import { getVisibleStatusColumns } from '../../../../../utils/EntityStatusUtils';
import { getCustomPropertyColumnKey } from '../../../../../utils/TablePureUtils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import { ColumnCustomPropertyCell } from '../../../../Database/SchemaTable/ColumnCustomPropertyCell';
import { ColumnDef } from '../../../EntityListingTable/EntityListingTable.interface';
import ColumnCustomizeDropdown from '../../../Table/ColumnCustomizeDropdown/ColumnCustomizeDropdown';
import { useColumnCustomization } from '../../../Table/useColumnCustomization';
import { withNestedLinkGuard } from './domainFieldRenderers';

interface UseCustomizableListingColumnsProps<T> {
  entityType: EntityType;
  /** Key of the saved choice in the user's preferences; renaming one resets every user's columns. */
  preferenceKey: string;
  entities: T[];
  /** The listing's own columns, all shown until the user hides one. */
  columns: ColumnDef[];
  renderCell: (entity: T, columnId: string) => ReactNode;
}

/** A listing's columns plus one, hidden at first, per custom property of its entity type. */
export const useCustomizableListingColumns = <T extends Domain | DataProduct>({
  entityType,
  preferenceKey,
  entities,
  columns,
  renderCell,
}: UseCustomizableListingColumnsProps<T>) => {
  const { customProperties, error } = useEntityTypeCustomProperties(entityType);

  // AI mode keeps the list mounted in the background, where the toast would show over another page.
  const isRouteVisible = useIsRouteVisible();

  useEffect(() => {
    if (error && isRouteVisible) {
      showErrorToast(error as AxiosError);
    }
  }, [error, isRouteVisible]);

  const customPropertyByColumn = useMemo(
    () =>
      new Map(
        customProperties.map((property) => [
          getCustomPropertyColumnKey(property.name),
          property,
        ])
      ),
    [customProperties]
  );
  const customizableColumns = useMemo(
    () => [
      ...columns.map(({ id, label }) => ({ key: id, title: label })),
      ...Array.from(customPropertyByColumn, ([key, property]) => ({
        key,
        title: getEntityName(property),
      })),
    ],
    [columns, customPropertyByColumn]
  );
  const defaultVisibleColumns = useMemo(
    () => columns.map(({ id }) => id),
    [columns]
  );

  const { visibleColumns: selectedColumns, customizeDropdownProps } =
    useColumnCustomization<T>({
      columns: customizableColumns,
      staticVisibleColumns: COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
      defaultVisibleColumns,
      entityKey: preferenceKey,
    });

  // Status is dropped after the choice is applied, so the menu and the saved choice do not vary by page of results.
  const visibleColumns = useMemo<ColumnDef[]>(
    () =>
      getVisibleStatusColumns(
        selectedColumns.map(({ key, title }) => ({
          id: String(key),
          label: String(title),
        })),
        entities
      ),
    [selectedColumns, entities]
  );

  const renderCustomizableCell = useCallback(
    (entity: T, columnId: string): ReactNode => {
      const property = customPropertyByColumn.get(columnId);

      return property
        ? withNestedLinkGuard(
            <div className="tw:w-50">
              <ColumnCustomPropertyCell property={property} record={entity} />
            </div>
          )
        : renderCell(entity, columnId);
    },
    [customPropertyByColumn, renderCell]
  );

  return {
    columns: visibleColumns,
    renderCell: renderCustomizableCell,
    columnCustomize: <ColumnCustomizeDropdown {...customizeDropdownProps} />,
  };
};
