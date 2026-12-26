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

import { ARTICLE_STYLES, DESIGN_TEXT } from '../ArticlePage/ArticlePage.styles';

const FOCUS =
  'tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2 tw:focus-visible:outline-article-selected';

const TEMPLATE_FRAME =
  'tw:min-h-28 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:p-4';

/** The New article page is drawn to its design too: ADR:2026-12-24-the-article-page-matches-its-design-exactly. */
export const NEW_ARTICLE_STYLES = {
  page: `tw:h-full tw:min-w-0 tw:flex-1 tw:overflow-auto ${DESIGN_TEXT} tw:text-article-text`,
  // Drawn from the edge of the window, of which the app keeps 6px at the top and 8px across for itself.
  content: 'tw:mx-auto tw:max-w-[920px] tw:pt-11.5 tw:pr-6 tw:pb-13 tw:pl-8',
  title: 'tw:mb-0 tw:text-[30px]/[1.2] tw:font-bold tw:tracking-[-0.018em]',
  domainRow: 'tw:mt-3.5 tw:flex tw:flex-wrap tw:items-center tw:gap-2',
  domainLabel: 'tw:text-article-text-muted',
  domainPicker: `${ARTICLE_STYLES.select} tw:inline-flex tw:cursor-pointer tw:items-center tw:gap-2 tw:disabled:cursor-default`,
  domainNote: 'tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  brief:
    'tw:mt-5.5 tw:rounded-[18px] tw:border tw:border-article-line tw:bg-article-panel tw:p-4 tw:shadow-article-brief',
  briefText: `tw:block tw:w-full tw:resize-none tw:rounded-lg tw:bg-transparent tw:p-1 tw:text-[16px]/[24px] tw:placeholder:text-article-text-muted ${FOCUS}`,
  briefActions: 'tw:mt-2 tw:flex tw:items-center tw:gap-2',
  heading:
    'tw:mt-8 tw:mb-3 tw:text-[16px]/[20px] tw:font-semibold tw:tracking-[-0.014em]',
  templates: 'tw:grid tw:grid-cols-3 tw:gap-3.5 tw:max-[1100px]:grid-cols-1',
  template: `tw:block tw:cursor-pointer tw:text-left tw:hover:border-article-selected tw:disabled:cursor-default tw:disabled:opacity-55 ${TEMPLATE_FRAME} ${FOCUS}`,
  templateIcon:
    'tw:flex tw:size-[34px] tw:items-center tw:justify-center tw:rounded-lg tw:bg-article-tint tw:text-article-brand',
  templateName:
    'tw:mt-[11px] tw:block tw:text-[15px]/[22.5px] tw:font-semibold',
  templateText:
    'tw:mt-[3px] tw:block tw:text-[13px]/[1.45] tw:text-article-text-muted',
  imports: 'tw:flex tw:flex-wrap tw:gap-2.5',
} as const;
