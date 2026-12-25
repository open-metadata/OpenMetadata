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

/**
 * The article page is drawn at the exact sizes of its approved design, which core controls do not
 * have (ADR:2026-12-24-the-article-page-matches-its-design-exactly). Only this page uses these.
 */
const FOCUS =
  'tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2 tw:focus-visible:outline-article-selected';

const BUTTON_STATES =
  'tw:transition-colors tw:duration-150 tw:disabled:cursor-default tw:disabled:opacity-55';

const BUTTON = `tw:inline-flex tw:cursor-pointer tw:items-center tw:justify-center tw:gap-[7px] tw:rounded-lg tw:border tw:font-medium tw:whitespace-nowrap ${BUTTON_STATES} ${FOCUS}`;

const NEUTRAL =
  'tw:border-article-line tw:text-article-text tw:hover:bg-article-raised';
const QUIET =
  'tw:border-transparent tw:text-article-text tw:hover:bg-article-raised';
const ON = 'tw:border-transparent tw:bg-article-tint tw:text-article-brand';
const MAIN =
  'tw:border-article-action tw:bg-article-action tw:text-white tw:hover:bg-article-action_hover';

const REMOVE =
  'tw:border-transparent tw:bg-error-solid tw:text-white tw:hover:bg-error-solid_hover';

const MEDIUM = 'tw:h-9 tw:px-[13px] tw:text-[14px]/[21px]';
const SMALL = 'tw:h-8 tw:px-[11px] tw:text-[13px]/[19.5px]';

const TAG =
  'tw:inline-flex tw:h-6 tw:items-center tw:gap-[5px] tw:rounded-[7px] tw:border tw:px-[9px] tw:text-[12px]/[18px] tw:font-medium tw:whitespace-nowrap';

// The site paints selected text white, which the pale selection colour here would hide.
const SELECTED_TEXT =
  'tw:selection:bg-article-selected/30 tw:selection:text-current';
const PAGE_FRAME =
  'tw:overflow-hidden tw:rounded-[14px] tw:border tw:border-article-frame tw:bg-article-page';

const CRUMB_COLORS =
  'tw:text-article-text-muted tw:hover:bg-article-raised tw:hover:text-article-text';

const TITLE_TEXT =
  'tw:text-[36px]/[1.16] tw:font-bold tw:tracking-[-0.02em] tw:text-balance tw:max-[1100px]:text-[28px]/[1.16]';

const TITLE_COLORS =
  'tw:text-article-text tw:caret-article-selected tw:outline-none tw:placeholder:text-article-text-muted';

const ARCHIVED_FRAME =
  'tw:mt-3.5 tw:flex tw:flex-wrap tw:items-center tw:gap-2 tw:rounded-[10px] tw:py-[9px] tw:pr-2.5 tw:pl-3.5';

/** The app's old base styles give every digit the same width and thin the letters, which these designs do not. */
export const DESIGN_TEXT =
  'tw:text-[14px]/[21px] tw:normal-nums tw:subpixel-antialiased';

export const ARTICLE_STYLES = {
  archived: `${ARCHIVED_FRAME} tw:bg-article-comment tw:text-[14px]/[21px] tw:text-article-text`,
  page: `tw:relative tw:flex tw:h-full tw:min-w-0 tw:flex-1 tw:flex-col ${PAGE_FRAME} ${DESIGN_TEXT} tw:text-article-text ${SELECTED_TEXT}`,
  header:
    'tw:flex tw:h-[54px] tw:flex-none tw:items-center tw:gap-2 tw:px-4 tw:max-[1100px]:h-auto tw:max-[1100px]:flex-wrap tw:max-[1100px]:px-3.5 tw:max-[1100px]:py-2.5',
  crumb: `tw:cursor-pointer tw:rounded-md tw:px-[7px] tw:py-[5px] tw:text-[13px]/[19.5px] tw:whitespace-nowrap ${CRUMB_COLORS} ${FOCUS}`,
  meta: 'tw:text-[12px]/[18px] tw:text-article-text-muted',
  picker:
    'tw:flex tw:min-w-[220px] tw:cursor-pointer tw:items-center tw:justify-between tw:gap-3',
  select: `tw:h-9 tw:rounded-lg tw:border tw:border-article-line tw:bg-article-page tw:px-2 tw:text-[14px] tw:font-medium tw:text-article-text ${FOCUS}`,
  menu: 'tw:absolute tw:z-20 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:shadow-article',
  paragraph:
    'tw:text-[14px]/[21px] tw:text-article-text-secondary tw:wrap-anywhere',
  document:
    'tw:relative tw:mx-auto tw:min-w-0 tw:max-w-[850px] tw:flex-1 tw:pt-5 tw:pr-7 tw:pb-15 tw:pl-[70px] tw:max-[1100px]:px-5 tw:max-[1100px]:py-7',
  title: `tw:block tw:w-full tw:resize-none tw:overflow-hidden tw:bg-transparent ${TITLE_TEXT} ${TITLE_COLORS}`,
  statusLine:
    'tw:flex tw:flex-wrap tw:items-center tw:gap-x-3.5 tw:gap-y-2 tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  fact: 'tw:flex tw:items-center tw:gap-1.5',
  note: 'tw:flex tw:flex-wrap tw:items-center tw:gap-2 tw:bg-article-tint tw:py-2 tw:pr-2.5 tw:pl-4',
  textButton: `tw:cursor-pointer tw:py-1 ${FOCUS}`,
  details:
    'tw:mt-3 tw:grid tw:grid-cols-[130px_minmax(0,1fr)] tw:gap-x-3 tw:gap-y-1 tw:border-y tw:border-article-line tw:py-2.5 tw:text-[14px]/[21px] tw:max-[1100px]:grid-cols-[100px_minmax(0,1fr)]',
} as const;

