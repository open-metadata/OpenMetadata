/*
 *  Copyright 2023 Collate.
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
import {
  cloneDeep,
  groupBy,
  isEmpty,
  isUndefined,
  toLower,
  uniq,
  uniqBy,
} from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import { FC, lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  HIGHLIGHTED_ROW_SELECTOR,
  TABLE_SCROLL_VALUE,
} from '../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_CONTAINER_DATA_MODEL_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../constants/TableKeys.constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  Column,
  Container,
  TagLabel,
} from '../../../generated/entity/data/container';
import { TagSource } from '../../../generated/type/tagLabel';
import { useFqn } from '../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../hooks/useFqnDeepLink';
import { useScrollToElement } from '../../../hooks/useScrollToElement';
import { useTreeTagFilter } from '../../../hooks/useTreeTagFilter';
import {
  updateContainerColumnDescription,
  updateContainerColumnTags,
} from '../../../utils/ContainerDetailPureUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
  renderHighlightedText,
  searchInColumns,
} from '../../../utils/EntitySearchUtils';
import { getEntityDetailsUrl } from '../../../utils/RouterUtils';
import { columnFilterIcon } from '../../../utils/TableColumn.util';
import {
  getAllRowKeysByKeyName,
  getHighlightedRowClassName,
  pruneEmptyChildren,
} from '../../../utils/TablePureUtils';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import { getTableExpandableConfig } from '../../../utils/TableUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import CopyButton from '../../common/CopyButton/CopyButton';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { ColumnsType } from '../../common/Table/Table.interface';
import Table from '../../common/Table/TableV2';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../Database/TableDescription/TableDescription.component';
import TableTags from '../../Database/TableTags/TableTags.component';
import { ContainerDataModelProps } from './ContainerDataModel.interface';
const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import('../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor').then(
      (m) => ({ default: m.ModalWithMarkdownEditor })
    )
  )
);

const ContainerDataModel: FC<ContainerDataModelProps> = ({
  dataModel,
  hasDescriptionEditAccess,
  hasTagEditAccess,
  hasGlossaryTermEditAccess,
  isReadOnly,
  onUpdate,
  entityFqn,
}) => {
  const { t } = useTranslation();
  const { openColumnDetailPanel, selectedColumn, setDisplayedColumns } =
    useGenericContext<Container>();

  const [editContainerColumnDescription, setEditContainerColumnDescription] =
    useState<Column>();
  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);
  const [searchText, setSearchText] = useState('');

  const schema = useMemo(
    () => pruneEmptyChildren(dataModel?.columns ?? []),
    [dataModel?.columns]
  );

  const { columnFqn: columnPart, fqn } = useFqn({
    type: EntityType.CONTAINER,
  });
  useFqnDeepLink({
    data: dataModel?.columns || [],
    columnPart,
    fqn,
    setExpandedRowKeys: setExpandedRowKeys,
    openColumnDetailPanel,
    selectedColumn: selectedColumn as Column | null,
  });

  useScrollToElement(
    HIGHLIGHTED_ROW_SELECTOR,
    Boolean(fqn && schema.length > 0)
  );

  const getRowClassName = useCallback(
    (record: Column) => getHighlightedRowClassName(record, fqn),
    [fqn]
  );

  const handleFieldTagsChange = useCallback(
    async (selectedTags: EntityTags[], editColumnTag: Column) => {
      if (selectedTags && editColumnTag) {
        const containerDataModel = cloneDeep(dataModel);

        updateContainerColumnTags(
          containerDataModel?.columns,
          editColumnTag.fullyQualifiedName ?? '',
          selectedTags
        );

        await onUpdate(containerDataModel);
      }
    },
    [dataModel, onUpdate]
  );

  const handleContainerColumnDescriptionChange = async (
    updatedDescription: string
  ) => {
    if (!isUndefined(editContainerColumnDescription)) {
      const containerDataModel = cloneDeep(dataModel);
      updateContainerColumnDescription(
        containerDataModel?.columns,
        editContainerColumnDescription.fullyQualifiedName ?? '',
        updatedDescription
      );
      await onUpdate(containerDataModel);
    }
    setEditContainerColumnDescription(undefined);
  };

  const handleColumnClick = useCallback(
    (column: Column, event: React.MouseEvent) => {
      const target = event.target as HTMLElement;
      const isExpandIcon = target.closest('.table-expand-icon') !== null;
      const isButton = target.closest('button') !== null;

      if (!isExpandIcon && !isButton) {
        openColumnDetailPanel(column);
      }
    },
    [openColumnDetailPanel]
  );

  const tagFilter = useMemo(() => {
    const tags = getAllTags(schema);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [schema]);

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(schema);

  const searchedData = useMemo(
    () =>
      searchText ? searchInColumns(filteredData, searchText) : filteredData,
    [filteredData, searchText]
  );

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(searchedData);
  }, [searchedData, setDisplayedColumns]);

  // Merge rather than replace so rows the user (or a deep link) expanded stay open.
  useEffect(() => {
    if (searchText) {
      setExpandedRowKeys((prev) =>
        uniq([
          ...prev,
          ...getAllRowKeysByKeyName(searchedData, 'fullyQualifiedName'),
        ])
      );
    }
  }, [searchText, searchedData]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('message.find-in-table'),
      searchValue: searchText,
      onSearch: setSearchText,
    }),
    [searchText, t]
  );

  const columns: ColumnsType<Column> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        fixed: 'left',
        width: 300,
        className: 'cursor-pointer',
        onCell: (record: Column) => ({
          onClick: (event: React.MouseEvent) =>
            handleColumnClick(record, event),
          'data-testid': 'column-name-cell',
        }),
        render: (_, record: Column) => (
          <div
            className="d-inline-flex items-start gap-1 hover-icon-group flex-column"
            style={{ maxWidth: '80%' }}>
            <Tooltip
              arrow
              excludeTriggerFromTabOrder
              title={getEntityName(record)}
              triggerClassName="tw:inline-flex">
              <Typography className="text-link-color">
                {renderHighlightedText(
                  highlightSearchText(getEntityName(record), searchText)
                )}
              </Typography>
            </Tooltip>
            {record.fullyQualifiedName && (
              <CopyButton
                className="hover-cell-icon"
                isDisabled={!record.fullyQualifiedName}
                size="xs"
                testId="copy-column-link-button"
                value={getEntityDetailsUrl(
                  EntityType.CONTAINER,
                  record.fullyQualifiedName ?? ''
                )}
              />
            )}
          </div>
        ),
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
              arrow
              excludeTriggerFromTabOrder
              title={toLower(dataTypeDisplay)}
              triggerClassName="tw:block tw:min-w-0">
              <Typography ellipsis className="cursor-pointer tw:text-primary">
                {highlightSearchArrayElement(
                  dataTypeDisplay ?? record.dataType,
                  searchText
                )}
              </Typography>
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
            entityFqn={entityFqn}
            entityType={EntityType.CONTAINER}
            hasEditPermission={hasDescriptionEditAccess}
            index={index}
            isReadOnly={isReadOnly}
            onClick={() => setEditContainerColumnDescription(record)}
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
            entityFqn={entityFqn}
            entityType={EntityType.CONTAINER}
            handleTagSelection={handleFieldTagsChange}
            hasTagEditAccess={hasTagEditAccess}
            index={index}
            isReadOnly={isReadOnly}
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
            entityFqn={entityFqn}
            entityType={EntityType.CONTAINER}
            handleTagSelection={handleFieldTagsChange}
            hasTagEditAccess={hasGlossaryTermEditAccess}
            index={index}
            isReadOnly={isReadOnly}
            record={record}
            tags={tags}
            type={TagSource.Glossary}
          />
        ),
      },
    ],
    [
      isReadOnly,
      entityFqn,
      hasTagEditAccess,
      hasGlossaryTermEditAccess,
      hasDescriptionEditAccess,
      editContainerColumnDescription,
      getEntityName,
      handleFieldTagsChange,
      handleColumnClick,
      tagFilterState,
      searchText,
    ]
  );

  if (isEmpty(schema)) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder data-testid="no-data-placeholder" />
      </div>
    );
  }

  return (
    <>
      <Table
        className="align-table-filter-left"
        columns={columns}
        data-testid="container-data-model-table"
        dataSource={searchedData}
        defaultVisibleColumns={DEFAULT_CONTAINER_DATA_MODEL_VISIBLE_COLUMNS}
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
        rowClassName={getRowClassName}
        rowKey="fullyQualifiedName"
        scroll={TABLE_SCROLL_VALUE}
        searchProps={searchProps}
        size="small"
        staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
        onChange={handleTableChange}
      />
      {editContainerColumnDescription && (
        <EntityAttachmentProvider
          entityFqn={editContainerColumnDescription.fullyQualifiedName}
          entityType={EntityType.CONTAINER}>
          <ModalWithMarkdownEditor
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getEntityName(editContainerColumnDescription)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.column'),
            })}
            value={editContainerColumnDescription.description ?? ''}
            visible={Boolean(editContainerColumnDescription)}
            onCancel={() => setEditContainerColumnDescription(undefined)}
            onSave={handleContainerColumnDescriptionChange}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
};

export default ContainerDataModel;
