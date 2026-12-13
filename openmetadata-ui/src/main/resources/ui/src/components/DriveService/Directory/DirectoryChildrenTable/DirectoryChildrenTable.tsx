/*
 *  Copyright 2022 Collate.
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

import { Tooltip, Typography } from '@openmetadata/ui-core-components';
import { Assets } from '@openmetadata/ui-core-components/icons';
import { toLower } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import {
  Directory,
  EntityReference,
} from '../../../../generated/entity/data/directory';
import { useColumnSearch } from '../../../../hooks/useColumnSearch';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  highlightSearchText,
  renderHighlightedText,
} from '../../../../utils/EntitySearchUtils';
import { getColumnSorter } from '../../../../utils/EntitySortUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { descriptionTableObject } from '../../../../utils/TableColumn.util';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import RichTextEditorPreviewerNew from '../../../common/RichTextEditor/RichTextEditorPreviewNew';
import { ColumnsType } from '../../../common/Table/Table.interface';
import Table from '../../../common/Table/TableV2';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';

function DirectoryChildrenTable() {
  const { t } = useTranslation();
  const { data: containerData } = useGenericContext<Directory>();

  const { searchText, searchedData, searchProps } = useColumnSearch(
    containerData.children ?? []
  );

  const columns: ColumnsType<EntityReference> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: 'name',
        width: 300,
        key: 'name',
        sorter: getColumnSorter<EntityReference, 'name'>('name'),
        render: (_, record) => (
          <div className="d-inline-flex w-max-90">
            <Link
              className="break-word"
              data-testid="container-name"
              to={getEntityDetailsPath(
                record.type as EntityType,
                record.fullyQualifiedName ?? ''
              )}>
              {renderHighlightedText(
                highlightSearchText(getEntityName(record), searchText)
              )}
            </Link>
          </div>
        ),
      },
      {
        title: t('label.type'),
        dataIndex: 'type',
        width: 200,
        key: 'type',
        sorter: getColumnSorter<EntityReference, 'type'>('type'),
        render: (type, record) => (
          <Tooltip
            arrow
            excludeTriggerFromTabOrder
            title={toLower(type)}
            triggerClassName="tw:block tw:min-w-0">
            <Typography ellipsis className="cursor-pointer tw:text-primary">
              {type ?? record.type}
            </Typography>
          </Tooltip>
        ),
      },
      ...descriptionTableObject<EntityReference>({
        render: (text: string) => (
          <RichTextEditorPreviewerNew
            markdown={highlightSearchText(text, searchText)}
          />
        ),
      }),
    ],
    [searchText]
  );

  return (
    <Table
      columns={columns}
      data-testid="container-list-table"
      dataSource={searchedData}
      locale={{
        emptyText: searchText ? (
          <div className="tw:relative tw:min-h-70">
            <NoSearchResultsPlaceholder data-testid="search-error-placeholder" />
          </div>
        ) : (
          <div className="tw:relative tw:min-h-70">
            <NoDataPlaceholder
              icon={<Assets />}
              title={t('message.no-entity-data-available', {
                entity: t('label.file-plural'),
              })}
            />
          </div>
        ),
      }}
      pagination={false}
      rowKey="id"
      searchProps={searchProps}
      size="small"
    />
  );
}

export default DirectoryChildrenTable;
