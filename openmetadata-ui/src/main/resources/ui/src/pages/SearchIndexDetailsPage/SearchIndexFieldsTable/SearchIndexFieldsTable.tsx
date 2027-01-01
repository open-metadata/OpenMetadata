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
  sortBy,
  toLower,
  uniqBy,
} from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ColumnsType,
  ExpandableConfig,
} from '../../../components/common/Table/Table.interface';

import withSuspenseFallback from '../../../components/AppRouter/withSuspenseFallback';
import CopyButton from '../../../components/common/CopyButton/CopyButton';
import NoSearchResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../../components/common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import Table from '../../../components/common/Table/TableV2';
import ToggleExpandButton from '../../../components/common/ToggleExpandButton/ToggleExpandButton';
import { useGenericContext } from '../../../components/Customization/GenericProvider/GenericContext';
import { ColumnFilter } from '../../../components/Database/ColumnFilter/ColumnFilter.component';
import TableDescription from '../../../components/Database/TableDescription/TableDescription.component';
import TableTags from '../../../components/Database/TableTags/TableTags.component';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import {
  HIGHLIGHTED_ROW_SELECTOR,
  TABLE_SCROLL_VALUE,
} from '../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_SEARCH_INDEX_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../constants/TableKeys.constants';
import { EntityType } from '../../../enums/entity.enum';
import {
  SearchIndex,
  SearchIndexField,
} from '../../../generated/entity/data/searchIndex';
import { TagSource } from '../../../generated/type/schema';
import { TagLabel } from '../../../generated/type/tagLabel';
import { useFqn } from '../../../hooks/useFqn';
import { useFqnDeepLink } from '../../../hooks/useFqnDeepLink';
import { useScrollToElement } from '../../../hooks/useScrollToElement';
import { useTreeTagFilter } from '../../../hooks/useTreeTagFilter';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
  renderHighlightedText,
} from '../../../utils/EntitySearchUtils';
import { columnSorter } from '../../../utils/EntitySortUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getEntityDetailsUrl } from '../../../utils/RouterUtils';
import { makeData } from '../../../utils/SearchIndexUtils';
import { columnFilterIcon } from '../../../utils/TableColumn.util';
import {
  getHighlightedRowClassName,
  searchInFields,
  updateFieldDescription,
  updateFieldTags,
} from '../../../utils/TablePureUtils';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import { getTableExpandableConfig } from '../../../utils/TableUtils';
import {
  SearchIndexCellRendered,
  SearchIndexFieldsTableProps,
} from './SearchIndexFieldsTable.interface';

const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import(
      '../../../components/Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor'
    ).then((m) => ({ default: m.ModalWithMarkdownEditor }))
  )
);

