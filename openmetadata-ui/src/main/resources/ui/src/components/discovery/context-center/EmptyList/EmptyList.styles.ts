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

import { ARTICLE_BUTTON } from '../ArticlePage/ArticlePage.styles';

/** Drawn to the design of the article pages (ADR:2026-12-24-the-article-page-matches-its-design-exactly). */
const ROW = [
  'tw:flex tw:min-h-10 tw:w-full tw:cursor-pointer tw:items-center tw:gap-2.5 tw:border tw:border-article-line tw:px-[13px] tw:py-1.5',
  'tw:text-left tw:text-[14px]/[21px] tw:text-article-text tw:first:rounded-t-[9px] tw:last:rounded-b-[9px] tw:not-first:border-t-0',
  'tw:hover:bg-article-raised tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2 tw:focus-visible:outline-article-selected',
].join(' ');

const TILE =
  'tw:mb-4 tw:flex tw:size-[52px] tw:items-center tw:justify-center tw:rounded-[14px]';

export const EMPTY_LIST_STYLES = {
  frame: [
    'tw:flex tw:min-h-[430px] tw:flex-col tw:items-center tw:justify-center tw:rounded-[14px] tw:border tw:border-article-line',
    'tw:bg-article-page tw:px-6 tw:pt-11 tw:pb-[54px] tw:text-center tw:normal-nums tw:subpixel-antialiased',
  ].join(' '),
  tile: `${TILE} tw:bg-article-tint tw:text-article-brand`,
  tileDone: `${TILE} tw:bg-article-added tw:text-article-added-text`,
  title:
    'tw:mb-0 tw:max-w-[520px] tw:text-[17px]/[1.4] tw:font-semibold tw:wrap-anywhere tw:text-article-text',
  description:
    'tw:mt-[5px] tw:max-w-[400px] tw:text-[14px]/[1.55] tw:text-balance tw:text-article-text-muted',
  waysOut: 'tw:mt-[22px] tw:w-full tw:max-w-[420px]',
  wayOut: ROW,
  wayOutLabel: 'tw:min-w-0 tw:flex-1 tw:truncate',
  wayOutSide: 'tw:flex-none tw:text-article-text-muted',
  actions: 'tw:mt-5 tw:flex tw:flex-wrap tw:justify-center tw:gap-2.5',
  mainAction: ARTICLE_BUTTON.main,
  action: ARTICLE_BUTTON.neutral,
} as const;
