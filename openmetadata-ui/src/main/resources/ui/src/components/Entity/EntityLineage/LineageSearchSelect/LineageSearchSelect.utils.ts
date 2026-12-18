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
import { INITIAL_NODE_ITEMS_LENGTH } from '../../../../constants/Lineage.constants';
import type { LineageSearchMatch } from '../../../../interface/lineage.interface';

const SUBTITLE_SEPARATOR = ' › ';

/** Splits a dot-separated FQN while keeping quoted segments intact. */
export const splitFqnParts = (fqn: string): string[] => {
  if (!fqn) {
    return [];
  }
  const parts: string[] = [];
  let current = '';
  let inQuotes = false;

  for (let i = 0; i < fqn.length; i++) {
    const ch = fqn[i];
    if (ch === '"') {
      if (inQuotes && fqn[i + 1] === '"') {
        current += '"';
        i++;
      } else {
        inQuotes = !inQuotes;
      }
    } else if (ch === '.' && !inQuotes) {
      parts.push(current);
      current = '';
    } else {
      current += ch;
    }
  }
  parts.push(current);

  return parts.filter(Boolean);
};

/**
 * Secondary path label shown under a lineage search option so distinct assets
 * that share a display name (such as Looker views across models or tables in
 * different schemas) can be told apart.
 */
export const getNodeOptionSubtitle = (
  match: Pick<LineageSearchMatch, 'fullyQualifiedName' | 'name' | 'displayName'>
): string | undefined => {
  const parts = splitFqnParts(match.fullyQualifiedName ?? '');
  if (parts.length === 0) {
    return undefined;
  }
  const hasDistinctDisplayName =
    Boolean(match.displayName) &&
    Boolean(match.name) &&
    match.displayName?.toLowerCase() !== match.name?.toLowerCase();

  if (hasDistinctDisplayName) {
    return parts.join(SUBTITLE_SEPARATOR);
  }

  return parts.length > 1
    ? parts.slice(0, -1).join(SUBTITLE_SEPARATOR)
    : undefined;
};

/** Options matching `value` by label or FQN, or the first page when nothing is typed. */
export const getVisibleOptions = <T extends { id?: string; label: string }>(
  options: T[],
  value: string
): T[] => {
  if (!value) {
    return options.slice(0, INITIAL_NODE_ITEMS_LENGTH);
  }
  const query = value.toLowerCase();

  return options.filter(
    (option) =>
      option.label.toLowerCase().includes(query) ||
      (option.id?.toLowerCase().includes(query) ?? false)
  );
};
