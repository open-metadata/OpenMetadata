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
import { Tooltip, Typography } from '@openmetadata/ui-core-components';
import {
  CheckCircle02,
  ChevronDown,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { startCase } from 'lodash';
import type { Column, RenderCellProps } from 'react-data-grid';
import CsvCellPreview from '../../components/common/EntityImport/CsvCellPreview/CsvCellPreview.component';
import {
  BulkActionOperation,
  BULK_ACTION_OPERATIONS,
} from '../../components/common/EntityImport/OperationCell/OperationCell.interface';
import RichTextEditorPreviewerV1 from '../../components/common/RichTextEditor/RichTextEditorPreviewerV1';
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import { EntityType } from '../../enums/entity.enum';
import {
  LabelType,
  Metric,
  TagSource,
} from '../../generated/entity/data/metric';
import { EntityReference } from '../../generated/entity/type';
import { Status } from '../../generated/type/csvImportResult';
import { CsvHeaderDocumentation } from '../../rest/csvAPI';
import { t } from '../i18next/LocalUtil';
import { COLUMNS_WIDTH, CSV_DISABLED_COLUMNS } from './CSVPureUtils';
import csvUtilsClassBase from './CSVUtilsClassBase';
import entityBulkEditConfigClassBase from './EntityBulkEditConfigClassBase';

export interface EditorProps {
  value: string;
  onChange: (value?: string) => void;
  onCancel: () => void;
  onComplete: (value?: string) => void;
}

// Per-row outcome the server writes into the import-result CSV `details` column
// (EntityCsv.ENTITY_UPDATED). The Import preview uses it to tell create from
// update without re-implementing matching on the client.
export const IMPORT_ENTITY_UPDATED_DETAIL = 'Entity updated';

// `details` of a row whose values already match the catalog (EntityCsv.ENTITY_UNCHANGED); the
// server skips it instead of re-applying it.
export const IMPORT_ENTITY_UNCHANGED_DETAIL = 'Entity unchanged';

// Per-row `status` the server writes when a row is skipped (EntityCsv.IMPORT_SKIPPED).
export const IMPORT_SKIPPED_STATUS = 'skipped';

export const IMPORT_OPERATION_COLUMN_KEY = '__importOperation';
export const CSV_CELL_STYLE_METADATA_KEY = '__csvCellStyleMetadata';

export type CsvCellStyleMetadata = Record<string, Record<string, string>>;

// Rows the server found unchanged are reported as "no change"; invalid rows are skipped.
export const IMPORT_OPERATIONS: BulkActionOperation[] = BULK_ACTION_OPERATIONS;

const CSV_SEPARATOR = ',';
const CSV_FIELD_SEPARATOR = ';';
const CSV_ENTITY_TYPE_SEPARATOR = ':';
const CSV_INTERNAL_ARRAY_SEPARATOR = '|';
const SYSTEM_CLASSIFICATION_TAG_PREFIXES = ['Certification', 'Tier'];

export const isSystemClassificationTagFqn = (tagFQN = '') =>
  SYSTEM_CLASSIFICATION_TAG_PREFIXES.some((classification) =>
    tagFQN.startsWith(`${classification}${FQN_SEPARATOR_CHAR}`)
  );

const getCsvColumnName = (column: string) =>
  (column.split('.').pop() ?? column).replace(/\*$/, '');

export const getCsvHeaderKey = (header: CsvHeaderDocumentation) =>
  header.required ? `${header.name}*` : header.name;

const getStringValue = (value: unknown) =>
  value === undefined || value === null ? '' : String(value);

const quoteCsvFieldValue = (value: string) =>
  value.includes(CSV_SEPARATOR) || value.includes(CSV_FIELD_SEPARATOR)
    ? `"${value}"`
    : value;

const quoteCsvFieldForSeparator = (value: string) =>
  value.includes(CSV_SEPARATOR) ? `"${value}"` : value;

const joinEntityReferences = (
  refs?: Array<Pick<EntityReference, 'fullyQualifiedName'>>
) =>
  refs?.length
    ? refs
        .map((ref) => ref.fullyQualifiedName)
        .filter(Boolean)
        .sort()
        .join(CSV_FIELD_SEPARATOR)
    : '';

const joinOwners = (owners?: Array<Pick<EntityReference, 'type' | 'name'>>) =>
  owners?.length
    ? owners
        .map((owner) =>
          [owner.type, owner.name]
            .filter(Boolean)
            .join(CSV_ENTITY_TYPE_SEPARATOR)
        )
        .filter(Boolean)
        .join(CSV_FIELD_SEPARATOR)
    : '';

type MetricTag = NonNullable<Metric['tags']>[number];

const isManualMetricClassificationTag = (tag: MetricTag) =>
  tag.source === TagSource.Classification &&
  tag.labelType !== LabelType.Derived;

const isManualMetricTierTag = (tag: MetricTag) =>
  isManualMetricClassificationTag(tag) &&
  tag.tagFQN.startsWith(`Tier${FQN_SEPARATOR_CHAR}`);

const isManualMetricEditableTag = (tag: MetricTag) =>
  isManualMetricClassificationTag(tag) &&
  !isSystemClassificationTagFqn(tag.tagFQN);

const joinMetricTags = (metric: Metric, source: TagSource) =>
  metric.tags?.length
    ? metric.tags
        .filter((tag) => {
          if (source === TagSource.Classification) {
            return isManualMetricEditableTag(tag);
          }

          return tag.source === TagSource.Glossary;
        })
        .map((tag) => tag.tagFQN)
        .join(CSV_FIELD_SEPARATOR)
    : '';

const joinMetricTiers = (metric: Metric) =>
  metric.tags?.length
    ? metric.tags
        .filter(isManualMetricTierTag)
        .map((tag) => tag.tagFQN)
        .join(CSV_FIELD_SEPARATOR)
    : '';

const setCsvCellStyleMetadata = (
  metadata: CsvCellStyleMetadata,
  column: string,
  value: string,
  color?: string
) => {
  if (!value || !color) {
    return;
  }

  metadata[column] = {
    ...(metadata[column] ?? {}),
    [value]: color,
  };
};

const getMetricCsvCellStyleMetadata = (metric: Metric) => {
  const metadata: CsvCellStyleMetadata = {};

  metric.tags?.forEach((tag) => {
    const color = tag.style?.color;

    if (isManualMetricEditableTag(tag)) {
      setCsvCellStyleMetadata(metadata, 'tags', tag.tagFQN, color);
    }

    if (tag.source === TagSource.Glossary) {
      setCsvCellStyleMetadata(metadata, 'glossaryTerms', tag.tagFQN, color);
    }

    if (isManualMetricTierTag(tag)) {
      setCsvCellStyleMetadata(metadata, 'tiers', tag.tagFQN, color);
    }
  });

  return metadata;
};

export const getCsvCellStyleMetadata = (row?: Record<string, string>) => {
  const rawMetadata = row?.[CSV_CELL_STYLE_METADATA_KEY];

  if (!rawMetadata) {
    return undefined;
  }

  try {
    return JSON.parse(rawMetadata) as CsvCellStyleMetadata;
  } catch {
    return undefined;
  }
};

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const formatMetricExtensionMap = (value: Record<string, unknown>) => {
  if ('type' in value && 'fullyQualifiedName' in value) {
    return `${getStringValue(
      value.type
    )}${CSV_ENTITY_TYPE_SEPARATOR}${getStringValue(value.fullyQualifiedName)}`;
  }

  if ('start' in value && 'end' in value) {
    return `${getStringValue(
      value.start
    )}${CSV_ENTITY_TYPE_SEPARATOR}${getStringValue(value.end)}`;
  }

  if (Array.isArray(value.columns) && Array.isArray(value.rows)) {
    const columns = value.columns.map(getStringValue);
    const rows = value.rows.filter(isRecord);

    return rows
      .map((row) =>
        columns
          .map((column) =>
            quoteCsvFieldForSeparator(getStringValue(row[column]))
          )
          .join(CSV_SEPARATOR)
      )
      .join(CSV_INTERNAL_ARRAY_SEPARATOR);
  }

  return String(value);
};

const formatMetricExtensionValue = (value: unknown): string => {
  if (Array.isArray(value)) {
    if (!value.length) {
      return '';
    }

    return value
      .map((item) =>
        isRecord(item) ? formatMetricExtensionMap(item) : getStringValue(item)
      )
      .join(CSV_INTERNAL_ARRAY_SEPARATOR);
  }

  if (isRecord(value)) {
    return formatMetricExtensionMap(value);
  }

  return getStringValue(value);
};

const formatMetricExtension = (extension: unknown) => {
  if (!isRecord(extension)) {
    return '';
  }

  return Object.entries(extension)
    .map(([key, value]) => ({
      key,
      value: formatMetricExtensionValue(value),
    }))
    .filter(({ value }) => value.trim())
    .map(({ key, value }) =>
      quoteCsvFieldValue(`${key}${CSV_ENTITY_TYPE_SEPARATOR}${value}`)
    )
    .join(CSV_FIELD_SEPARATOR);
};

// Column -> accessor, rather than a 19-case switch: the dispatch is pure data,
// and a lookup keeps the cyclomatic complexity flat as columns are added.
// A Map rather than an object literal: `columnName` comes from the server's
// CsvHeaderDocumentation, and a plain object resolves inherited keys, so a
// header named `toString` would return a function and be called.
const METRIC_CSV_VALUE_BY_COLUMN = new Map<
  string,
  (metric: Metric) => string | undefined
>([
  ['name', (metric: Metric) => metric.name],
  ['displayName', (metric: Metric) => metric.displayName],
  ['description', (metric: Metric) => metric.description],
  ['metricType', (metric: Metric) => metric.metricType],
  ['unitOfMeasurement', (metric: Metric) => metric.unitOfMeasurement],
  [
    'customUnitOfMeasurement',
    (metric: Metric) => metric.customUnitOfMeasurement,
  ],
  ['granularity', (metric: Metric) => metric.granularity],
  ['expressionLanguage', (metric: Metric) => metric.metricExpression?.language],
  ['expressionCode', (metric: Metric) => metric.metricExpression?.code],
  [
    'relatedMetrics',
    (metric: Metric) => joinEntityReferences(metric.relatedMetrics),
  ],
  [
    'tags',
    (metric: Metric) => joinMetricTags(metric, TagSource.Classification),
  ],
  [
    'glossaryTerms',
    (metric: Metric) => joinMetricTags(metric, TagSource.Glossary),
  ],
  ['tiers', (metric: Metric) => joinMetricTiers(metric)],
  ['owners', (metric: Metric) => joinOwners(metric.owners)],
  ['reviewers', (metric: Metric) => joinOwners(metric.reviewers)],
  ['domains', (metric: Metric) => joinEntityReferences(metric.domains)],
  [
    'dataProducts',
    (metric: Metric) => joinEntityReferences(metric.dataProducts),
  ],
  ['entityStatus', (metric: Metric) => metric.entityStatus],
  ['extension', (metric: Metric) => formatMetricExtension(metric.extension)],
  // Bulk edit posts every column back, so a column missing here is sent empty and the import
  // clears it — that is how a description-only edit detached metrics from parent and group.
  ['parent', (metric: Metric) => metric.parent?.fullyQualifiedName],
  ['experts', (metric: Metric) => joinEntityReferences(metric.experts)],
  ['metricGroup', (metric: Metric) => metric.metricGroup?.fullyQualifiedName],
]);

const getMetricCsvValue = (metric: Metric, columnName: string) => {
  const accessor = METRIC_CSV_VALUE_BY_COLUMN.get(columnName);

  // An unknown column yields '', but a known column keeps its own undefined —
  // the switch returned the raw property, and callers distinguish the two.
  return accessor ? accessor(metric) : '';
};

export const getMetricCsvRowsFromMetrics = (
  metrics: Metric[],
  headers: CsvHeaderDocumentation[]
) =>
  metrics.map((metric, index) => {
    const metadata = getMetricCsvCellStyleMetadata(metric);
    const rowSeed: Record<string, string> = {
      id: metric.id ?? `${index}`,
    };

    if (Object.keys(metadata).length) {
      rowSeed[CSV_CELL_STYLE_METADATA_KEY] = JSON.stringify(metadata);
    }

    return headers.reduce<Record<string, string>>((row, header) => {
      row[getCsvHeaderKey(header)] = getStringValue(
        getMetricCsvValue(metric, header.name)
      );

      return row;
    }, rowSeed);
  });

export const isMetricBulkEditHiddenColumn = (
  column: string,
  entityType: EntityType,
  isBulkEdit: boolean
) => {
  const config = entityBulkEditConfigClassBase.getConfig(entityType);
  const columnName = getCsvColumnName(column);

  return Boolean(
    config &&
      (config.hiddenColumns.includes(columnName) ||
        (isBulkEdit && config.bulkEditHiddenColumns.includes(columnName)))
  );
};

const statusRenderer = (value: Status) => {
  // A row with no status is a note, such as a bulk-import version's count of rows not listed.
  if (!value) {
    return null;
  }

  return value === Status.Failure ? (
    <XCircle
      className="m-t-xss tw:text-utility-error-600"
      data-testid="failure-badge"
      size={16}
    />
  ) : (
    <CheckCircle02
      className="m-t-xss tw:text-utility-green-500"
      data-testid="success-badge"
      size={16}
    />
  );
};

const getSelectCellDisplayValue = (column: string, value: string) => {
  if (column === 'tiers') {
    return value.split('.').pop() ?? value;
  }

  return value;
};

const renderBulkEditSelectCell = (column: string, value: string) => (
  <span className="bulk-edit-select-cell">
    <span className="bulk-edit-select-cell-value">
      {getSelectCellDisplayValue(column, value) || '-'}
    </span>
    <ChevronDown className="bulk-edit-select-cell-icon" size={14} />
  </span>
);

// The two grouped case-lists below are pure membership tests; hoisting them out
// of the switch keeps this dispatch flat as columns are added.
const CSV_REFERENCE_PREVIEW_COLUMNS = new Set([
  'owners',
  'owner',
  'reviewers',
  'tags',
  'glossaryTerms',
  'relatedTerms',
  'domains',
  'dataProducts',
  'relatedMetrics',
]);

const CSV_SELECT_AFFORDANCE_COLUMNS = new Set([
  'metricType',
  'unitOfMeasurement',
  'granularity',
  'entityStatus',
  'tiers',
]);

const renderExpressionCodeCell = (
  value: string,
  row?: Record<string, string>
) => {
  const language = String(row?.expressionLanguage ?? '');
  const firstLine = value.split('\n').find((line) => line.trim()) ?? '';
  const snippet =
    firstLine.length > 80 ? `${firstLine.slice(0, 80)}\u2026` : firstLine;

  return value ? (
    <span className="bulk-edit-code-preview">
      {language && (
        <span className={`bulk-edit-code-lang-pill ${language.toLowerCase()}`}>
          {language}
        </span>
      )}
      <span className="bulk-edit-code-snippet">{snippet}</span>
    </span>
  ) : (
    value
  );
};

const renderDescriptionCell = (value: string, usePlainText?: boolean) => {
  if (usePlainText) {
    return value;
  }

  return (
    <RichTextEditorPreviewerV1
      enableSeeMoreVariant={false}
      markdown={value}
      reducePreviewLineClass="max-one-line"
    />
  );
};

const renderParameterValuesCell = (value: string) =>
  value ? (
    <Tooltip
      containerClassName="tw:max-w-sm tw:break-all"
      placement="top"
      title={value}>
      <span className="tw:block tw:truncate">{value}</span>
    </Tooltip>
  ) : (
    value
  );

const renderExtensionCell = (column: string, value: string) =>
  value ? (
    <CsvCellPreview column={column} value={value} />
  ) : (
    <span className="bulk-edit-custom-property-placeholder">
      {t('label.add-entity', {
        entity: t('label.custom-property-plural').toLowerCase(),
      })}
    </span>
  );

export const renderColumnDataEditor = (
  column: string,
  recordData: {
    value: string;
    data: {
      details: string;
      glossaryStatus: string;
      row?: Record<string, string>;
    };
  },
  options: {
    showSelectAffordance?: boolean;
    usePlainTextDescription?: boolean;
  } = {}
) => {
  const {
    value,
    data: { glossaryStatus, row },
  } = recordData;

  if (CSV_REFERENCE_PREVIEW_COLUMNS.has(column)) {
    const itemStyles = getCsvCellStyleMetadata(row)?.[column];

    return (
      <CsvCellPreview column={column} itemStyles={itemStyles} value={value} />
    );
  }

  if (CSV_SELECT_AFFORDANCE_COLUMNS.has(column)) {
    return options.showSelectAffordance
      ? renderBulkEditSelectCell(column, value)
      : value;
  }

  switch (column) {
    case 'status':
      return statusRenderer(value as Status);
    case 'glossaryStatus':
      return <Typography>{glossaryStatus}</Typography>;
    case 'expressionCode':
      return renderExpressionCodeCell(value, row);
    case 'description':
      return renderDescriptionCell(value, options.usePlainTextDescription);
    case 'parameterValues':
      return renderParameterValuesCell(value);
    case 'extension':
      return renderExtensionCell(column, value);
    default:
      return value;
  }
};

// Column flags and cell class are pure derivations of the bulk-edit config;
// keeping them out of getColumnConfig leaves that function a plain assembler.
const getBulkEditColumnFlags = (
  colType: string,
  entityType: EntityType,
  isBulkEdit: boolean,
  useMetricRichGrid: boolean
) => {
  const bulkEditConfig = entityBulkEditConfigClassBase.getConfig(entityType);
  const isRichGrid = useMetricRichGrid && Boolean(bulkEditConfig?.richGrid);

  return {
    isRichGrid,
    isEnumColumn: isRichGrid && Boolean(bulkEditConfig?.enumColumns[colType]),
    isLockedColumn:
      isBulkEdit && Boolean(bulkEditConfig?.lockedColumns.includes(colType)),
    // Bulk edit uses the synchronous inline text editor for text columns. The
    // lazy (Suspense) text editor does not mount reliably in the bulk-edit
    // grid, leaving text cells non-editable for non-metric entities.
    shouldUsePlainTextEditor: isRichGrid || isBulkEdit,
  };
};

const getCsvColumnCellClass = (
  column: string,
  isLockedColumn: boolean,
  isEnumColumn: boolean
) =>
  `rdg-cell-${column.replaceAll(/[^a-zA-Z0-9-_]/g, '')}${
    isLockedColumn ? ' rdg-cell-locked' : ''
  }${isEnumColumn ? ' rdg-cell-select' : ''}`;

export const getColumnConfig = (
  column: string,
  entityType: EntityType,
  multipleOwner: {
    user: boolean;
    team: boolean;
  },
  editable = false,
  isBulkEdit = false,
  useMetricRichGrid = isBulkEdit,
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void
): Column<Record<string, string>> => {
  const colType = column.split('.').pop() ?? '';
  const { isRichGrid, isEnumColumn, isLockedColumn, shouldUsePlainTextEditor } =
    getBulkEditColumnFlags(colType, entityType, isBulkEdit, useMetricRichGrid);
  const columnDisplayName =
    isRichGrid && colType === 'extension'
      ? t('label.custom-property-plural')
      : startCase(column);
  const disabledColumns = isBulkEdit
    ? CSV_DISABLED_COLUMNS.includes(colType) || isLockedColumn
    : false;

  return {
    key: column,
    name: columnDisplayName,
    sortable: false,
    resizable: true,
    cellClass: () =>
      getCsvColumnCellClass(column, isLockedColumn, isEnumColumn),
    editable: editable ? !disabledColumns : false,
    renderEditCell: csvUtilsClassBase.getEditor(
      colType,
      entityType,
      multipleOwner,
      {
        usePlainTextEditor: shouldUsePlainTextEditor,
        onEditCellHeightChange,
      }
    ),
    renderCell: (data: RenderCellProps<Record<string, string>>) =>
      renderColumnDataEditor(
        colType,
        {
          value: String(data.row[column] ?? ''),
          data: { details: '', glossaryStatus: '', row: data.row },
        },
        {
          showSelectAffordance: isEnumColumn,
          usePlainTextDescription: shouldUsePlainTextEditor,
        }
      ),
    minWidth: COLUMNS_WIDTH[colType] ?? 180,
  } as Column<Record<string, string>>;
};

export const getEntityColumnsAndDataSourceFromCSV = (
  csv: string[][],
  entityType: EntityType,
  multipleOwner: {
    user: boolean;
    team: boolean;
  },
  cellEditable: boolean,
  isBulkEdit: boolean,
  useMetricRichGrid = isBulkEdit,
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void
) => {
  const [cols, ...rows] = csv;

  const columns =
    cols?.map((column) =>
      getColumnConfig(
        column,
        entityType,
        multipleOwner,
        cellEditable,
        isBulkEdit,
        useMetricRichGrid,
        onEditCellHeightChange
      )
    ) ?? [];

  const dataSource =
    rows.map((row, idx) => {
      return row.reduce(
        (acc: Record<string, string>, value: string, index: number) => {
          acc[cols[index]] = value;
          acc['id'] = idx + '';

          return acc;
        },
        {} as Record<string, string>
      );
    }) ?? [];

  return {
    columns,
    dataSource,
  };
};

export const getMetricColumnsAndDataSourceFromMetrics = (
  metrics: Metric[],
  headers: CsvHeaderDocumentation[],
  multipleOwner: {
    user: boolean;
    team: boolean;
  },
  cellEditable: boolean,
  isBulkEdit: boolean,
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void
) => ({
  columns: headers.map((header) =>
    getColumnConfig(
      getCsvHeaderKey(header),
      EntityType.METRIC,
      multipleOwner,
      cellEditable,
      isBulkEdit,
      isBulkEdit,
      onEditCellHeightChange
    )
  ),
  dataSource: getMetricCsvRowsFromMetrics(metrics, headers),
});

/**
 * Classify an import-result row into a catalog operation using the server's
 * authoritative `status` + `details` columns (no client-side name matching).
 */
export const getImportOperation = (
  row: Record<string, string>
): BulkActionOperation => {
  const status = String(row.status ?? '').toLowerCase();
  let operation: BulkActionOperation = 'CREATE';

  const details = String(row.details ?? '');
  if (status === Status.Failure || status === IMPORT_SKIPPED_STATUS) {
    operation = 'SKIP';
  } else if (details === IMPORT_ENTITY_UPDATED_DETAIL) {
    operation = 'UPDATE';
  } else if (details === IMPORT_ENTITY_UNCHANGED_DETAIL) {
    operation = 'NO_CHANGE';
  }

  return operation;
};

export const getImportOperationRowClass = (row: Record<string, string>) =>
  `bulk-edit-op-row-${getImportOperation(row).toLowerCase()}`;

export const getImportOperationSummary = (
  rows: Record<string, string>[]
): Record<BulkActionOperation, number> =>
  rows.reduce(
    (summary, row) => {
      summary[getImportOperation(row)] += 1;

      return summary;
    },
    {
      CREATE: 0,
      UPDATE: 0,
      NO_CHANGE: 0,
      SKIP: 0,
    } as Record<BulkActionOperation, number>
  );
