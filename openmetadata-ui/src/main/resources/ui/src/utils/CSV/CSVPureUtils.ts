/*
 *  Copyright 2024 Collate.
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
import { isEmpty, isString, isUndefined } from 'lodash';
import { parse, unparse } from 'papaparse';
import type { Column } from 'react-data-grid';
import type { TableTypePropertyValueType } from '../../components/common/CustomPropertyTable/CustomPropertyTable.interface';
import type {
  ExtensionDataProps,
  ExtensionDataTypes,
} from '../../components/Modals/ModalWithCustomProperty/ModalWithMarkdownEditor.interface';
import {
  HYPERLINK_TYPE_CUSTOM_PROPERTY,
  TABLE_TYPE_CUSTOM_PROPERTY,
} from '../../constants/CustomProperty.constants';
import { SEMICOLON_SPLITTER } from '../../constants/regex.constants';
import { EntityType } from '../../enums/entity.enum';
import {
  Config,
  CustomProperty,
  EntityReference,
  Type,
} from '../../generated/entity/type';
import type { Hyperlink } from '../../generated/type/customProperties/complexTypes';
import { removeOuterEscapes } from '../StringUtils';

export const COLUMNS_WIDTH: Record<string, number> = {
  description: 300,
  expressionCode: 420,
  operation: 160,
  tags: 260,
  glossaryTerms: 280,
  'entityType*': 230,
  arrayDataType: 210,
  dataTypeDisplay: 220,
  domains: 200,
  dataProducts: 200,
  fullyQualifiedName: 300,
  tiers: 120,
  status: 70,
  parameterValues: 300,
};

export const CSV_DISABLED_COLUMNS = [
  'name*',
  'operation',
  'testDefinition*',
  'entityFQN*',
  'testSuite',
];

// Columns whose values are semicolon-separated chips that wrap onto multiple
// lines; the row grows tall enough to show every chip for these.
export const CSV_CHIP_COLUMN_TYPES = new Set([
  'tags',
  'glossaryTerms',
  'relatedTerms',
  'domains',
  'dataProducts',
  'relatedMetrics',
  'owners',
  'owner',
  'reviewers',
  'extension',
]);

const CSV_GRID_BASE_ROW_HEIGHT = 44;
const CSV_CHIP_ROW_LINE_HEIGHT = 26;
const CSV_DEFAULT_CHIP_COLUMN_WIDTH = 200;
const CSV_CHIP_CELL_PADDING = 16;
const CSV_CHIP_GAP = 6;
const CSV_CHIP_HORIZONTAL_PADDING = 16;
const CSV_CHIP_MAX_WIDTH = 160;
const CSV_CHIP_CHAR_WIDTH = 6.5;
// Width reserved per line before wrapping. The chip width is only estimated from
// the label text, so it under-counts for values the estimate can't see — most
// notably owner/reviewer avatar chips (a ~24px avatar + gap) and wide glyphs.
// Reserving this margin biases a borderline row toward one extra (visible) line
// rather than packing too many chips and clipping the last one, since the RDG
// `.rdg-cell` clips overflow regardless of the inner container's `overflow`.
const CSV_CHIP_ROW_SAFETY_MARGIN = 20;

const getCsvColumnType = (key: string) =>
  key.replaceAll('*', '').split('.').pop() ?? '';

// Tag and glossary cells render the core tag chip: its label truncates at the
// core DEFAULT_TAG_MAX_WIDTH and the chip adds an icon, a gap and wider padding.
const CSV_TAG_CHIP_COLUMN_TYPES = new Set([
  'tags',
  'glossaryTerms',
  'relatedTerms',
]);
const CSV_TAG_CHIP_LABEL_MAX_WIDTH = 130;
const CSV_TAG_CHIP_CHROME_WIDTH = 34;

const getChipLabelWidth = (label: string, colType: string) =>
  CSV_TAG_CHIP_COLUMN_TYPES.has(colType)
    ? Math.min(
        CSV_TAG_CHIP_LABEL_MAX_WIDTH,
        label.length * CSV_CHIP_CHAR_WIDTH
      ) + CSV_TAG_CHIP_CHROME_WIDTH
    : Math.min(
        CSV_CHIP_MAX_WIDTH,
        label.length * CSV_CHIP_CHAR_WIDTH + CSV_CHIP_HORIZONTAL_PADDING
      );

// Greedy line packing that mirrors the flex-wrap chip layout: fit chips onto a
// line until the next one overflows the column's content width, then wrap.
const estimateChipRowLines = (
  items: string[],
  columnWidth: number,
  colType: string
) => {
  const availableWidth = Math.max(
    1,
    columnWidth - CSV_CHIP_CELL_PADDING - CSV_CHIP_ROW_SAFETY_MARGIN
  );
  let lines = 1;
  let lineWidth = 0;

  items.forEach((label) => {
    const chipWidth = getChipLabelWidth(label, colType);
    const projectedWidth =
      lineWidth === 0 ? chipWidth : lineWidth + CSV_CHIP_GAP + chipWidth;

    if (projectedWidth > availableWidth && lineWidth > 0) {
      lines += 1;
      lineWidth = chipWidth;
    } else {
      lineWidth = projectedWidth;
    }
  });

  return lines;
};

/**
 * Estimate the row height needed so every chip in the tallest chip column is
 * visible. Returns the base height for rows that have no wrapping chips, so it
 * can be passed directly as react-data-grid's `rowHeight` prop.
 */