export const ARTICLE_BUTTON = {
  neutral: `${BUTTON} ${MEDIUM} ${NEUTRAL}`,
  neutralSmall: `${BUTTON} ${SMALL} ${NEUTRAL}`,
  main: `${BUTTON} ${MEDIUM} ${MAIN}`,
  remove: `${BUTTON} ${MEDIUM} ${REMOVE}`,
  mainSmall: `${BUTTON} ${SMALL} ${MAIN}`,
  quiet: `${BUTTON} ${MEDIUM} ${QUIET}`,
  quietOn: `${BUTTON} ${MEDIUM} ${ON}`,
  quietSmall: `${BUTTON} ${SMALL} ${QUIET}`,
  icon: `${BUTTON} tw:size-9 ${QUIET}`,
  iconSmall: `${BUTTON} tw:h-8 tw:w-9 ${QUIET}`,
  iconOn: `${BUTTON} tw:size-9 ${ON}`,
} as const;

const SOCIAL = `tw:inline-flex tw:h-8 tw:cursor-pointer tw:items-center tw:gap-1.5 tw:px-[11px] tw:text-[13px]/[19.5px] tw:font-medium ${FOCUS}`;
const SOCIAL_OFF = 'tw:text-article-text-secondary tw:hover:bg-article-raised';
const SOCIAL_FILLED = 'tw:[&_path]:fill-current tw:[&_path]:[fill-opacity:.25]';
const SOCIAL_ON = `tw:bg-article-tint tw:text-article-brand ${SOCIAL_FILLED}`;
const SOCIAL_FOLLOW = 'tw:rounded-lg tw:border tw:border-article-line';

/** Voting on and following an article. */
export const ARTICLE_SOCIAL = {
  row: 'tw:mt-3 tw:flex tw:items-center tw:gap-2',
  votes:
    'tw:inline-flex tw:divide-x tw:divide-article-line tw:overflow-hidden tw:rounded-lg tw:border tw:border-article-line',
  vote: `${SOCIAL} ${SOCIAL_OFF}`,
  voteOn: `${SOCIAL} ${SOCIAL_ON}`,
  voteAgainst: `${SOCIAL} tw:bg-article-removed tw:text-article-removed-text ${SOCIAL_FILLED}`,
  follow: `${SOCIAL} ${SOCIAL_FOLLOW} ${SOCIAL_OFF}`,
  followOn: `${SOCIAL} ${SOCIAL_FOLLOW} ${SOCIAL_ON}`,
} as const;

const DIALOG_SIZE =
  'tw:m-auto tw:w-[440px] tw:max-w-[calc(100%-40px)] tw:rounded-[14px] tw:p-[22px] tw:normal-nums';

/** A question asked over the page. */
export const ARTICLE_DIALOG = {
  frame: `${DIALOG_SIZE} tw:border tw:border-article-line tw:bg-article-panel tw:text-article-text tw:shadow-article tw:backdrop:bg-black/55`,
  title: 'tw:text-[17px]/[1.4] tw:font-semibold tw:wrap-anywhere',
  text: 'tw:mt-2 tw:mb-5 tw:text-[14px]/[1.55] tw:text-article-text-secondary',
  actions: 'tw:flex tw:justify-end tw:gap-2.5',
} as const;

