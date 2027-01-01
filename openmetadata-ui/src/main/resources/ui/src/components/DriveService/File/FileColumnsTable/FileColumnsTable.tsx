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
import { Tooltip, Typography } from '@openmetadata/ui-core-components';
import {
  cloneDeep,
  groupBy,
  isEmpty,
  isUndefined,
  toLower,
  uniqBy,
} from 'lodash';
import { EntityTags, TagFilterOptions } from 'Models';
import { lazy, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { TABLE_SCROLL_VALUE } from '../../../../constants/Table.constants';
import {
  COMMON_STATIC_TABLE_VISIBLE_COLUMNS,
  DEFAULT_WORKSHEET_DATA_MODEL_VISIBLE_COLUMNS,
  TABLE_COLUMNS_KEYS,
} from '../../../../constants/TableKeys.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { File } from '../../../../generated/entity/data/file';
import { Column, TagSource } from '../../../../generated/entity/data/table';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { useColumnSearch } from '../../../../hooks/useColumnSearch';
import { useTreeTagFilter } from '../../../../hooks/useTreeTagFilter';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  highlightSearchArrayElement,
  highlightSearchText,
  renderHighlightedText,
} from '../../../../utils/EntitySearchUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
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
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import { EntityAttachmentProvider } from '../../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import { ColumnsType } from '../../../common/Table/Table.interface';
import Table from '../../../common/Table/TableV2';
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

function FileColumnsTable() {
  const { t } = useTranslation();
  const {
    data: fileDetails,
    permissions,
    onUpdate,
  } = useGenericContext<File>();

  const [editFileColumnDescription, setEditFileColumnDescription] =
    useState<Column>();

  const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([]);
  const deleted = fileDetails?.deleted;

  // Consumer via useGenericContext(). Original local names kept (used throughout this
  // file) but sourced from getDerivedPermissionFlags's prioritized flags instead of raw
  // (EditX || EditAll) && !deleted ORs — explicit-deny-wins fix (Task 6 Finding 1).
  const {
    canEditDescription: editDescriptionPermission,
    canEditGlossaryTerms: editGlossaryTermsPermission,
    canEditTags: editTagsPermission,
  } = useMemo(
    () => getDerivedPermissionFlags(permissions, deleted),
    [permissions, deleted]
  );

  // Original schema with empty children is required to maintain the integrity of the data and for
  // operations like updating tags and descriptions.
  const schema = fileDetails?.columns;
  // Prune empty children from schema to avoid rendering expandable icon for columns with empty children array
  const prunedChildrenSchema = useMemo(
    () => pruneEmptyChildren(schema ?? []),
    [schema]
  );

  const handleFileColumnTagChange = async (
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
      await onUpdate({ ...fileDetails, columns });
    }
  };

  const handleFileColumnDescriptionChange = async (
    updatedDescription: string
  ) => {
    if (!isUndefined(editFileColumnDescription) && !isUndefined(onUpdate)) {
      const columns = cloneDeep(schema);
      updateFieldDescription<Column>(
        editFileColumnDescription.fullyQualifiedName ?? '',
        updatedDescription,
        columns
      );
      await onUpdate({ ...fileDetails, columns });
      setEditFileColumnDescription(undefined);
    } else {
      setEditFileColumnDescription(undefined);
    }
  };

  const tagFilter = useMemo(() => {
    const tags = getAllTags(schema ?? []);

    return groupBy(uniqBy(tags, 'value'), (tag) => tag.source) as Record<
      TagSource,
      TagFilterOptions[]
    >;
  }, [schema]);

  const { tagFilterState, filteredData, handleTableChange } =
    useTreeTagFilter(prunedChildrenSchema);
  const { searchText, searchedData, searchProps } = useColumnSearch(
    filteredData,
    setExpandedRowKeys
  );

  const columns: ColumnsType<Column> = useMemo(
    () => [
      {
        title: t('label.name'),
        dataIndex: TABLE_COLUMNS_KEYS.NAME,
        key: TABLE_COLUMNS_KEYS.NAME,
        fixed: 'left',
        width: 300,
        render: (name: Column['name'], record: Column) => {
          const hasDisplayName = !isEmpty(record.displayName);
          // The display name leads when set; the column name stays as a secondary line.
          const nameLabel = (
            <Typography
              className="m-b-0 d-block break-word"
              color={hasDisplayName ? 'secondary' : undefined}
              data-testid="column-name"
              size={hasDisplayName ? 'text-xs' : undefined}>
              {renderHighlightedText(highlightSearchText(name, searchText))}
            </Typography>
          );

          return (
            <div
              className="d-inline-flex flex-column hover-icon-group"
              style={{ maxWidth: '80%' }}>
              <div className="d-inline-flex items-baseline">
                {prepareConstraintIcon({
                  columnName: name,
                  columnConstraint: record.constraint,
                })}
                {hasDisplayName ? (
                  <Typography
                    className="m-b-0 d-block break-word tw:text-primary"
                    data-testid="column-display-name">
                    {renderHighlightedText(
                      highlightSearchText(getEntityName(record), searchText)
                    )}
                  </Typography>
                ) : (
                  nameLabel
                )}
              </div>
              {hasDisplayName ? nameLabel : null}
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
            entityFqn={fileDetails?.fullyQualifiedName ?? ''}
            entityType={EntityType.FILE}
            hasEditPermission={editDescriptionPermission}
            index={index}
            isReadOnly={Boolean(deleted)}
            onClick={() => setEditFileColumnDescription(record)}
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
            entityFqn={fileDetails?.fullyQualifiedName ?? ''}
            entityType={EntityType.FILE}
            handleTagSelection={handleFileColumnTagChange}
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
            entityFqn={fileDetails?.fullyQualifiedName ?? ''}
            entityType={EntityType.FILE}
            handleTagSelection={handleFileColumnTagChange}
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
      fileDetails?.fullyQualifiedName,
      editDescriptionPermission,
      editGlossaryTermsPermission,
      editTagsPermission,
      editFileColumnDescription,
      getEntityName,
      handleFileColumnTagChange,
      searchText,
      tagFilterState,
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
        data-testid="file-columns-table"
        dataSource={searchedData}
        defaultVisibleColumns={DEFAULT_WORKSHEET_DATA_MODEL_VISIBLE_COLUMNS}
        expandable={{
          ...getTableExpandableConfig<Column>(),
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
      {editFileColumnDescription && (
        <EntityAttachmentProvider
          entityFqn={editFileColumnDescription.fullyQualifiedName}
          entityType={EntityType.FILE}>
          <ModalWithMarkdownEditor
            draftTarget={{
              entityType: EntityType.FILE,
              entityFqn: fileDetails?.fullyQualifiedName ?? '',
              fieldFqn: editFileColumnDescription.fullyQualifiedName,
            }}
            header={`${t('label.edit-entity', {
              entity: t('label.column'),
            })}: "${getEntityName(editFileColumnDescription)}"`}
            placeholder={t('label.enter-field-description', {
              field: t('label.column'),
            })}
            value={editFileColumnDescription.description ?? ''}
            visible={Boolean(editFileColumnDescription)}
            onCancel={() => setEditFileColumnDescription(undefined)}
            onSave={handleFileColumnDescriptionChange}
          />
        </EntityAttachmentProvider>
      )}
    </>
  );
}

export default FileColumnsTable;