export const getCsvGridRowHeight = (
  row: Record<string, string>,
  columns: readonly Column<Record<string, string>>[],
  baseRowHeight: number = CSV_GRID_BASE_ROW_HEIGHT
) => {
  const maxLines = columns.reduce((currentMax, column) => {
    const colType = getCsvColumnType(String(column.key));

    if (!CSV_CHIP_COLUMN_TYPES.has(colType)) {
      return currentMax;
    }

    const items = String(row[column.key] ?? '')
      .split(SEMICOLON_SPLITTER)
      .filter(Boolean);

    if (items.length <= 1) {
      return currentMax;
    }

    let columnWidth: number;
    if (typeof column.width === 'number') {
      columnWidth = column.width;
    } else if (typeof column.minWidth === 'number') {
      columnWidth = column.minWidth;
    } else {
      columnWidth = CSV_DEFAULT_CHIP_COLUMN_WIDTH;
    }

    return Math.max(
      currentMax,
      estimateChipRowLines(items, columnWidth, colType)
    );
  }, 1);

  return baseRowHeight + (maxLines - 1) * CSV_CHIP_ROW_LINE_HEIGHT;
};

// A hyperlink cell is its URL, then optionally `|` and its display text, as the server writes and
// reads it (ADR:2026-12-04-a-csv-writes-a-hyperlink-as-its-url-then-its-display-text). A URL holds
// no raw `|`, so the first one ends it.
const parseHyperlinkCell = (value: string): Hyperlink => {
  const separator = value.indexOf('|');
  const url = (separator < 0 ? value : value.slice(0, separator)).trim();
  const displayText = separator < 0 ? '' : value.slice(separator + 1);

  return displayText.trim() ? { url, displayText } : { url };
};

// A string is already a cell: the bulk-edit editor keeps what is typed, so a typed `|` survives.
export const formatHyperlinkCell = (value: ExtensionDataTypes) => {
  if (isString(value)) {
    return value;
  }

  const { url = '', displayText } = value as Hyperlink;

  return displayText?.trim() ? `${url}|${displayText}` : url;
};

const formatTableCell = (value: ExtensionDataTypes) => {
  const tableTypeValue = value as TableTypePropertyValueType;

  const columns = tableTypeValue?.columns ?? [];
  const rows = tableTypeValue?.rows ?? [];

  const rowStringList = rows.map((row) => {
    return columns
      .map((column) => {
        const cellValue = row[column] ?? '';

        return cellValue.includes(',') ? `"${cellValue}"` : cellValue;
      })
      .join(',');
  });

  return `${rowStringList.join('|')}`;
};

const convertCustomPropertyStringToValueExtensionBasedOnType = (
  value: string,
  customProperty?: CustomProperty
) => {
  switch (customProperty?.propertyType.name) {
    case 'entityReference': {
      const entity = value.split(':');

      return {
        type: entity[0],
        fullyQualifiedName: entity[1],
        name: removeOuterEscapes(entity[1]),
      } as EntityReference;
    }

    case 'entityReferenceList': {
      const values = value.split('|');

      return values.map((entity) => {
        const [key, itemValue] = entity.split(':');

        return {
          type: key,
          fullyQualifiedName: itemValue,
          name: removeOuterEscapes(itemValue),
        } as EntityReference;
      });
    }

    case 'enum': {
      if (value.includes('|')) {
        return value.split('|');
      } else {
        return [value];
      }
    }

    case HYPERLINK_TYPE_CUSTOM_PROPERTY:
      return parseHyperlinkCell(value);

    case 'timeInterval': {
      const [start, end] = value.split(':');

      return {
        start: Number(start),
        end: Number(end),
      };
    }

    case TABLE_TYPE_CUSTOM_PROPERTY: {
      const columns =
        (customProperty?.customPropertyConfig?.config as Config)?.columns ?? [];

      const rowStringList = value.split('|');

      const rows = rowStringList.map((row) => {
        const preprocessedInput = row.replaceAll(/"([^"]*)"/g, (_, p1) => {
          return `${p1.replaceAll(/,/g, '__COMMA__')}`;
        });

        const rowValues = preprocessedInput.split(',');

        return columns.reduce((acc: Record<string, string>, column, index) => {
          acc[column] = rowValues[index].replaceAll('__COMMA__', ',');

          return acc;
        }, {} as Record<string, string>);
      });

      return {
        columns: columns,
        rows: rows,
      };
    }

    default:
      return value;
  }
};