export const ARTICLE_TAG = {
  approved: `${TAG} tw:border-article-added-line tw:bg-article-added tw:text-article-added-text`,
  info: `${TAG} tw:border-transparent tw:bg-article-tint tw:text-article-brand`,
  waiting: `${TAG} tw:border-article-comment-line tw:bg-article-comment tw:text-article-text`,
  failed: `${TAG} tw:border-article-line tw:bg-article-inset tw:text-article-text-muted`,
  agent:
    'tw:inline-flex tw:h-5 tw:items-center tw:rounded-[7px] tw:bg-article-tint tw:px-[7px] tw:text-[11px]/[16.5px] tw:font-medium tw:whitespace-nowrap tw:text-article-brand',
} as const;

export const ARTICLE_END = {
  hint: `tw:block tw:w-full tw:cursor-text tw:pt-3 tw:pb-15 tw:text-left tw:text-[15px]/[22.5px] tw:text-article-text-muted ${FOCUS}`,
  section: 'tw:border-t tw:border-article-line tw:pt-3.5',
  link: `${TAG} tw:h-[30px]! tw:border-transparent tw:bg-article-tint tw:text-article-brand ${FOCUS}`,
  locked: `${TAG} tw:h-[30px]! tw:border-article-line tw:text-article-text-muted`,
} as const;

/** The written blocks, which the editor renders as plain elements. */
export const ARTICLE_BODY = [
  // A column keeps the margins of neighbouring blocks from collapsing into one.
  'tw:flex tw:flex-col tw:text-[16px]/[1.7] tw:text-article-text-secondary tw:caret-article-selected tw:outline-none tw:wrap-anywhere',
  'tw:[&_p]:relative tw:[&_p]:min-h-[27px] tw:[&>p]:py-px',
  'tw:[&_:is(h1,h2,h3,h4,h5,h6)]:relative',
  'tw:[&_:is(h1,h2)]:mt-[25px] tw:[&_:is(h1,h2)]:mb-[7px] tw:[&_:is(h1,h2)]:text-[21px]/[1.35] tw:[&_:is(h1,h2)]:font-semibold',
  'tw:[&_:is(h1,h2)]:tracking-[-0.01em] tw:[&_:is(h1,h2)]:text-article-text',
  'tw:[&_:is(h3,h4,h5,h6)]:mt-[17px] tw:[&_:is(h3,h4,h5,h6)]:mb-[3px] tw:[&_:is(h3,h4,h5,h6)]:text-[17px]/[1.7]',
  'tw:[&_:is(h3,h4,h5,h6)]:font-semibold tw:[&_:is(h3,h4,h5,h6)]:text-article-text',
  'tw:[&_blockquote]:my-[9px] tw:[&_blockquote]:border-l-[3px] tw:[&_blockquote]:border-article-line tw:[&_blockquote]:pl-4',
  // The shared list classes set their marker with !important, and this page draws its own.
  'tw:[&_:is(ul,ol)]:list-none! tw:[&_:is(ul,ol)]:pl-0 tw:[&_ol]:[counter-reset:item]',
  'tw:[&_li]:relative tw:[&_li]:leading-[1.7] tw:[&_li]:py-[5px] tw:[&_li]:pl-6 tw:[&_ol>li]:pl-[31px] tw:[&_ol>li]:[counter-increment:item]',
  'tw:[&_li]:before:absolute tw:[&_li]:before:left-0 tw:[&_li]:before:text-article-text-muted',
  'tw:[&_ul>li]:before:content-["•"] tw:[&_ol>li]:before:content-[counter(item)"."]',
  'tw:[&_ul[data-type=taskList]>li]:flex tw:[&_ul[data-type=taskList]>li]:gap-[11px] tw:[&_ul[data-type=taskList]>li]:pl-0',
  'tw:[&_ul[data-type=taskList]>li]:before:content-none tw:[&_ul[data-type=taskList]>li>label]:pt-[5px]',
  'tw:[&_ul[data-type=taskList]>li>div]:min-w-0 tw:[&_ul[data-type=taskList]>li>div]:flex-1',
  'tw:[&_input[type=checkbox]]:m-0 tw:[&_input[type=checkbox]]:block tw:[&_input[type=checkbox]]:size-[17px]',
  'tw:[&_input[type=checkbox]]:accent-[#1570ef]', // style-guard-allow: the design's own colour, the same in both themes
  'tw:[&_li[data-checked=true]>div>p]:text-article-text-muted tw:[&_li[data-checked=true]>div>p]:line-through',
  'tw:[&_hr]:my-[15px] tw:[&_hr]:h-px tw:[&_hr]:border-0 tw:[&_hr]:bg-article-line',
  'tw:[&_.tableWrapper]:overflow-x-auto tw:[&_.tableWrapper]:rounded-xl tw:[&_.tableWrapper]:border',
  'tw:[&_.tableWrapper]:border-article-line tw:[&_.tableWrapper]:bg-article-panel',
  'tw:[&_table]:w-full tw:[&_table]:table-fixed tw:[&_table]:border-separate tw:[&_table]:border-spacing-0',
  'tw:[&_:is(td,th)]:relative tw:[&_:is(td,th)]:border-r tw:[&_:is(td,th)]:border-b tw:[&_:is(td,th)]:border-article-line tw:[&_:is(td,th)]:px-3 tw:[&_:is(td,th)]:py-2',
  'tw:[&_:is(td,th)]:text-left tw:[&_:is(td,th)]:align-top tw:[&_:is(td,th)]:text-[14px]/[21px] tw:[&_:is(td,th)_p]:min-h-[21px]',
  'tw:[&_th]:font-semibold tw:[&_th]:text-article-text tw:[&_tr>:last-child]:border-r-0 tw:[&_tr:last-child>*]:border-b-0',
  'tw:[&_strong]:font-semibold tw:[&_strong]:text-article-text',
  'tw:[&_:not(pre)>code]:rounded-sm tw:[&_:not(pre)>code]:bg-article-code tw:[&_:not(pre)>code]:px-[5px] tw:[&_:not(pre)>code]:py-0.5',
  'tw:[&_:not(pre)>code]:font-mono tw:[&_:not(pre)>code]:text-[.88em] tw:[&_:not(pre)>code]:text-article-text',
  // A change inside code takes the place of the code's own background.
  'tw:[&_code:has(>del)]:bg-article-removed!',
].join(' ');