const SearchIndexFieldsTable = ({
  searchIndexFields,
  onUpdate,
  hasDescriptionEditAccess,
  hasTagEditAccess,
  hasGlossaryTermEditAccess,
  isReadOnly = false,
  entityFqn,
  fieldAllRowKeys,
}: SearchIndexFieldsTableProps) => {
  const { t } = useTranslation();
  const [editField, setEditField] = useState<{
    field: SearchIndexField;
    index: number;
  }>();
  const [searchText, setSearchText] = useState('');
  const [searchedFields, setSearchedFields] = useState<Array<SearchIndexField>>(
    []
  );
  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);

  const {
    openColumnDetailPanel,
    permissions,
    selectedColumn,
    setDisplayedColumns,
  } = useGenericContext<SearchIndex>();

  // Extract base FQN and column part from URL
  const { columnFqn: columnPart, fqn } = useFqn({
    type: EntityType.SEARCH_INDEX,
  });
  useFqnDeepLink({
    data: searchIndexFields,
    columnPart,
    fqn,
    setExpandedRowKeys: setExpandedRowKeys,
    openColumnDetailPanel,
    selectedColumn: selectedColumn as SearchIndexField | null,
  });

  // Scroll to highlighted row when fields are loaded
  useScrollToElement(
    HIGHLIGHTED_ROW_SELECTOR,
    Boolean(fqn && searchedFields?.length)
  );

  const getRowClassName = useCallback(
    (record: SearchIndexField) => getHighlightedRowClassName(record, fqn),
    [fqn]
  );

  const sortByOrdinalPosition = useMemo(
    () => sortBy(searchIndexFields, 'ordinalPosition'),
    [searchIndexFields]
  );

  const data = useMemo(() => makeData(searchedFields), [searchedFields]);

  const tagFilter = useMemo(() => {
    const tags = getAllTags(data ?? []);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [data]);

  const toggleExpandAll = useCallback(() => {
    if (expandedRowKeys.length < fieldAllRowKeys.length) {
      setExpandedRowKeys(fieldAllRowKeys);
    } else {
      setExpandedRowKeys([]);
    }
  }, [expandedRowKeys, fieldAllRowKeys]);

  const handleEditField = useCallback(
    (field: SearchIndexField, index: number) => {
      setEditField({ field, index });
    },
    []
  );
  const closeEditFieldModal = useCallback(() => {
    setEditField(undefined);
  }, []);

  const handleEditFieldChange = async (fieldDescription: string) => {
    if (!isUndefined(editField) && editField.field.fullyQualifiedName) {
      const fields = cloneDeep(searchIndexFields);
      updateFieldDescription<SearchIndexField>(
        editField.field.fullyQualifiedName,
        fieldDescription,
        fields
      );
      await onUpdate(fields);
      setEditField(undefined);
    } else {
      setEditField(undefined);
    }
  };

  const handleTagSelection = async (
    selectedTags: EntityTags[],
    editFieldTag: SearchIndexField
  ) => {
    if (selectedTags && editFieldTag) {
      const fields = cloneDeep(searchIndexFields);
      updateFieldTags<SearchIndexField>(
        editFieldTag.fullyQualifiedName ?? '',
        selectedTags,
        fields
      );
      await onUpdate(fields);
    }
  };

  const handleUpdate = useCallback(
    (field: SearchIndexField, index: number) => {
      handleEditField(field, index);
    },
    [handleEditField]
  );

  // Consumer via useGenericContext() (Task 8 rule 2). `hasViewAccess` is a
  // byte-for-byte match of the old `ViewAll || ViewBasic` bare OR — pure rename.
  const hasViewPermission = useMemo(
    () => getDerivedPermissionFlags(permissions).hasViewAccess,
    [permissions]
  );

  const handleFieldClick = useCallback(
    (field: SearchIndexField, event: React.MouseEvent) => {
      const target = event.target as HTMLElement;
      const isExpandIcon = target.closest('.table-expand-icon') !== null;
      const isButton = target.closest('button') !== null;

      if (!isExpandIcon && !isButton && hasViewPermission) {
        openColumnDetailPanel(field);
      }
    },
    [openColumnDetailPanel, hasViewPermission]
  );

  const renderDataTypeDisplay: SearchIndexCellRendered<
    SearchIndexField,
    'dataTypeDisplay'
  > = useCallback(
    (dataTypeDisplay, record) => {
      const displayValue = isEmpty(dataTypeDisplay)
        ? record.dataType
        : dataTypeDisplay;

      if (isEmpty(displayValue)) {
        return <>{NO_DATA_PLACEHOLDER}</>;
      }

      const shouldShowPlainText =
        isReadOnly || (displayValue && displayValue.length < 25 && !isReadOnly);

      return (
        <div data-testid={`${record.name}-data-type`}>
          {shouldShowPlainText ? (
            toLower(displayValue)
          ) : (
            <Tooltip
              arrow
              excludeTriggerFromTabOrder
              title={toLower(displayValue)}
              triggerClassName="tw:block tw:min-w-0">
              <Typography ellipsis className="cursor-pointer">
                {highlightSearchArrayElement(displayValue, searchText)}
              </Typography>
            </Tooltip>
          )}
        </div>
      );
    },
    [isReadOnly]
  );

  const renderDescription: SearchIndexCellRendered<
    SearchIndexField,
    'description'
  > = useCallback(
    (_, record, index) => (
      <TableDescription
        columnData={{
          fqn: record.fullyQualifiedName ?? '',
          field: highlightSearchText(record.description, searchText),
        }}
        entityFqn={entityFqn}
        entityType={EntityType.SEARCH_INDEX}
        hasEditPermission={hasDescriptionEditAccess}
        index={index}
        isReadOnly={isReadOnly}
        onClick={() => handleUpdate(record, index)}
      />
    ),
    [entityFqn, hasDescriptionEditAccess, isReadOnly, handleUpdate]
  );

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(data);

  const fields: ColumnsType<SearchIndexField> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        width: 220,
        fixed: 'left',
        sorter: columnSorter,
        className: 'cursor-pointer',
        onCell: (record: SearchIndexField) => ({
          onClick: (event: React.MouseEvent) => handleFieldClick(record, event),
          'data-testid': 'column-name-cell',
        }),
        render: (_, record: SearchIndexField) => (
          <div
            className="d-inline-flex items-start gap-1 hover-icon-group flex-column"
            style={{ maxWidth: '80%' }}>
            <span className="break-word text-link-color">
              {renderHighlightedText(
                highlightSearchText(getEntityName(record), searchText)
              )}
            </span>
            <CopyButton
              className="hover-cell-icon"
              isDisabled={!record.fullyQualifiedName}
              size="xs"
              testId="copy-field-link-button"
              value={getEntityDetailsUrl(
                EntityType.SEARCH_INDEX,
                record.fullyQualifiedName ?? ''
              )}
            />
          </div>
        ),
      },
      {
        title: t('label.type'),
        dataIndex: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        key: TABLE_COLUMNS_KEYS.DATA_TYPE_DISPLAY,
        ellipsis: true,
        width: 180,
        render: renderDataTypeDisplay,
      },
      {
        title: t('label.description'),
        dataIndex: TABLE_COLUMNS_KEYS.DESCRIPTION,
        key: TABLE_COLUMNS_KEYS.DESCRIPTION,
        width: 320,
        render: renderDescription,
      },
      {
        title: t('label.tag-plural'),
        dataIndex: TABLE_COLUMNS_KEYS.TAGS,
        key: TABLE_COLUMNS_KEYS.TAGS,
        width: 250,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Classification,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? null,
        render: (tags: TagLabel[], record: SearchIndexField, index: number) => (
          <TableTags<SearchIndexField>
            entityFqn={entityFqn}
            entityType={EntityType.SEARCH_INDEX}
            handleTagSelection={handleTagSelection}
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
        width: 250,
        filterIcon: columnFilterIcon,
        filters: tagFilter.Glossary,
        filterDropdown: ColumnFilter,
        filteredValue: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? null,
        render: (tags: TagLabel[], record: SearchIndexField, index: number) => (
          <TableTags<SearchIndexField>
            entityFqn={entityFqn}
            entityType={EntityType.SEARCH_INDEX}
            handleTagSelection={handleTagSelection}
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
      entityFqn,
      isReadOnly,
      hasTagEditAccess,
      hasGlossaryTermEditAccess,
      handleUpdate,
      handleTagSelection,
      renderDataTypeDisplay,
      renderDescription,
      tagFilter,
      handleFieldClick,
      hasViewPermission,
      tagFilterState,
    ]
  );

  const handleSearchAction = useCallback((searchValue: string) => {
    setSearchText(searchValue);
  }, []);

  const expandableConfig: ExpandableConfig<SearchIndexField> = useMemo(
    () => ({
      ...getTableExpandableConfig<SearchIndexField>(false, 'text-link-color'),
      rowExpandable: (record) => !isEmpty(record.children),
      expandedRowKeys,
      onExpand: (expanded, record) => {
        setExpandedRowKeys(
          expanded
            ? [...expandedRowKeys, record.fullyQualifiedName ?? '']
            : expandedRowKeys.filter((key) => key !== record.fullyQualifiedName)
        );
      },
    }),
    [expandedRowKeys]
  );

  useEffect(() => {
    if (searchText) {
      const searchFields = searchInFields<SearchIndexField>(
        sortByOrdinalPosition,
        searchText
      );
      setSearchedFields(searchFields);
      setExpandedRowKeys(fieldAllRowKeys);
    } else {
      setSearchedFields(sortByOrdinalPosition);
      setExpandedRowKeys([]);
    }
  }, [searchText]);

  useEffect(() => {
    if (!searchText) {
      setSearchedFields(sortByOrdinalPosition);
    }
  }, [searchIndexFields, sortByOrdinalPosition]);

  // Sync displayed columns with GenericProvider for ColumnDetailPanel navigation
  useEffect(() => {
    setDisplayedColumns(searchedFields);
  }, [searchedFields, setDisplayedColumns]);

  return (
    <>
      <Table
        className="align-table-filter-left"
        columns={fields}
        data-testid="search-index-fields-table"
        dataSource={filteredData}
        defaultVisibleColumns={DEFAULT_SEARCH_INDEX_VISIBLE_COLUMNS}
        expandable={expandableConfig}
        extraTableFilters={
          <ToggleExpandButton
            allRowKeys={fieldAllRowKeys}
            expandedRowKeys={expandedRowKeys}
            toggleExpandAll={toggleExpandAll}
          />
        }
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
        searchProps={{
          placeholder: `${t('message.find-in-table')}`,
          searchValue: searchText,
          typingInterval: 500,
          onSearch: handleSearchAction,
        }}
        size="middle"
        staticVisibleColumns={COMMON_STATIC_TABLE_VISIBLE_COLUMNS}
        onChange={handleTableChange}
      />
      {editField && (
        <EntityAttachmentProvider
          entityFqn={editField.field.fullyQualifiedName}
          entityType={EntityType.SEARCH_INDEX}>
          <ModalWithMarkdownEditor
            draftTarget={{
              entityType: EntityType.SEARCH_INDEX,
              entityFqn,
              fieldFqn: editField.field.fullyQualifiedName,
            }}
            header={`${t('label.edit-entity', {
              entity: t('label.field'),
            })}: "${getEntityName(editField.field)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.field'),
            })}
            value={editField.field.description as string}
            visible={Boolean(editField)}
            onCancel={closeEditFieldModal}
            onSave={handleEditFieldChange}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
};

export default SearchIndexFieldsTable;
