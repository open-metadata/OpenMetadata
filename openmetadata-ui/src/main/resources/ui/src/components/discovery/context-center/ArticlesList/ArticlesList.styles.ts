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
import {
  ARTICLE_BUTTON,
  ARTICLE_TAG,
  DESIGN_TEXT,
} from '../ArticlePage/ArticlePage.styles';

/**
 * The Articles list is drawn to the same design as the article page
 * (ADR:2026-12-24-the-article-page-matches-its-design-exactly).
 */
const FOCUS =
  'tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2 tw:focus-visible:outline-article-selected';
const FOCUS_INSIDE =
  'tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2 tw:focus-visible:outline-article-selected';

// It lies on the page itself, not in the article's frame, which has lighter lines and hovers.
const LIST_COLORS =
  'tw:[--tw-color-article-line:var(--tw-color-article-list-line)] tw:[--tw-color-article-raised:var(--tw-color-article-list-raised)] tw:[--tw-color-article-inset:var(--tw-color-article-list-inset)]';

const PANEL =
  'tw:rounded-[14px] tw:border tw:border-article-line tw:bg-article-page';
const CELL =
  'tw:truncate tw:border-b tw:border-article-line tw:px-3 tw:text-left tw:font-normal';
const SEGMENT = `tw:h-[30px] tw:cursor-pointer tw:rounded-[7px] tw:px-3 tw:text-[13px]/[19.5px] tw:font-medium ${FOCUS}`;
const CRUMB =
  'tw:rounded-md tw:px-1 tw:py-0.5 tw:text-[13px]/[19.5px] tw:whitespace-nowrap';
const FILTER =
  'tw:h-9 tw:rounded-[9px] tw:border tw:border-article-line tw:bg-article-page tw:text-[14px]/[21px] tw:font-medium tw:text-article-text';

const SEARCH_COLORS =
  'tw:border-article-line tw:bg-article-inset tw:text-article-text tw:placeholder:text-article-text-muted';