const SELECTED_CHANGE = 'tw:rounded-[3px] tw:outline-2 tw:outline-current';

/** How open comments and suggestions look inside the text. */
export const ARTICLE_MARK = {
  comment:
    'tw:cursor-pointer tw:border-b-2 tw:border-article-comment-line tw:bg-article-comment',
  commentSelected:
    'tw:cursor-pointer tw:border-b-2 tw:border-article-comment-line tw:bg-article-comment-selected',
  removed:
    'tw:cursor-pointer tw:bg-article-removed tw:text-article-removed-text tw:line-through',
  added:
    'tw:cursor-pointer tw:bg-article-added tw:text-article-added-text tw:underline tw:underline-offset-[3px]',
  addedCode: 'tw:rounded-sm tw:px-[5px] tw:py-0.5 tw:font-mono tw:text-[.88em]',
  selected: SELECTED_CHANGE,
  decide:
    'tw:mr-[3px] tw:ml-1.5 tw:inline-flex tw:overflow-hidden tw:rounded-[7px] tw:border tw:border-article-line tw:bg-article-raised tw:align-[-6px] tw:select-none',
  accept: `tw:flex tw:h-[25px] tw:w-7 tw:cursor-pointer tw:items-center tw:justify-center tw:text-article-added-text tw:hover:bg-article-added ${FOCUS}`,
  /** The words a new comment or suggestion is about, while it is being written. */
  composing: 'tw:bg-[#2f5fc0] tw:text-white', // style-guard-allow: the design's own colour, the same in both themes
  reject: `tw:flex tw:h-[25px] tw:w-7 tw:cursor-pointer tw:items-center tw:justify-center tw:border-l tw:border-article-line tw:text-article-removed-text tw:hover:bg-article-removed ${FOCUS}`,
} as const;

const INPUT_COLORS =
  'tw:bg-article-inset tw:text-article-text tw:placeholder:text-article-text-muted';

const TOOLBAR_TEXT =
  'tw:font-medium tw:whitespace-nowrap tw:text-article-text tw:hover:bg-article-tint';