const convertCustomPropertyValueExtensionToStringBasedOnType = (
  value: ExtensionDataTypes,
  customProperty: CustomProperty
) => {
  switch (customProperty.propertyType.name) {
    case 'entityReference': {
      const entity = value as EntityReference;

      return `${entity.type}:${entity.fullyQualifiedName ?? ''}`;
    }

    case 'entityReferenceList': {
      let stringList = '';
      const values = value as unknown as EntityReference[];
      values.forEach((item, index) => {
        stringList += `${item.type}:${item.fullyQualifiedName ?? ''}${
          index + 1 === values.length ? '' : '|'
        }`;
      });

      return stringList;
    }
    case 'enum':
      return (value as unknown as string[]).map((item) => item).join('|');

    case HYPERLINK_TYPE_CUSTOM_PROPERTY:
      return formatHyperlinkCell(value);

    case 'timeInterval': {
      const interval = value as unknown as { start: string; end: string };

      return `${interval.start}:${interval.end}`;
    }

    case TABLE_TYPE_CUSTOM_PROPERTY:
      return formatTableCell(value);

    default:
      return typeof value === 'object' ? JSON.stringify(value) : String(value);
  }
};

// Mirrors CsvUtil.java: a formula trigger, possibly behind leading quotes (e.g. "=x", "'=x").
export const FORMULA_LIKE = /^'*[=+\-@\t\r]/;
const isFormulaLike = (value: string) => FORMULA_LIKE.test(value);

// Prefix cells a spreadsheet would evaluate (e.g. "=HYPERLINK(..)") the way the server export does.
export const neutralizeFormula = (value: string) =>
  isFormulaLike(value) ? `'${value}` : value;

// Undo neutralizeFormula, so the grid shows the stored value.
export const restoreFormula = (value: string) =>
  value.startsWith("'") && isFormulaLike(value.slice(1))
    ? value.slice(1)
    : value;

export const getCSVStringFromColumnsAndDataSource = (
  columns: Array<Pick<Column<unknown>, 'key'>>,
  dataSource: Record<string, string>[]
) => {
  const fieldNames = columns.map((c) => c.key);

  const data = dataSource.map((row) =>
    Object.fromEntries(
      fieldNames.map((key) => {
        const value = neutralizeFormula(String(row[key] ?? ''));

        return [key, value];
      })
    )
  );

  return unparse(data, {
    columns: fieldNames,
    header: true,
    newline: '\n',
  });
};

export const convertCustomPropertyStringToEntityExtension = (
  value: string,
  customPropertyType?: Type
) => {
  if (isUndefined(customPropertyType)) {
    return {};
  }

  const customPropertiesMapByName: Record<string, CustomProperty> = {};

  customPropertyType.customProperties?.forEach(
    (cp) => (customPropertiesMapByName[cp.name] = cp)
  );

  const pairs = value.split(SEMICOLON_SPLITTER);

  const result: ExtensionDataProps = {};

  pairs.forEach((pair) => {
    const cleanedText = removeOuterEscapes(pair);

    const [propertyName, ...propertyValueParts] = cleanedText.split(':');
    const propertyValue = propertyValueParts.join(':').trim();

    const trimmedPropertyName = propertyName.trim();

    if (trimmedPropertyName && propertyValue) {
      result[trimmedPropertyName] =
        convertCustomPropertyStringToValueExtensionBasedOnType(
          propertyValue,
          customPropertiesMapByName[trimmedPropertyName]
        );
    }
  });

  return result;
};

export const convertEntityExtensionToCustomPropertyString = (
  value?: ExtensionDataProps,
  customPropertyType?: Type
) => {
  if (isEmpty(customPropertyType) || isEmpty(value)) {
    return;
  }

  const customPropertiesMapByName: Record<string, CustomProperty> = {};

  customPropertyType?.customProperties?.forEach(
    (cp) => (customPropertiesMapByName[cp.name] = cp)
  );

  const objectArray = Object.entries(value ?? {});

  let convertedString = '';
  objectArray.forEach(([key, entryValue], index) => {
    const isLastElement = objectArray.length - 1 === index;
    if (customPropertiesMapByName[key]) {
      const stringValue =
        convertCustomPropertyValueExtensionToStringBasedOnType(
          entryValue,
          customPropertiesMapByName[key]
        );

      const endValue = isLastElement ? '' : ';';

      const hasSeparator =
        isString(stringValue) &&
        (stringValue.includes(',') || stringValue.includes(';'));

      const safeStringValue = String(stringValue);

      if (
        [
          'markdown',
          'sqlQuery',
          'string',
          HYPERLINK_TYPE_CUSTOM_PROPERTY,
        ].includes(customPropertiesMapByName[key]?.propertyType?.name ?? '') &&
        hasSeparator
      ) {
        convertedString += `"${key}:${safeStringValue}"${endValue}`;
      } else if (
        customPropertiesMapByName[key]?.propertyType?.name ===
        TABLE_TYPE_CUSTOM_PROPERTY
      ) {
        convertedString += `"${key}:${safeStringValue}"${endValue}`;
      } else {
        convertedString += `${key}:${safeStringValue}${endValue}`;
      }
    }
  });

  return `${convertedString}`;
};

