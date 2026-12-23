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
import { getReadableText, isHTMLString } from './BlockEditorPureUtils';

export interface ProposedChange {
  added: string[];
  removed: string[];
}

/** An approval task's field-by-field edits, keyed by field path. */
export type ProposedChanges = Record<string, ProposedChange>;

export const isPlainRecord = (
  value: unknown
): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const toStringArray = (value: unknown): string[] =>
  Array.isArray(value)
    ? (value as unknown[]).filter((v): v is string => typeof v === 'string')
    : [];

const normalizeProposedChange = (value: unknown): ProposedChange | null => {
  if (!isPlainRecord(value)) {
    return null;
  }

  const added = toStringArray(value.added);
  const removed = toStringArray(value.removed);

  return added.length === 0 && removed.length === 0 ? null : { added, removed };
};

/** The approval payload's `proposedChanges`, or null when it holds none. */
export const extractProposedChanges = (
  payload: unknown
): ProposedChanges | null => {
  const raw = isPlainRecord(payload) ? payload.proposedChanges : undefined;
  if (!isPlainRecord(raw)) {
    return null;
  }

  const normalized: ProposedChanges = Object.create(null) as ProposedChanges;
  for (const [field, value] of Object.entries(raw)) {
    const entry = normalizeProposedChange(value);
    if (entry) {
      normalized[field] = entry;
    }
  }

  return Object.keys(normalized).length > 0 ? normalized : null;
};

// Field names can be nested (`columns.customer_id.description`), so match on the last segment.
export const getProposedFieldLeaf = (field: string) =>
  field.split('.').pop() ?? field;

/**
 * Descriptions are rich text (Markdown from imports, HTML from the editor), and so is any editor
 * HTML such as a markdown custom property (`extension.<name>`). Plain values such as
 * "# of Orders" must not go through the Markdown parser.
 */
export const isRichTextProposedValue = (field: string, value: string) =>
  getProposedFieldLeaf(field) === 'description' || isHTMLString(value);

/** A proposed value as a reader sees it: rich text reduced to its text, plain values untouched. */
export const getProposedChangeText = (field: string, value: string) =>
  isRichTextProposedValue(field, value) ? getReadableText(value) : value;