export const REVIEW_STYLES = {
  column:
    'tw:relative tw:mr-4 tw:w-[312px] tw:flex-none tw:max-[1100px]:mr-0 tw:max-[1100px]:w-full tw:max-[1100px]:px-5 tw:max-[1100px]:pb-7.5',
  bar: 'tw:sticky tw:top-0 tw:z-5 tw:flex tw:h-[46px] tw:items-center tw:gap-0.5 tw:bg-article-page',
  card: 'tw:absolute tw:inset-x-0 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:px-[13px] tw:py-3',
  cardMotion:
    'tw:motion-safe:transition-[top,border-color] tw:motion-safe:duration-[180ms] tw:ease-out tw:max-[1100px]:static tw:max-[1100px]:mb-2.5',
  cardSelected: 'tw:border-article-selected! tw:shadow-article',
  avatar:
    'tw:inline-flex tw:size-[26px] tw:flex-none tw:items-center tw:justify-center tw:text-[11px] tw:font-semibold tw:text-white',
  ownAvatar: 'tw:bg-brand-700', // style-guard-allow: the design's own colour, the same in both themes
  agentAvatar:
    'tw:rounded-[7px] tw:bg-linear-to-b tw:from-[#0b74d1] tw:to-[#0a54c4]', // style-guard-allow: the design's own colour, the same in both themes
  name: 'tw:min-w-0 tw:truncate tw:text-[13px]/[19.5px] tw:font-semibold tw:text-article-text',
  summary: `tw:block tw:w-full tw:cursor-pointer tw:text-left ${FOCUS}`,
  undo: 'tw:ml-auto tw:px-1 tw:font-medium tw:text-article-brand',
  evidence:
    'tw:mt-2 tw:flex tw:items-start tw:gap-2 tw:text-[12px]/[18px] tw:text-article-text-muted',
  reply: 'tw:mt-[11px] tw:border-t tw:border-article-line tw:pt-[11px]',
  input: `tw:block tw:w-full tw:resize-none tw:rounded-lg tw:border tw:border-article-line ${INPUT_COLORS} tw:px-2.5 tw:py-2 tw:text-[14px]/[21px] ${FOCUS}`,
  currentText:
    'tw:mb-2.5 tw:rounded-lg tw:bg-article-removed tw:px-[11px] tw:py-[9px] tw:text-[14px]/[1.6] tw:wrap-anywhere tw:text-article-removed-text',
  toolbar:
    'tw:absolute tw:z-20 tw:flex tw:gap-0.5 tw:rounded-[11px] tw:border tw:border-article-line tw:bg-article-raised tw:p-1 tw:shadow-article',
  toolbarIcon: `tw:flex tw:h-9 tw:cursor-pointer tw:items-center tw:rounded-lg tw:px-2.5 ${TOOLBAR_TEXT} ${FOCUS}`,
  toolbarButton: `tw:flex tw:h-9 tw:cursor-pointer tw:items-center tw:gap-[7px] tw:rounded-lg tw:px-3 tw:text-[14px] ${TOOLBAR_TEXT} ${FOCUS}`,
} as const;

const RULE_LEVEL = `tw:mt-px tw:h-[25px] tw:min-w-[62px] tw:flex-none tw:cursor-pointer tw:rounded-[7px] tw:text-center tw:text-[13px]/[19.5px] tw:font-semibold ${FOCUS}`;

const CALLOUT =
  'tw:my-2.5 tw:flex tw:gap-[11px] tw:rounded-[10px] tw:px-[15px] tw:py-[11px]';

const TOGGLE_ICON = `tw:flex tw:h-[27px] tw:flex-none tw:cursor-pointer tw:items-center ${FOCUS}`;

const TOGGLE_CONTENT =
  'tw:min-w-0 tw:flex-1 tw:[&>p:first-child]:font-semibold tw:[&>p:first-child]:text-article-text';

const TOGGLE_BODY =
  'tw:[&>:not(:first-child)]:-ml-px tw:[&>:nth-child(2)]:mt-1 tw:[&>p:not(:first-child)]:leading-6 tw:[&>p:nth-child(2):last-child]:min-h-12';

/** The parts of the blocks the page draws itself. */
export const ARTICLE_BLOCK = {
  content: 'tw:relative tw:min-h-[27px] tw:min-w-0 tw:flex-1',
  rule: 'tw:my-2 tw:flex tw:items-start tw:gap-[11px]',
  ruleLevel: {
    must: `${RULE_LEVEL} tw:bg-article-added tw:text-article-added-text`,
    should: `${RULE_LEVEL} tw:bg-article-tint tw:text-article-brand`,
    never: `${RULE_LEVEL} tw:bg-article-removed tw:text-article-removed-text`,
  },
  agents:
    'tw:my-2.5 tw:rounded-xl tw:border tw:border-dashed tw:border-article-line tw:bg-article-panel tw:px-[15px] tw:py-[11px]',
  agentsHeading:
    'tw:mb-[3px] tw:flex tw:items-center tw:gap-2 tw:text-[12px]/[18px] tw:font-medium tw:text-article-brand tw:select-none',
  calloutNote: `${CALLOUT} tw:bg-article-tint`,
  calloutWarning: `${CALLOUT} tw:bg-article-comment`,
  calloutIcon: `tw:h-[26px] tw:flex-none tw:cursor-pointer tw:pt-1 ${FOCUS}`,
  calloutContent: 'tw:min-w-0 tw:flex-1 tw:text-article-text',
  toggle: 'tw:my-[7px] tw:flex tw:items-start tw:gap-[11px]',
  toggleIcon: TOGGLE_ICON,
  toggleOpenIcon: `${TOGGLE_ICON} tw:rotate-90`,
  toggleContent: `${TOGGLE_CONTENT} ${TOGGLE_BODY}`,
  toggleClosedContent: `${TOGGLE_CONTENT} tw:[&>:not(:first-child)]:hidden`,
  table: 'tw:my-2.5',
  tableControls:
    'tw:mt-1 tw:flex tw:items-center tw:gap-2 tw:in-data-[mode=suggesting]:hidden tw:in-data-[mode=viewing]:hidden',
  code: 'tw:my-2.5 tw:rounded-[10px] tw:bg-article-code tw:px-[15px] tw:pt-[9px] tw:pb-[13px]',
  codeLanguage:
    'tw:mb-[5px] tw:text-[12px]/[18px] tw:text-article-text-muted tw:select-none',
  codeText:
    'tw:relative tw:block tw:min-h-[27px] tw:font-mono tw:text-[14px]/[1.65] tw:whitespace-pre-wrap tw:text-article-text',
  /** Said by an empty block. It is drawn by CSS, so it never counts as the article's text. */
  placeholder:
    'tw:pointer-events-none tw:absolute tw:top-0 tw:left-0 tw:font-normal tw:whitespace-nowrap tw:text-article-text-muted tw:select-none tw:before:content-[attr(data-placeholder)]',
} as const;