/**
 * Ids of the submitted rows that an import result marked `failure`.
 *
 * The server does not keep upload order (successes are buffered, failures are
 * written straight away), so each result row is matched to a submitted row by
 * the values it echoes back. `submittedRowIds[i]` is the grid id of the i-th
 * submitted row; without it the id is the row's position in `submittedCsv`.
 */
export const getFailedImportRowIds = ({
  importResultsCsv = '',
  submittedCsv = '',
  submittedRowIds,
}: {
  importResultsCsv?: string;
  submittedCsv?: string;
  submittedRowIds?: string[];
}): Set<string> => {
  const parseRows = (csv: string) =>
    parse<string[]>(csv, { skipEmptyLines: true }).data;
  const [resultHeader = [], ...results] = parseRows(importResultsCsv);
  const [submittedHeader = [], ...submitted] = parseRows(submittedCsv);
  const statusIndex = resultHeader.indexOf('status');
  const resultIndexes = submittedHeader.map((column) =>
    resultHeader.indexOf(column)
  );
  const toKey = (values: string[]) => JSON.stringify(values);

  // A count per record, so identical rows are each claimed once.
  const pendingFailures = new Map<string, number>();
  results.forEach((row) => {
    if (row[statusIndex] !== 'failure') {
      return;
    }
    const key = toKey(resultIndexes.map((index) => row[index] ?? ''));
    pendingFailures.set(key, (pendingFailures.get(key) ?? 0) + 1);
  });

  const failedIds = new Set<string>();
  submitted.forEach((row, position) => {
    // The server echoes parsed (restored) cells, so compare stored values (e.g. "- x" not "'- x").
    const key = toKey(
      submittedHeader.map((_, index) => restoreFormula(row[index] ?? ''))
    );
    const remaining = pendingFailures.get(key) ?? 0;

    if (remaining > 0) {
      pendingFailures.set(key, remaining - 1);
      failedIds.add(submittedRowIds?.[position] ?? String(position));
    }
  });

  return failedIds;
};

export const splitCSV = (input: string): string[] => {
  const normalizedInput = input.replaceAll(/\\"/g, '__ESCAPED_QUOTE__');

  const result = parse<string[]>(normalizedInput, {
    delimiter: ',',
    skipEmptyLines: true,
    transformHeader: (header: string) => header.trim(),
    transform: (csvValue: string) => {
      const trimmed = csvValue.trim();
      if (trimmed.startsWith('"') && trimmed.endsWith('"')) {
        return trimmed.slice(1, -1).trim();
      }

      return trimmed;
    },
  });

  return (result.data[0] || []).map((csvValue) =>
    csvValue.replaceAll(/__ESCAPED_QUOTE__/g, '"').trim()
  );
};

export const getCustomPropertyEntityType = (entityType: EntityType) => {
  switch (entityType) {
    case EntityType.GLOSSARY:
      return EntityType.GLOSSARY_TERM;
    default:
      return entityType;
  }
};

// A quoted cell (a quote at the start of the text, after a comma or after a line break, as
// papaparse reads one) or a line break outside such a cell. Lookbehind is avoided because the
// build still targets Safari 16.0.
const QUOTED_CELL_OR_LINE_BREAK = /(^|,|\r\n|\r|\n)("(?:[^"]|"")*")|\r\n?/g;

const normalizeCellBoundary = (boundary: string): string =>
  boundary === '' || boundary === ',' ? boundary : '\n';

/**
 * Rewrites each CRLF and lone CR that ends a row as LF, leaving line breaks inside quoted cells as
 * they are. Papaparse infers one line separator for the whole text, so a file mixing CRLF and LF
 * rows (an export with rows appended in another editor) would otherwise merge the minority rows
 * into their neighbours.
 */
export const normalizeCsvLineBreaks = (content: string): string =>
  content.replaceAll(
    QUOTED_CELL_OR_LINE_BREAK,
    (_match, boundary?: string, quotedCell?: string) =>
      quotedCell === undefined
        ? '\n'
        : `${normalizeCellBoundary(boundary ?? '')}${quotedCell}`
  );
