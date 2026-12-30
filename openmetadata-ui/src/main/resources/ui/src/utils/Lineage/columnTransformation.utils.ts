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

import type { ColumnLineage } from '../../generated/type/entityLineage';

/**
 * One OpenLineage column transformation, read back from the label the server
 * writes into `ColumnLineage.function`
 * (ADR:2026-11-25-openlineage-input-transformations-use-column-function).
 */
export interface ColumnTransformation {
  type: string;
  subtype?: string;
  description?: string;
  masking: boolean;
}

const LABEL_SEPARATOR = ', ';
const MASKED_SUFFIX = ' [masked]';
const TRANSFORMATION_TYPE_PATTERN = /^(DIRECT|INDIRECT)(?:\/([A-Za-z_]+))?$/i;

// Splits on ", " outside parentheses, so a description such as
// "COALESCE(a, b)" stays one label. Returns undefined when the parentheses
// do not balance: such a string is not a label the server wrote.
const splitLabels = (value: string): string[] | undefined => {
  const labels: string[] = [];
  let depth = 0;
  let start = 0;

  for (let index = 0; index < value.length; index++) {
    const char = value[index];
    if (char === '(') {
      depth++;
    } else if (char === ')') {
      depth--;
      if (depth < 0) {
        return undefined;
      }
    } else if (depth === 0 && value.startsWith(LABEL_SEPARATOR, index)) {
      labels.push(value.slice(start, index));
      start = index + LABEL_SEPARATOR.length;
      index = start - 1;
    }
  }

  if (depth !== 0) {
    return undefined;
  }
  labels.push(value.slice(start));

  return labels;
};

const parseLabel = (label: string): ColumnTransformation | undefined => {
  let rest = label;
  const masking = rest.endsWith(MASKED_SUFFIX);
  if (masking) {
    rest = rest.slice(0, -MASKED_SUFFIX.length);
  }

  let description: string | undefined;
  const descriptionStart = rest.indexOf(' (');
  if (descriptionStart >= 0) {
    if (!rest.endsWith(')')) {
      return undefined;
    }
    description = rest.slice(descriptionStart + 2, -1);
    rest = rest.slice(0, descriptionStart);
  }

  const match = TRANSFORMATION_TYPE_PATTERN.exec(rest);
  if (!match) {
    return undefined;
  }

  return {
    type: match[1].toUpperCase(),
    ...(match[2] && { subtype: match[2].toUpperCase() }),
    ...(description && { description }),
    masking,
  };
};

/**
 * Reads a column mapping's function as OpenLineage transformations.
 *
 * Returns undefined for anything that is not entirely in the server's label
 * format (a SQL function typed by a user, a legacy free-text description), so
 * callers keep treating that value as plain text.
 */
export const parseColumnTransformations = (
  value?: string
): ColumnTransformation[] | undefined => {
  if (!value) {
    return undefined;
  }

  const labels = splitLabels(value);
  if (!labels) {
    return undefined;
  }

  const transformations: ColumnTransformation[] = [];
  for (const label of labels) {
    const transformation = parseLabel(label);
    if (!transformation) {
      return undefined;
    }
    transformations.push(transformation);
  }

  return transformations;
};

/**
 * Whether a column mapping carries OpenLineage transformation labels. Such a
 * mapping describes exactly the inputs it lists, so UI edits must not add
 * columns to it or relabel the columns it holds
 * (ADR:2026-11-28-lineage-ui-edits-keep-openlineage-column-mappings-intact).
 */
export const hasColumnTransformations = (column: ColumnLineage): boolean =>
  parseColumnTransformations(column.function) !== undefined;