const MENU_ITEM_HOVER = 'tw:hover:bg-article-tint tw:hover:text-article-text';

const MENU_ITEM_FRAME = `tw:flex tw:w-full tw:cursor-pointer tw:items-center tw:gap-[11px] tw:rounded-lg tw:px-[9px] tw:py-[7px] tw:text-left tw:text-[14px]/[21px] ${FOCUS}`;

const MENU_ITEM = `${MENU_ITEM_FRAME} ${MENU_ITEM_HOVER}`;

const HANDLE_BUTTON = `tw:flex tw:h-[30px] tw:w-7 tw:cursor-pointer tw:items-center tw:justify-center tw:rounded-md tw:hover:bg-article-raised tw:hover:text-article-text ${FOCUS}`;

const SLASH_SIZE = 'tw:max-h-[380px] tw:w-[360px] tw:max-w-[88vw]';

/** The block menu, and the handle beside a block. */
export const BLOCK_MENU_STYLES = {
  slash: `${SLASH_SIZE} tw:left-[70px] tw:overflow-auto tw:p-1.5 tw:[scrollbar-width:thin] tw:max-[1100px]:left-5`,
  group:
    'tw:px-[9px] tw:pt-[9px] tw:pb-1 tw:text-[12px]/[18px] tw:font-medium tw:text-article-text-muted',
  none: 'tw:px-[9px] tw:py-3 tw:text-[12px]/[18px] tw:text-article-text-muted',
  item: `${MENU_ITEM} tw:text-article-text-secondary`,
  itemOn: `${MENU_ITEM} tw:bg-article-tint tw:text-article-text`,
  itemRemove: `${MENU_ITEM_FRAME} tw:text-article-removed-text tw:hover:bg-article-tint`,
  itemName: 'tw:font-medium tw:text-article-text',
  itemHint:
    'tw:ml-auto tw:font-[Menlo,monospace] tw:text-[12px] tw:whitespace-nowrap tw:text-article-text-muted',
  handle:
    'tw:absolute tw:left-3 tw:flex tw:gap-0.5 tw:text-article-text-muted tw:max-[1100px]:hidden',
  handleButton: HANDLE_BUTTON,
  handleButtonOn: `${HANDLE_BUTTON} tw:bg-article-raised tw:text-article-text`,
  actions: 'tw:top-[34px] tw:left-6 tw:w-[250px] tw:p-1.5',
  turnInto:
    'tw:px-[9px] tw:pt-1.5 tw:pb-1 tw:text-[12px]/[18px] tw:text-article-text-muted',
  turnIntoRow: 'tw:flex tw:flex-wrap tw:gap-1 tw:px-1.5 tw:pb-2',
  turnIntoButton: `${BUTTON} tw:h-[30px] tw:px-[9px] tw:text-[13px]/[19.5px] ${NEUTRAL}`,
  turnIntoButtonOn: `${BUTTON} tw:h-[30px] tw:px-[9px] tw:text-[13px]/[19.5px] ${ON}`,
} as const;

const CARD_FRAME =
  'tw:my-2.5 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:text-[14px]/[21px] tw:text-article-text';

const CARD_ICON =
  'tw:flex tw:size-[34px] tw:flex-none tw:items-center tw:justify-center tw:rounded-lg';

