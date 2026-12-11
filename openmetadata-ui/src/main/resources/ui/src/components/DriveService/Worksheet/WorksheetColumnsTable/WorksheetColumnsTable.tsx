/*
 *  Copyright 2025 Collate.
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
import { Tooltip, Typography } from 'antd';
import { ColumnsType } from 'antd/lib/table';
import classNames from 'classnames';
import {
  cloneDeep,
  groupBy,
  isEmpty,
  isUndefined,
  toLower,
  uniqBy,
} from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import { lazy, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { TABLE_SCROLL_VALUE } from '../../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_WORKSHEET_DATA_MODEL_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../../constants/TableKeys.constants';
import { EntityType } from '../../../../enums/entity.enum';
import {
  Column,
  TagSource,
  Worksheet,
} from '../../../../generated/entity/data/worksheet';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { useColumnSearch } from '../../../../hooks/useColumnSearch';
import { useTreeTagFilter } from '../../../../hooks/useTreeTagFilter';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
} from '../../../../utils/EntitySearchUtils';
import { columnFilterIcon } from '../../../../utils/TableColumn.util';
import {
  pruneEmptyChildren,
  updateFieldDescription,
  updateFieldTags,
} from '../../../../utils/TablePureUtils';
import { getAllTags } from '../../../../utils/TableTags/TableTags.utils';
import {
  getTableExpandableConfig,
  prepareConstraintIcon,
} from '../../../../utils/TableUtils';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import CopyLinkButton from '../../../common/CopyLinkButton/CopyLinkButton';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import ErrorPlaceHolder from '../../../common/ErrorWithPlaceholder/ErrorPlaceHolder';
import Table from '../../../common/Table/Table';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../../Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../../Database/TableDescription/TableDescription.component';
import TableTags from '../../../Database/TableTags/TableTags.component';

const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import(
      '../../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor'
    ).then((m) => ({ default: m.ModalWithMarkdownEditor }))
  )
);

function WorksheetColumnsTable() {
  const { t } = useTranslation();
  const {
    data: worksheetDetails,
    permissions,
    onUpdate,
    openColumnDetailPanel,
    setDisplayedColumns,
  } = useGenericContext<Worksheet>();

  const [editWorksheetColumnDescription, setEditWorksheetColumnDescription] =
    useState<Column>();

  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);

  const {
    editDescriptionPermission,
    editGlossaryTermsPermission,
    editTagsPermission,
    deleted,
  } = useMemo(() => {
    const isDeleted = worksheetDetails?.deleted;

    return {
      editDescriptionPermission:
        (permissions.EditAll || permissions.EditDescription) && !isDeleted,
      editGlossaryTermsPermission:
        (permissions.EditAll || permissions.EditGlossaryTerms) && !isDeleted,
      editTagsPermission:
        (permissions.EditAll || permissions.EditTags) && !isDeleted,
      deleted: isDeleted,
    };
  }, [permissions, worksheetDetails]);

  const schema = useMemo(
    () => pruneEmptyChildren(worksheetDetails?.columns ?? []),
    [worksheetDetails?.columns]
  );

  const handleFieldClick = (field: Column) => {
    openColumnDetailPanel(field);
  };

  const handleWorksheetColumnTagChange = async (
    selectedTags: EntityTags[],
    editColumnTag: Column
  ) => {
    if (selectedTags && editColumnTag && !isUndefined(onUpdate)) {
      const columns = cloneDeep(schema);
      updateFieldTags<Column>(
        editColumnTag.fullyQualifiedName ?? '',
        selectedTags,
        columns
      );
      await onUpdate({ ...worksheetDetails, columns });
    }
  };

  const handleWorksheetColumnDescriptionChange = async (
    updatedDescription: string
  ) => {
    if (
      !isUndefined(editWorksheetColumnDescription) &&
      !isUndefined(onUpdate)
    ) {
      const columns = cloneDeep(schema);
      updateFieldDescription<Column>(
        editWorksheetColumnDescription.fullyQualifiedName ?? '',
        updatedDescription,
        columns
      );
      await onUpdate({ ...worksheetDetails, columns });
      setEditWorksheetColumnDescription(undefined);
    } else {
      setEditWorksheetColumnDescription(undefined);
    }
  };

  const tagFilter = useMemo(() => {
    const tags = getAllTags(schema);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [schema]);

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(schema);
  const { searchText, searchedData, searchProps } = useColumnSearch(
    filteredData,
    setExpandedRowKeys
  );

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(searchedData);
  }, [searchedData, setDisplayedColumns]);

  const columns: ColumnsType<Column> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        fixed: 'left',
        width: 300,
        onCell: (record: Column) => ({
          onClick: (event: React.MouseEvent) => {
            const target = event.target as HTMLElement;
            const isExpandIcon = target.closest('.table-expand-icon') !== null;
            const isButton = target.closest('button') !== null;

            if (!isExpandIcon && !isButton) {
              handleFieldClick(record);
            }
          },
          className: 'cursor-pointer',
          'data-testid': 'column-name-cell',
        }),
        render: (name: Column['name'], record: Column) => {
          const { displayName } = record;

          return (
            <div
              className="d-inline-flex flex-column hover-icon-group"
              style={{ maxWidth: '80%' }}>
              <div className="d-inline-flex items-baseline">
                {prepareConstraintIcon({
                  columnName: name,
                  columnConstraint: record.constraint,
                })}
                <Typography.Text
                  className={classNames(
                    'm-b-0 d-block break-word text-link-color'
                  )}
                  data-testid="column-name">
                  {highlightSearchArrayElement(name, searchText)}
                </Typography.Text>
                {record.fullyQualifiedName && (
                  <CopyLinkButton
                    entityType={EntityType.WORKSHEET}
                    fieldFqn={record.fullyQualifiedName}
                  />
                )}
              </div>
              {isEmpty(displayName) ? null : (
                <Typography.Text
                  className="m-b-0 d-block break-word"
                  data-testid="column-display-name">
                  {highlightSearchArrayElement(
                    getEntityName(record),
                    searchText
                  )}
                </Typography.Text>
              )}
            </div>
          );
        },
      },
      {
        title: t('label.type'),
        dataIndex: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        key: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        ellipsis: true,
        width: 220,
        render: (
          dataTypeDisplay: Column['dataTypeDisplay'],
          record: Column
        ) => {
          return (
            <Tooltip
              destroyTooltipOnHide
              overlayInnerStyle={{
                maxWidth: '420px',
                overflowWrap: 'break-word',
                textAlign: 'center',
              }}
              title={toLower(dataTypeDisplay)}>
              <Typography.Text ellipsis className="cursor-pointer">
                {highlightSearchArrayElement(
                  dataTypeDisplay ?? record.dataType,
                  searchText
                )}
              </Typography.Text>
            </Tooltip>
          );
        },
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 350,
        render: (_, record, index) => (
          <TableDescription
            columnData={{
              fqn: record.fullyQualifiedName ?? '',
              field: highlightSearchText(record.description, searchText),
            }}
            entityFqn={worksheetDetails.fullyQualifiedName ?? ''}
            entityType={EntityType.WORKSHEET}
            hasEditPermission={editDescriptionPermission}
            index={index}
            isReadOnly={Boolean(deleted)}
            onClick={() => setEditWorksheetColumnDescription(record)}
          />
        ),
      },
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 300,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Classification,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? null,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={worksheetDetails.fullyQualifiedName ?? ''}
            entityType={EntityType.WORKSHEET}
            handleTagSelection={handleWorksheetColumnTagChange}
            hasTagEditAccess={editTagsPermission}
            index={index}
            isReadOnly={Boolean(deleted)}
            record={record}
            tags={tags}
            type={TagSource.Classification}
          />
        ),
      },
      {
        title: t('label.glossary-term-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.GLOSSARY,
        width: 300,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? null,
        render: (tags: TagLabel[], record: Column, index: number) => (
          <TableTags<Column>
            entityFqn={worksheetDetails.fullyQualifiedName ?? ''}
            entityType={EntityType.WORKSHEET}
            handleTagSelection={handleWorksheetColumnTagChange}
            hasTagEditAccess={editGlossaryTermsPermission}
            index={index}
            isReadOnly={Boolean(deleted)}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
      },
    ],
    [
      deleted,
      worksheetDetails.fullyQualifiedName,
      editDescriptionPermission,
      editGlossaryTermsPermission,
      editTagsPermission,
      editWorksheetColumnDescription,
      getEntityName,
      handleWorksheetColumnTagChange,
      searchText,
      tagFilterState,
    ]
  );

  if (isEmpty(schema)) {
    return <ErrorPlaceHolder className="border-default border-radius-sm" />;
  }

  return (
    <>
      <Table
        className="align-table-filter-left"
        columns={columns}
        data-testid="worksheet-data-model-table"
        dataSource={searchedData}
        defaultVisibleColumns={DEFAULT_WORKSHEET_DATA_MODEL_VISIBLE_COLUMNS}
        expandable={{
          ...getTableExpandableConfig<Column>(false, 'text-link-color'),
          rowExpandable: (record) => !isEmpty(record.children),
          expandedRowKeys,
          onExpandedRowsChange: (keys) => setExpandedRowKeys(keys as string[]),
        }}
        locale={{
          emptyText: (
            <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
              <NoSearchResultsPlaceholder data-testid="search-error-placeholder" />
            </div>
          ),
        }}
        pagination={false}
        rowKey="fullyQualifiedName"
        scroll={TABLE_SCROLL_VALUE}
        searchProps={searchProps}
        size="small"
        staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
        onChange={handleTableChange}
      />
      {editWorksheetColumnDescription && (
        <EntityAttachmentProvider
          entityFqn={editWorksheetColumnDescription.fullyQualifiedName}
          entityType={EntityType.WORKSHEET}>
          <ModalWithMarkdownEditor
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getEntityName(editWorksheetColumnDescription)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.column'),
            })}
            value={editWorksheetColumnDescription.description ?? ''}
            visible={Boolean(editWorksheetColumnDescription)}
            onCancel={() => setEditWorksheetColumnDescription(undefined)}
            onSave={handleWorksheetColumnDescriptionChange}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
}

export default WorksheetColumnsTable;