export const ARTICLES_LIST_STYLES = {
  page: `tw:h-full tw:w-full tw:overflow-auto tw:bg-article-list-page tw:text-article-text ${LIST_COLORS} ${DESIGN_TEXT}`,
  // The app itself keeps 6px of the design's margin at the top and 8px at the right.
  content: 'tw:mx-auto tw:max-w-[1320px] tw:pt-0.5 tw:pr-1 tw:pb-5 tw:pl-1',
  header: `tw:mb-3.5 tw:px-[18px] tw:pt-3.5 tw:pb-4 ${PANEL}`,
  crumbs:
    'tw:mb-2 tw:-ml-1 tw:flex tw:min-h-[26px] tw:items-center tw:gap-1 tw:text-article-text-muted',
  crumb: `tw:cursor-pointer tw:text-article-text-muted tw:hover:bg-article-raised tw:hover:text-article-text ${CRUMB} ${FOCUS}`,
  crumbHere: CRUMB,
  crumbOnly: `tw:font-medium tw:text-article-text ${CRUMB}`,
  heading: 'tw:flex tw:flex-wrap tw:items-center tw:gap-3',
  title: 'tw:mb-0 tw:text-[20px]/[1.4] tw:font-semibold tw:wrap-anywhere',
  subtitle: 'tw:text-[14px]/[1.5] tw:text-article-text-secondary',
  search: 'tw:relative tw:max-w-[310px] tw:flex-[1_1_220px]',
  searchIcon:
    'tw:pointer-events-none tw:absolute tw:top-2.5 tw:left-[11px] tw:text-article-text-muted',
  searchInput: `${SEARCH_COLORS} tw:h-[38px] tw:w-full tw:rounded-lg tw:border tw:pr-2.5 tw:pl-[34px] tw:text-[14px] ${FOCUS}`,
  folders: 'tw:mb-3 tw:flex tw:flex-wrap tw:items-center tw:gap-2',
  toolbar:
    'tw:relative tw:flex tw:min-h-[38px] tw:flex-wrap tw:items-center tw:gap-2.5',
  views:
    'tw:flex tw:rounded-[9px] tw:border tw:border-article-line tw:p-0.5 tw:text-article-text-muted',
  view: `tw:hover:text-article-text ${SEGMENT}`,
  viewOn: `tw:bg-article-tint tw:text-article-brand ${SEGMENT}`,
  filter: `tw:inline-flex tw:cursor-pointer tw:items-center tw:gap-2.5 tw:pr-[11px] tw:pl-[13px] ${FILTER} ${FOCUS}`,
  filterIcon: 'tw:shrink-0 tw:text-article-text-muted',
  selection:
    'tw:absolute tw:inset-0 tw:z-[5] tw:flex tw:items-center tw:gap-2 tw:rounded-[9px] tw:bg-article-tint tw:pr-1.5 tw:pl-3.5',
  active: 'tw:flex tw:min-h-3.5 tw:items-center',
  activeRow: 'tw:flex tw:flex-wrap tw:items-center tw:gap-2 tw:py-2',
  count:
    'tw:mr-1 tw:empty:hidden tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  // The design draws filters taller, with a wider gap, than the other pills.
  pill: `tw:h-7! tw:cursor-pointer tw:gap-1.5! ${ARTICLE_TAG.info} ${FOCUS}`,
  tableFrame: `tw:overflow-x-auto tw:px-1.5 ${PANEL}`,
  table:
    'tw:w-full tw:min-w-[820px] tw:table-fixed tw:border-separate tw:border-spacing-0 tw:text-[14px]/[21px]',
  headCell: `tw:h-[38px] tw:text-[13px]/[19.5px] tw:text-article-text-muted ${CELL}`,
  sort: `tw:inline-flex tw:cursor-pointer tw:items-center tw:gap-[5px] tw:rounded-sm tw:font-medium ${FOCUS_INSIDE}`,
  row: 'tw:last:*:border-b-0 tw:hover:*:bg-article-raised',
  cell: `tw:h-[46px] tw:text-article-text-secondary ${CELL}`,
  // The app's old base styles colour every checkbox, and give it a margin.
  check: `tw:mr-0! tw:block tw:size-[17px] tw:cursor-pointer tw:accent-article-check! ${FOCUS}`,
  nameCell: 'tw:flex tw:items-center tw:gap-2.5',
  icon: 'tw:shrink-0 tw:text-article-text-muted',
  name: `tw:max-w-[86%] tw:shrink-0 tw:truncate tw:rounded-sm tw:font-medium tw:text-article-text tw:hover:text-article-brand ${FOCUS_INSIDE}`,
  parent:
    'tw:min-w-0 tw:flex-[1_1_0] tw:truncate tw:text-[12px]/[18px] tw:text-article-text-muted',
  openCount:
    'tw:flex tw:shrink-0 tw:items-center tw:gap-1 tw:text-[12px]/[18px] tw:text-article-text-muted',
  folder: `tw:block tw:w-max tw:max-w-full tw:truncate tw:rounded-sm tw:text-article-text-secondary tw:hover:text-article-brand ${FOCUS_INSIDE}`,
  placeholder: 'tw:relative tw:flex tw:min-h-[480px] tw:flex-col',
  none: 'tw:px-3 tw:py-[26px] tw:text-[14px]/[21px] tw:text-article-text-secondary',
  textButton: `tw:cursor-pointer tw:rounded-sm tw:font-medium tw:text-article-brand ${FOCUS}`,
  pager:
    'tw:sticky tw:bottom-0 tw:-mt-px tw:flex tw:flex-wrap tw:items-center tw:gap-2 tw:border-t tw:border-article-line tw:bg-article-list-page tw:pt-2.5 tw:pb-3',
  range: 'tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  pageSize: 'tw:relative tw:ml-3 tw:inline-flex tw:items-center',
  pageSizeSelect: `tw:cursor-pointer tw:appearance-none tw:pr-8 tw:pl-[13px] ${FILTER} ${FOCUS}`,
  pageSizeIcon:
    'tw:pointer-events-none tw:absolute tw:right-[11px] tw:text-article-text-muted',
  pageNumber: `tw:min-w-[34px] tw:px-1.5! ${ARTICLE_BUTTON.quietSmall}`,
  pageNumberOn: `tw:min-w-[34px] tw:border-transparent! tw:bg-article-tint! tw:px-1.5! tw:text-article-brand! ${ARTICLE_BUTTON.quietSmall}`,
} as const;