/** Something from the catalog, inside an article. */
export const CATALOG_CARD = {
  frame: `${CARD_FRAME} tw:flex tw:flex-wrap tw:items-center tw:gap-[13px] tw:px-4 tw:py-[13px]`,
  icon: `${CARD_ICON} tw:bg-article-tint tw:text-article-brand`,
  iconMuted: `${CARD_ICON} tw:bg-article-inset tw:text-article-text-muted`,
  words: 'tw:min-w-0 tw:flex-[1_1_200px]',
  name: 'tw:block tw:font-semibold tw:wrap-anywhere tw:text-article-text',
  nameMuted:
    'tw:block tw:font-semibold tw:wrap-anywhere tw:text-article-text-muted tw:line-through',
  summary:
    'tw:text-[13px]/[19.5px] tw:wrap-anywhere tw:text-article-text-muted',
  search: 'tw:w-[260px] tw:max-w-full',
  lineageFrame: `${CARD_FRAME} tw:px-[15px] tw:py-[13px]`,
  lineageLabel: 'tw:mb-[9px] tw:text-[12px]/[18px] tw:text-article-text-muted',
  lineage: 'tw:flex tw:flex-wrap tw:items-center tw:gap-[9px]',
  arrow: 'tw:flex-none',
  step: 'tw:flex tw:min-w-0 tw:flex-[1_1_150px] tw:items-center tw:gap-2 tw:rounded-[9px] tw:border tw:border-article-line tw:bg-article-inset tw:px-[11px] tw:py-[9px]',
  stepName: 'tw:text-[13px]/[19.5px] tw:font-medium tw:wrap-anywhere',
} as const;

const IMAGE_AREA =
  'tw:flex tw:h-[150px] tw:items-center tw:justify-center tw:overflow-hidden tw:rounded-lg tw:bg-article-inset tw:text-article-text-muted';

// The shared file view frames itself, in a colour that stays white in dark. The article has its own frame.
const NO_FILE_FRAME = [
  'tw:[&_.file-attachment]:m-0! tw:[&_.file-attachment]:border-0!',
  'tw:[&_.file-attachment]:bg-transparent! tw:[&_.file-attachment]:shadow-none!',
  'tw:[&_.file-content]:bg-transparent! tw:[&_.file-content]:p-0!',
].join(' ');

/** The parts of a verified query and of an image. */
export const ARTICLE_FRAME = {
  query: `${CARD_FRAME} tw:overflow-hidden`,
  queryRow:
    'tw:flex tw:items-center tw:gap-2 tw:pt-2.5 tw:pr-2.5 tw:pb-2 tw:pl-[15px]',
  question: `tw:w-full tw:bg-transparent tw:p-1.5 tw:font-medium tw:text-article-text tw:placeholder:text-article-text-muted ${FOCUS}`,
  sql: 'tw:block tw:min-h-[66px] tw:bg-article-code tw:px-4 tw:py-3 tw:font-mono tw:text-[13px]/[1.65] tw:whitespace-pre-wrap',
  image: `${CARD_FRAME} tw:p-3.5`,
  imageArea: `${IMAGE_AREA} ${NO_FILE_FRAME} tw:[&_img]:max-h-[150px] tw:[&_img]:object-contain tw:[&_button]:bg-transparent tw:[&_button]:after:hidden`,
  imagePrompt:
    'tw:flex tw:h-[150px] tw:items-center tw:justify-center tw:text-[14px]/[21px] tw:font-normal tw:text-article-text-muted',
  imageDescription: `tw:mt-1.5 tw:w-full tw:bg-transparent tw:px-3 tw:py-2 tw:text-article-text-secondary tw:placeholder:text-article-text-muted ${FOCUS}`,
} as const;

const MARKDOWN_TAB =
  'tw:h-[30px] tw:cursor-pointer tw:rounded-[7px] tw:px-3 tw:text-[13px]/[19.5px] tw:font-medium';

const MARKDOWN_TEXT =
  'tw:font-[Geist_Mono,Menlo,monospace] tw:text-[13px]/[1.65] tw:wrap-anywhere tw:whitespace-pre-wrap tw:text-article-text-secondary';

export const MARKDOWN_PANEL = {
  panel:
    'tw:flex tw:h-full tw:w-[540px] tw:flex-none tw:flex-col tw:border-l tw:border-article-line tw:bg-article-side tw:max-[1100px]:w-full',
  top: 'tw:flex tw:items-center tw:gap-2 tw:px-3 tw:py-2.5',
  tabs: 'tw:flex tw:rounded-[9px] tw:border tw:border-article-line tw:p-0.5',
  tab: `${MARKDOWN_TAB} tw:text-article-text-muted ${FOCUS}`,
  tabOn: `${MARKDOWN_TAB} tw:bg-article-tint tw:text-article-brand ${FOCUS}`,
  source: `${MARKDOWN_TEXT} tw:m-0 tw:min-h-0 tw:flex-1 tw:resize-none tw:overflow-auto tw:border-0 tw:bg-transparent tw:px-[18px] tw:py-3.5 tw:outline-none tw:[scrollbar-width:thin]`,
  note: 'tw:border-t tw:border-article-line tw:px-[18px] tw:py-2.5 tw:text-[12px]/[18px] tw:text-article-text-muted',
} as const;

