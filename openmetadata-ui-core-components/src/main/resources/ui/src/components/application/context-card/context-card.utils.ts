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
import type { ReactNode } from 'react';
import type {
  ContextCardChip,
  ContextCardPill,
  ContextCardRow,
} from './context-card.types';

export const MAX_PILLS = 4;
export const MAX_ROWS = 2;
export const MAX_CHIPS = 2;
export const MAX_PATH_SEGMENTS = 3;
export const UNAVAILABLE_VALUE = '--';
export const EMPTY_PEOPLE_VALUE = '—';

const SECOND = 1000;
const MINUTE = 60 * SECOND;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const RELATIVE_TIME_LIMIT = 7 * DAY;

const RELATIVE_UNITS: ReadonlyArray<[Intl.RelativeTimeFormatUnit, number]> = [
  ['day', DAY],
  ['hour', HOUR],
  ['minute', MINUTE],
];

export interface PathItem {
  label: string;
  /** The item stands for the segments the path hides; its label is the full path. */
  isCollapsed?: boolean;
}

/**
 * Keeps up to three segments. A deeper path keeps the first and the last two,
 * and one collapsed item between them carries the full path for its tooltip.
 */
export const collapsePath = (segments: string[]): PathItem[] => {
  const present = segments.filter((segment) => segment.trim() !== '');

  return present.length <= MAX_PATH_SEGMENTS
    ? present.map((label) => ({ label }))
    : [
        { label: present[0] },
        { label: present.join(' / '), isCollapsed: true },
        ...present.slice(-2).map((label) => ({ label })),
      ];
};

// Block-editor descriptions are stored as HTML. A block boundary becomes a
// space so `<p>a</p><p>b</p>` reads "a b"; an inline tag (`<strong>`) leaves
// nothing, so `a<strong>b</strong>c` stays "abc". Same rules as the app's
// `stripMarkdown` in RichTextStringUtils.
const HTML_BLOCK_BOUNDARY =
  /<\/?(?:p|div|li|ul|ol|h[1-6]|br|tr|td|th|blockquote|pre)\b[^>]*>/gi;

const MARKDOWN_RULES: ReadonlyArray<[RegExp, string]> = [
  [HTML_BLOCK_BOUNDARY, ' '],
  [/<[^>]+>/g, ''],
  [/^\s*(```|~~~).*$/gm, ' '],
  [/!\[[^\]]*\]\([^)]*\)/g, ' '],
  [/\[([^\]]*)\]\([^)]*\)/g, '$1'],
  [/^\s{0,3}#{1,6}\s+/gm, ''],
  [/^\s{0,3}>\s?/gm, ''],
  [/^\s*(?:[-*+]|\d+\.)\s+/gm, ''],
  [/^\s*(?:[-*_]\s*){3,}$/gm, ' '],
  [/`([^`]*)`/g, '$1'],
  [/~~(.*?)~~/g, '$1'],
  // Emphasis only where the marker sits on a word boundary, so snake_case
  // names in a description keep their underscores.
  [/(^|[^\w*])(\*{1,3}|_{1,3})(?=\S)(.*?\S)\2(?![\w*])/g, '$1$3'],
];

// Runs on text whose tags are already gone, so a decoded `&lt;b&gt;` stays
// text: React renders the result as a string, never as markup. A bare `<`
// left over (`start_date<end_date`) is escaped first; the parser would read
// it as an unfinished tag and drop everything after it.
const decodeHtmlEntities = (text: string): string =>
  new DOMParser().parseFromString(text.replace(/</g, '&lt;'), 'text/html')
    .documentElement.textContent ?? text;

/** The visible text of a markdown or HTML description, on one line; '' when nothing is left. */
export const stripMarkdown = (markdown?: string | null): string =>
  decodeHtmlEntities(
    MARKDOWN_RULES.reduce(
      (text, [pattern, replacement]) => text.replace(pattern, replacement),
      markdown ?? ''
    )
  )
    .replace(/\s+/g, ' ')
    .trim();

export interface FormattedNumber {
  text: string;
  exact: string;
}

/** 1240 → "1.2K", 1250000 → "1.3M" (per locale), with the full value for the tooltip. */
export const formatCompactNumber = (
  value: number,
  locale?: string
): FormattedNumber => ({
  text: new Intl.NumberFormat(locale, {
    notation: 'compact',
    maximumFractionDigits: 1,
  }).format(value),
  exact: new Intl.NumberFormat(locale).format(value),
});

export interface FormattedTime {
  text: string;
  exact: string;
}

/**
 * Relative time under 7 days ("40 min. ago"), a date after that, and the exact
 * date and time for the tooltip. Returns undefined for a value that is not a date.
 */
export const formatStatusTime = (
  time: Date | number | string,
  locale?: string,
  now: number = Date.now()
): FormattedTime | undefined => {
  const date = new Date(time);
  const diff = date.getTime() - now;
  let result: FormattedTime | undefined;

  if (!Number.isNaN(diff)) {
    const exact = new Intl.DateTimeFormat(locale, {
      dateStyle: 'medium',
      timeStyle: 'short',
    }).format(date);
    let text: string;

    if (Math.abs(diff) < RELATIVE_TIME_LIMIT) {
      const [unit, size] = RELATIVE_UNITS.find(
        ([, unitSize]) => Math.abs(diff) >= unitSize
      ) ?? ['second', SECOND];
      // Under a minute shows "now"; trunc never rounds 1 h 59 min up to 2 h.
      const amount = unit === 'second' ? 0 : Math.trunc(diff / size);
      text = new Intl.RelativeTimeFormat(locale, {
        numeric: 'auto',
        style: 'short',
      }).format(amount, unit);
    } else {
      text = new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(
        date
      );
    }
    result = { text, exact };
  }

  return result;
};

const isEmptyValue = (value: ContextCardPill['value']) =>
  (value instanceof Date && Number.isNaN(value.getTime())) ||
  value === null ||
  value === undefined ||
  value === false ||
  (typeof value === 'string' && value.trim() === '') ||
  (typeof value === 'number' && Number.isNaN(value));

/** Loading and failed facts stay; a pill whose value is missing is hidden. */
export const getVisiblePills = (pills: ContextCardPill[]): ContextCardPill[] =>
  pills
    .filter(
      (pill) =>
        pill.isLoading ||
        pill.unavailableReason !== undefined ||
        !isEmptyValue(pill.value)
    )
    .slice(0, MAX_PILLS);

const isRowVisible = (row: ContextCardRow): boolean => {
  let visible: boolean;

  switch (row.kind) {
    case 'people':
      visible = row.people.length > 0 || Boolean(row.showWhenEmpty);

      break;
    case 'chips':
      visible = row.chips.length > 0;

      break;
    default:
      visible = !isEmptyValue(row.content);
  }

  return visible;
};

/** Empty rows are hidden first, then the first two in the type's priority order stay. */
export const getVisibleRows = (rows: ContextCardRow[]): ContextCardRow[] =>
  rows.filter(isRowVisible).slice(0, MAX_ROWS);

export interface SplitChips {
  shown: ContextCardChip[];
  hidden: ContextCardChip[];
}

export const splitChips = (chips: ContextCardChip[]): SplitChips => ({
  shown: chips.slice(0, MAX_CHIPS),
  hidden: chips.slice(MAX_CHIPS),
});