const HISTORY_ROW = `tw:block tw:w-full tw:cursor-pointer tw:rounded-[9px] tw:border tw:px-3 tw:py-2.5 tw:text-left ${FOCUS}`;

/** Two versions of the same text to choose from. */
export const CONFLICT_STYLES = {
  choices:
    'tw:mb-6 tw:grid tw:grid-cols-2 tw:gap-3 tw:max-[1100px]:grid-cols-1',
  choice:
    'tw:min-w-0 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:px-4 tw:pt-3 tw:pb-4',
  top: 'tw:mb-2 tw:flex tw:flex-wrap tw:items-center tw:justify-between tw:gap-2',
  heading: 'tw:text-[14px]/[21px] tw:font-semibold tw:text-article-text',
} as const;

export const HISTORY_STYLES = {
  panel:
    'tw:flex tw:h-full tw:w-[336px] tw:flex-none tw:flex-col tw:border-l tw:border-article-line tw:bg-article-side tw:max-[1100px]:w-full',
  top: 'tw:flex tw:items-center tw:gap-2 tw:pt-3 tw:pr-3 tw:pb-2 tw:pl-4',
  heading: 'tw:text-[16px]/[24px] tw:font-semibold tw:text-article-text',
  tabs: 'tw:inline-flex tw:rounded-[9px] tw:border tw:border-article-line tw:p-0.5',
  list: 'tw:min-h-0 tw:flex-1 tw:overflow-auto tw:px-2 tw:pb-4 tw:[scrollbar-width:thin]',
  row: `${HISTORY_ROW} tw:border-transparent tw:hover:bg-article-raised`,
  rowOn: `${HISTORY_ROW} tw:border-article-selected tw:bg-article-tint`,
  now: 'tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  read: `${ARTICLE_TAG.approved} tw:h-[21px]! tw:text-[11px]!`,
  summary:
    'tw:mt-0.5 tw:block tw:text-[14px]/[21px] tw:text-article-text-secondary',
  author: 'tw:text-[12px]/[18px] tw:text-article-text-muted',
  /** A change that is not of the text. */
  details:
    'tw:px-[13px] tw:py-[7px] tw:text-[12px]/[18px] tw:text-article-text-muted',
  bar: 'tw:flex tw:flex-none tw:flex-wrap tw:items-center tw:gap-x-3 tw:gap-y-2 tw:bg-article-tint tw:px-4 tw:py-[9px]',
  barAuthor: 'tw:text-[13px]/[19.5px] tw:text-article-text-secondary',
} as const;

const WORDS_ADDED =
  'tw:bg-article-added tw:text-article-added-text tw:underline tw:underline-offset-[3px]';

/** What an older version changed, inside its text. */
export const VERSION_MARK = {
  words: {
    added: WORDS_ADDED,
    changed: WORDS_ADDED,
    removed:
      'tw:bg-article-removed tw:text-article-removed-text tw:line-through',
  },
  block: {
    added: 'tw:rounded-[10px] tw:bg-article-added',
    changed: 'tw:rounded-[10px] tw:bg-article-comment',
    removed: 'tw:rounded-[10px] tw:bg-article-removed tw:opacity-75',
  },
} as const;

/** The page shown for an article the person may not open. */
export const ACCESS_REQUEST_STYLES = {
  page: 'tw:flex tw:h-full tw:flex-1 tw:items-center tw:justify-center tw:bg-article-page tw:p-[30px] tw:normal-nums',
  icon: 'tw:flex tw:size-11 tw:items-center tw:justify-center tw:rounded-[11px] tw:bg-article-panel tw:text-article-text-secondary',
  title:
    'tw:mt-4 tw:mb-1.5 tw:text-[26px]/[1.25] tw:font-bold tw:tracking-[-0.015em] tw:text-article-text',
  text: 'tw:text-[15px]/[22.5px] tw:text-article-text-secondary tw:wrap-anywhere',
  reason: `${REVIEW_STYLES.input} tw:mt-4 tw:mb-2.5`,
  sent: 'tw:mt-4 tw:flex tw:items-center tw:gap-2 tw:text-[14px]/[21px] tw:text-article-added-text',
} as const;
