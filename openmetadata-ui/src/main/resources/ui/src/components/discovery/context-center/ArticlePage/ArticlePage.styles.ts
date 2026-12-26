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

const TAG_SHAPE =
  'tw:inline-flex tw:items-center tw:gap-[5px] tw:rounded-[7px] tw:border tw:px-[9px] tw:text-[12px]/[18px] tw:font-medium tw:whitespace-nowrap';
const TAG = `${TAG_SHAPE} tw:h-6`;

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

const SMALL_NOTE = 'tw:text-[12px]/[18px] tw:text-article-text-muted';
const ICON_AND_WORDS = 'tw:flex tw:items-center tw:gap-[5px]';

export const ARTICLE_STYLES = {
  archived: `${ARCHIVED_FRAME} tw:bg-article-comment tw:text-[14px]/[21px] tw:text-article-text`,
  page: `tw:relative tw:flex tw:h-full tw:min-w-0 tw:flex-1 tw:flex-col ${PAGE_FRAME} ${DESIGN_TEXT} tw:text-article-text ${SELECTED_TEXT}`,
  header:
    'tw:flex tw:h-[54px] tw:flex-none tw:items-center tw:gap-2 tw:px-4 tw:max-[1100px]:h-auto tw:max-[1100px]:flex-wrap tw:max-[1100px]:px-3.5 tw:max-[1100px]:py-2.5',
  crumb: `tw:cursor-pointer tw:rounded-md tw:px-[7px] tw:py-[5px] tw:text-[13px]/[19.5px] tw:whitespace-nowrap ${CRUMB_COLORS} ${FOCUS}`,
  meta: SMALL_NOTE,
  picker:
    'tw:flex tw:min-w-[220px] tw:cursor-pointer tw:items-center tw:justify-between tw:gap-3',
  select: `tw:h-9 tw:rounded-lg tw:border tw:border-article-line tw:bg-article-page tw:px-2 tw:text-[14px] tw:font-medium tw:text-article-text ${FOCUS}`,
  menu: 'tw:absolute tw:z-20 tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:shadow-article',
  paragraph:
    'tw:text-[14px]/[21px] tw:text-article-text-secondary tw:wrap-anywhere',
  document:
    'tw:relative tw:mx-auto tw:min-w-0 tw:max-w-[876px] tw:flex-1 tw:pt-5 tw:pr-[30px] tw:pb-15 tw:pl-[94px] tw:max-[1100px]:px-5 tw:max-[1100px]:py-7',
  title: `tw:block tw:w-full tw:resize-none tw:overflow-hidden tw:bg-transparent ${TITLE_TEXT} ${TITLE_COLORS}`,
  statusLine:
    'tw:flex tw:flex-wrap tw:items-center tw:gap-x-3.5 tw:gap-y-2 tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  fact: 'tw:flex tw:items-center tw:gap-1.5',
  note: 'tw:flex tw:flex-wrap tw:items-center tw:gap-2 tw:bg-article-tint tw:py-2 tw:pr-2.5 tw:pl-4',
  textButton: `tw:cursor-pointer tw:py-1 ${FOCUS}`,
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

const PROPERTY_CHIP =
  'tw:inline-flex tw:items-center tw:gap-1.5 tw:rounded-[7px] tw:border tw:border-article-line tw:text-[13px]/[19.5px] tw:font-medium';

const PERSON =
  'tw:inline-flex tw:size-7 tw:flex-none tw:items-center tw:justify-center tw:rounded-full tw:border-2 tw:border-article-page tw:text-[10px]/[15px] tw:font-semibold';

/** What is known about an article beside its text, under the title. */
export const ARTICLE_PROPERTY = {
  card: 'tw:mt-3.5 tw:flex tw:items-start tw:gap-4 tw:rounded-xl tw:border tw:border-article-line tw:pt-3.5 tw:pr-3.5 tw:pb-4 tw:pl-[18px]',
  list: 'tw:m-0 tw:flex tw:min-w-0 tw:flex-1 tw:flex-wrap tw:gap-x-7 tw:gap-y-4',
  item: 'tw:relative tw:min-w-0 tw:max-w-full',
  label:
    'tw:mb-[7px] tw:flex tw:items-center tw:gap-[7px] tw:text-[13px]/5 tw:font-normal tw:whitespace-nowrap tw:text-article-text-muted',
  value:
    'tw:m-0 tw:flex tw:min-h-7 tw:flex-wrap tw:items-center tw:gap-1.5 tw:text-[14px]/[21px] tw:text-article-text',
  edit: `tw:-m-[3px] tw:flex tw:cursor-pointer tw:rounded-[5px] tw:p-[3px] tw:text-article-text-muted tw:hover:bg-article-raised tw:hover:text-article-text tw:disabled:cursor-default ${FOCUS}`,
  add: `tw:flex tw:h-7 tw:cursor-pointer tw:items-center tw:gap-1.5 tw:text-[14px]/[21px] tw:font-medium tw:text-article-brand tw:disabled:cursor-default ${FOCUS}`,
  none: 'tw:text-article-text-muted',
  domain: `${PROPERTY_CHIP} tw:h-7 tw:border-l-4 tw:border-l-article-brand tw:pr-2.5 tw:pl-[9px] tw:whitespace-nowrap`,
  chip: `${PROPERTY_CHIP} tw:min-h-7 tw:max-w-full tw:bg-article-inset tw:px-[9px] tw:text-article-text-secondary tw:wrap-anywhere`,
  people: 'tw:flex tw:*:not-first:-ml-[5px]',
  person: `${PERSON} tw:text-white`,
  morePeople: `${PERSON} tw:bg-article-inset tw:text-article-text-secondary`,
  certified: 'tw:flex tw:items-center tw:gap-[7px]',
  more: `${BUTTON} tw:h-[34px] tw:flex-none tw:px-[11px] tw:text-[13px]/[19.5px] ${NEUTRAL}`,
} as const;

/** The colours of the certifications the catalog comes with. */
export const ARTICLE_CERTIFICATION: Partial<Record<string, string>> = {
  'Certification.Gold': 'tw:text-[#d9a514]', // style-guard-allow: the design's own colour, the same in both themes
  'Certification.Silver': 'tw:text-[#9aa3b2]', // style-guard-allow: the design's own colour, the same in both themes
  'Certification.Bronze': 'tw:text-[#b9753f]', // style-guard-allow: the design's own colour, the same in both themes
};

const SOCIAL = `tw:inline-flex tw:h-8 tw:cursor-pointer tw:items-center tw:gap-1.5 tw:px-[11px] tw:text-[13px]/[19.5px] tw:font-medium ${FOCUS}`;
const SOCIAL_OFF = 'tw:text-article-text-secondary tw:hover:bg-article-raised';
const SOCIAL_FILLED = 'tw:[&_path]:fill-current tw:[&_path]:[fill-opacity:.25]';
const SOCIAL_PICKED = 'tw:bg-article-tint tw:text-article-brand';
const SOCIAL_ON = `${SOCIAL_PICKED} ${SOCIAL_FILLED}`;
const SOCIAL_FOLLOW = 'tw:rounded-lg tw:border tw:border-article-line';

/** Voting on and following an article. */
export const ARTICLE_SOCIAL = {
  row: 'tw:mt-3 tw:flex tw:items-center tw:gap-2',
  votes:
    'tw:inline-flex tw:divide-x tw:divide-article-line tw:overflow-hidden tw:rounded-lg tw:border tw:border-article-line',
  vote: `${SOCIAL} ${SOCIAL_OFF}`,
  voteOn: `${SOCIAL} ${SOCIAL_PICKED}`,
  voteAgainst: `${SOCIAL} tw:bg-article-comment tw:text-article-text`,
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

const TAG_APPROVED =
  'tw:border-article-added-line tw:bg-article-added tw:text-article-added-text';
const TAG_INFO =
  'tw:border-transparent tw:bg-article-tint tw:text-article-brand';
const TAG_GONE =
  'tw:border-article-line tw:bg-article-inset tw:text-article-text-muted';

export const ARTICLE_TAG = {
  approved: `${TAG} ${TAG_APPROVED}`,
  info: `${TAG} ${TAG_INFO}`,
  waiting: `${TAG} tw:border-article-comment-line/40 tw:bg-article-comment tw:text-article-text`,
  failed: `${TAG} ${TAG_GONE}`,
  warning: `${TAG} tw:border-transparent tw:bg-article-comment tw:text-article-comment-line`,
  agent:
    'tw:inline-flex tw:h-5 tw:items-center tw:rounded-[7px] tw:bg-article-tint tw:px-[7px] tw:text-[11px]/[16.5px] tw:font-medium tw:whitespace-nowrap tw:text-article-brand',
} as const;

const RAIL_PANEL = [
  'tw:invisible tw:absolute tw:left-2.5 tw:max-h-[min(72%,560px)] tw:w-[272px] tw:-translate-x-1.5 tw:overflow-y-auto tw:overscroll-contain tw:rounded-xl',
  'tw:border tw:border-article-line tw:bg-article-panel tw:p-2.5 tw:opacity-0 tw:shadow-article tw:[scrollbar-width:thin]',
  'tw:motion-safe:transition-[opacity,transform,visibility] tw:motion-safe:duration-[130ms]',
].join(' ');
const RAIL_PANEL_OPEN = [
  'tw:peer-hover:visible tw:peer-hover:translate-x-0 tw:peer-hover:opacity-100 tw:peer-focus-visible:visible tw:peer-focus-visible:translate-x-0',
  'tw:peer-focus-visible:opacity-100 tw:hover:visible tw:hover:translate-x-0 tw:hover:opacity-100 tw:focus-within:visible tw:focus-within:translate-x-0',
  'tw:focus-within:opacity-100 tw:group-data-open/contents:visible tw:group-data-open/contents:translate-x-0 tw:group-data-open/contents:opacity-100',
].join(' ');

/** Where someone is in the article: lines at its left edge that open into its headings. */
export const ARTICLE_CONTENTS = {
  nav: 'tw:group/contents tw:absolute tw:inset-y-0 tw:left-0 tw:z-24 tw:flex tw:w-0 tw:items-center tw:max-[1100px]:hidden',
  rail: [
    'tw:peer tw:absolute tw:left-0 tw:flex tw:max-h-[80%] tw:w-[30px] tw:cursor-pointer tw:flex-col tw:items-start tw:justify-center tw:overflow-hidden',
    `tw:py-2.5 tw:pl-[11px] tw:group-has-[[data-contents-panel]:hover]/contents:opacity-0 tw:group-data-open/contents:opacity-0 ${FOCUS}`,
  ].join(' '),
  line: 'tw:block tw:h-0.5 tw:flex-none tw:rounded-xs tw:bg-article-text-muted tw:opacity-65',
  lineOn:
    'tw:block tw:h-0.5 tw:flex-none tw:rounded-xs tw:bg-article-text tw:opacity-100',
  panel: `${RAIL_PANEL} ${RAIL_PANEL_OPEN}`,
  list: 'tw:ml-[5px] tw:border-l tw:border-article-line',
  entry: 'tw:relative',
  entryOn:
    'tw:relative tw:before:absolute tw:before:inset-y-[7px] tw:before:-left-0.5 tw:before:z-1 tw:before:w-[3px] tw:before:rounded-xs tw:before:bg-article-text',
  link: [
    'tw:relative tw:ml-[5px] tw:block tw:w-[calc(100%-5px)] tw:cursor-pointer tw:truncate tw:rounded-[7px] tw:py-1.5 tw:pr-[9px] tw:text-left',
    'tw:text-[14px]/5 tw:text-article-text-muted tw:hover:bg-article-raised tw:hover:text-article-text tw:aria-[current=true]:font-medium',
    `tw:aria-[current=true]:text-article-text ${FOCUS}`,
  ].join(' '),
} as const;

/** The menu of what someone does with the text. */
export const ARTICLE_MODE = {
  button: `${BUTTON} tw:h-9 tw:gap-2! tw:pr-2.5 tw:pl-3 tw:text-[14px]/[21px] ${NEUTRAL}`,
  menu: `${ARTICLE_STYLES.menu} tw:top-[42px] tw:right-0 tw:w-[290px] tw:max-w-[88vw] tw:p-1.5`,
  item: [
    'tw:flex tw:w-full tw:cursor-pointer tw:items-start tw:gap-[11px] tw:rounded-lg tw:px-2.5 tw:py-[9px] tw:text-left tw:text-[14px]/[21px]',
    'tw:text-article-text-secondary tw:hover:bg-article-tint tw:hover:text-article-text tw:aria-checked:bg-article-tint tw:aria-checked:text-article-text',
    `${FOCUS}`,
  ].join(' '),
  name: 'tw:block tw:font-medium tw:text-article-text',
  description: 'tw:block tw:text-[13px]/[1.45] tw:text-article-text-muted',
} as const;

/** A list to choose from, with an arrow of its own: the browser's sits against the edge. */
export const ARTICLE_SELECT = {
  frame: 'tw:relative tw:inline-flex tw:flex-none',
  control: `tw:cursor-pointer tw:appearance-none tw:pr-8 tw:pl-3 ${ARTICLE_STYLES.select}`,
  arrow:
    'tw:pointer-events-none tw:absolute tw:top-1/2 tw:right-3 tw:-translate-y-1/2',
} as const;

/** A tag that is also a picker: the list of the browser opens from an invisible one on top. */
export const ARTICLE_STATUS = {
  pickable:
    'tw:relative tw:has-focus-visible:outline-2 tw:has-focus-visible:outline-offset-1 tw:has-focus-visible:outline-article-selected',
  select: 'tw:absolute tw:inset-0 tw:cursor-pointer tw:opacity-0',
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
  // The editor's grey for a selected block would show around these. Their own border says it.
  'tw:[&_.node-catalogItem]:bg-transparent!',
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
  'tw:[&_table]:w-full tw:[&_table]:table-fixed tw:[&_table]:border-separate tw:[&_table]:border-spacing-0',
  'tw:[&_table]:rounded-[10px] tw:[&_table]:border tw:[&_table]:border-article-line',
  'tw:[&_:is(td,th)]:relative tw:[&_:is(td,th)]:border-r tw:[&_:is(td,th)]:border-b tw:[&_:is(td,th)]:border-article-line tw:[&_:is(td,th)]:px-[13px] tw:[&_:is(td,th)]:py-[9px]',
  'tw:[&_:is(td,th)]:text-left tw:[&_:is(td,th)]:align-top tw:[&_:is(td,th)]:text-[15px]/[1.55] tw:[&_:is(td,th)_p]:min-h-[1.55em]',
  'tw:[&_tr>:last-child]:border-r-0 tw:[&_tr:last-child>*]:border-b-0 tw:[&_.selectedCell]:bg-article-tint',
  'tw:[&_th]:bg-article-raised tw:[&_th]:font-medium tw:[&_th]:text-article-text-muted',
  'tw:[&_tr:first-child>:first-child]:rounded-tl-[9px] tw:[&_tr:first-child>:last-child]:rounded-tr-[9px]',
  'tw:[&.ProseMirror-focused_[data-current-cell]]:outline-2 tw:[&.ProseMirror-focused_[data-current-cell]]:-outline-offset-1',
  'tw:[&.ProseMirror-focused_[data-current-cell]]:outline-article-selected tw:[&.ProseMirror-focused_th[data-current-cell]]:text-article-text',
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

const SUGGESTED_FRAME =
  'tw:relative tw:my-2 tw:min-w-0 tw:rounded-[10px] tw:border tw:border-article-added-line tw:bg-article-added/40 tw:px-3.5 tw:py-2';

/** A new block somebody suggests, shown in the text as it would look there. */
export const SUGGESTED_BLOCK = {
  new: `${SUGGESTED_FRAME} tw:border-dashed`,
  suggested: `${SUGGESTED_FRAME} tw:flex tw:items-start tw:gap-2`,
  suggestedSelected: `${SUGGESTED_FRAME} tw:flex tw:items-start tw:gap-2 tw:outline-2 tw:outline-article-added-text`,
  actions: 'tw:mt-2 tw:flex tw:items-center tw:gap-2',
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

/** The comments column before anyone wrote in it. */
export const NO_REVIEWS_STYLES = {
  frame: 'tw:px-1 tw:pt-[58px] tw:pb-6',
  title: 'tw:mb-0 tw:text-[15px]/[1.4] tw:font-semibold tw:text-article-text',
  text: 'tw:mt-[3px] tw:text-[13px]/[1.55] tw:text-article-text-muted',
  notLoaded: 'tw:flex tw:items-center tw:gap-2.5 tw:px-1 tw:py-2.5',
  notLoadedText:
    'tw:mb-0 tw:min-w-0 tw:flex-1 tw:text-[13px]/[1.55] tw:text-article-text-muted',
  actions:
    'tw:mt-4 tw:divide-y tw:divide-article-line tw:overflow-hidden tw:rounded-xl tw:border tw:border-article-line',
  action: [
    'tw:flex tw:w-full tw:cursor-pointer tw:items-center tw:gap-3 tw:bg-article-panel tw:px-[13px] tw:py-[11px] tw:text-left tw:text-article-text',
    'tw:hover:bg-article-raised tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2 tw:focus-visible:outline-article-selected',
  ].join(' '),
  actionIcon:
    'tw:flex tw:size-[34px] tw:flex-none tw:items-center tw:justify-center tw:rounded-lg tw:bg-article-tint tw:text-article-brand',
  actionName: 'tw:block tw:text-[14px]/[1.4] tw:font-medium',
  actionHint: 'tw:block tw:text-[13px]/[1.4] tw:text-article-text-muted',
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
  code: 'tw:my-2.5 tw:rounded-[10px] tw:bg-article-code tw:px-[15px] tw:pt-[9px] tw:pb-[13px]',
  codeLanguage:
    'tw:mb-[5px] tw:text-[12px]/[18px] tw:text-article-text-muted tw:select-none',
  codeText:
    'tw:relative tw:block tw:min-h-[27px] tw:font-mono tw:text-[14px]/[1.65] tw:whitespace-pre-wrap tw:text-article-text',
  /** Said by an empty block. It is drawn by CSS, so it never counts as the article's text. */
  placeholder:
    'tw:pointer-events-none tw:absolute tw:top-0 tw:left-0 tw:font-normal tw:whitespace-nowrap tw:text-article-text-muted tw:select-none tw:before:content-[attr(data-placeholder)]',
} as const;

/** Only who edits the text changes a table; in Suggesting its words can be suggested. */
const TABLE_CONTROL = [
  'tw:hidden tw:in-data-[mode=editing]:flex tw:absolute tw:z-3 tw:cursor-pointer tw:items-center tw:justify-center tw:border tw:bg-article-panel',
  'tw:text-article-text-secondary tw:opacity-0 tw:motion-safe:transition-opacity tw:motion-safe:duration-[120ms]',
].join(' ');
const TABLE_CONTROL_ON =
  'tw:hover:border-article-check tw:hover:bg-article-check tw:hover:text-white tw:aria-expanded:border-article-check tw:aria-expanded:bg-article-check tw:aria-expanded:text-white';
const TABLE_HANDLE = `${TABLE_CONTROL} ${TABLE_CONTROL_ON} tw:rounded-[7px] tw:border-article-text-muted tw:hover:opacity-100 tw:focus-visible:opacity-100 tw:aria-expanded:opacity-100 ${FOCUS}`;
const TABLE_ADD = [
  `${TABLE_CONTROL} ${TABLE_CONTROL_ON} tw:size-[23px] tw:rounded-full tw:border-article-line tw:group-hover/table:opacity-100`,
  'tw:group-has-[[data-current-cell]]/table:in-[.ProseMirror-focused]:opacity-100 tw:group-has-[[role=menu]]/table:opacity-100',
  `tw:focus-visible:opacity-100 ${FOCUS}`,
].join(' ');

/** A table, and what changes its rows and columns. */
export const ARTICLE_TABLE = {
  frame: 'tw:group/table tw:relative tw:mt-3.5 tw:mb-[18px]',
  // Room for the handles, which stand out over the edges of the table.
  scroller:
    'tw:-mx-3.5 tw:-mt-3 tw:-mb-3.5 tw:overflow-x-auto tw:px-3.5 tw:pt-3 tw:pb-3.5',
  columnHandle: `${TABLE_HANDLE} tw:-top-[9px] tw:left-1/2 tw:-ml-[13px] tw:h-[17px] tw:w-[26px] tw:data-pointed:opacity-100 tw:in-[.ProseMirror-focused_[data-current-column]]:opacity-100`,
  rowHandle: `${TABLE_HANDLE} tw:top-1/2 tw:-left-[9px] tw:-mt-[13px] tw:h-[26px] tw:w-[17px] tw:in-[tr:hover]:opacity-100 tw:in-[.ProseMirror-focused_[data-current-row]]:opacity-100`,
  resizer: [
    'tw:hidden tw:in-data-[mode=editing]:block tw:absolute tw:top-0 tw:-right-[5px] tw:-bottom-px tw:z-2 tw:w-[9px] tw:cursor-col-resize tw:touch-none',
    'tw:after:absolute tw:after:inset-y-0 tw:after:left-[3px] tw:after:w-[3px] tw:after:bg-article-selected tw:after:opacity-0',
    'tw:motion-safe:after:transition-opacity tw:motion-safe:after:duration-[120ms] tw:hover:after:opacity-100',
  ].join(' '),
  addColumn: `${TABLE_ADD} tw:top-2.5 tw:-right-[27px]`,
  addRow: `${TABLE_ADD} tw:-bottom-3 tw:-left-[11px]`,
  menu: `${ARTICLE_STYLES.menu} tw:z-50! tw:w-[214px] tw:p-1.5`,
  menuItem:
    'tw:disabled:cursor-default tw:disabled:opacity-40 tw:disabled:hover:bg-transparent',
  columnPlaceholder: `${ARTICLE_BLOCK.placeholder} tw:font-medium! tw:not-in-data-[mode=editing]:hidden`,
} as const;

const MENU_ITEM_HOVER = 'tw:hover:bg-article-tint tw:hover:text-article-text';

const MENU_ITEM_FRAME = `tw:flex tw:w-full tw:cursor-pointer tw:items-center tw:gap-[11px] tw:rounded-lg tw:px-[9px] tw:py-[7px] tw:text-left tw:text-[14px]/[21px] ${FOCUS}`;

const MENU_ITEM = `${MENU_ITEM_FRAME} ${MENU_ITEM_HOVER}`;

const HANDLE_BUTTON = `tw:flex tw:h-[30px] tw:w-7 tw:cursor-pointer tw:items-center tw:justify-center tw:rounded-md tw:hover:bg-article-raised tw:hover:text-article-text ${FOCUS}`;

const SLASH_SIZE = 'tw:max-h-[380px] tw:w-[360px] tw:max-w-[88vw]';

/** The block menu, and the handle beside a block. */
export const BLOCK_MENU_STYLES = {
  slash: `${SLASH_SIZE} tw:left-[94px] tw:overflow-auto tw:p-1.5 tw:[scrollbar-width:thin] tw:max-[1100px]:left-5`,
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
    'tw:absolute tw:left-9 tw:flex tw:gap-0.5 tw:text-article-text-muted tw:max-[1100px]:hidden',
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
  'tw:in-[.ProseMirror-selectednode]:border-article-selected tw:relative tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel ' +
  'tw:px-4 tw:py-3.5 tw:text-[14px]/[21px] tw:text-article-text';

const TAG_BESIDE_NAME = `${TAG_SHAPE} tw:h-[21px]`;
const CARD_NAME = 'tw:font-semibold tw:wrap-anywhere';

const CARD_NOTE =
  'tw:flex tw:min-h-[46px] tw:w-full tw:items-center tw:gap-[11px] tw:rounded-[10px] tw:bg-article-panel tw:px-[15px] tw:text-left tw:text-[15px]/[22.5px] tw:text-article-text-muted';

const CARD_TOOLS = 'tw:flex tw:rounded-lg tw:bg-article-panel';
const SHOWN_IN_USE =
  'tw:opacity-0 tw:transition-opacity tw:duration-[120ms] tw:motion-reduce:transition-none tw:group-hover/item:opacity-100 tw:focus-within:opacity-100 tw:[@media(hover:none)]:opacity-100';

/** Something from the catalog, inside an article. */
export const CATALOG_CARD = {
  block: 'tw:group/item tw:relative tw:my-[9px]',
  note: CARD_NOTE,
  noteButton: `${CARD_NOTE} tw:cursor-pointer tw:hover:bg-article-raised tw:hover:text-article-text-secondary ${FOCUS}`,
  frame: CARD_FRAME,
  row: 'tw:flex tw:items-start tw:gap-[13px]',
  icon: 'tw:flex tw:size-[34px] tw:flex-none tw:items-center tw:justify-center tw:rounded-lg tw:bg-article-tint tw:text-article-brand',
  words: 'tw:min-w-0 tw:flex-1',
  title: 'tw:flex tw:flex-wrap tw:items-center tw:gap-2',
  name: `${CARD_NAME} tw:text-article-text`,
  nameGone: `${CARD_NAME} tw:text-article-text-muted tw:line-through`,
  approved: `${TAG_BESIDE_NAME} ${TAG_APPROVED}`,
  info: `${TAG_BESIDE_NAME} ${TAG_INFO}`,
  gone: `${TAG_BESIDE_NAME} ${TAG_GONE}`,
  place: 'tw:text-[13px]/[19.5px] tw:wrap-anywhere tw:text-article-text-muted',
  description:
    'tw:mt-[5px] tw:line-clamp-3 tw:text-[14px]/[21px] tw:wrap-anywhere tw:text-article-text-secondary',
  facts:
    'tw:mt-[9px] tw:flex tw:flex-wrap tw:items-center tw:gap-x-3.5 tw:gap-y-[7px] tw:text-[13px]/[19.5px] tw:text-article-text-secondary',
  owner: 'tw:flex tw:items-center tw:gap-1.5',
  team: 'tw:flex tw:size-5 tw:flex-none tw:items-center tw:justify-center tw:rounded-full tw:text-[9px] tw:font-semibold tw:text-white',
  tier: [
    'tw:inline-flex tw:min-h-[23px] tw:items-center tw:gap-1.5 tw:rounded-[7px] tw:border',
    'tw:border-article-line tw:bg-article-inset tw:px-[7px] tw:text-[12px]/[18px] tw:font-medium tw:text-article-text-secondary',
  ].join(' '),
  certified: ICON_AND_WORDS,
  tools: `${CARD_TOOLS} ${SHOWN_IN_USE} tw:absolute tw:right-[9px] tw:bottom-2`,
  toolsInRow: `${CARD_TOOLS} ${SHOWN_IN_USE} tw:-my-[5px] tw:ml-auto`,
  lineageOf: 'tw:mb-2.5 tw:flex tw:items-center tw:gap-2 tw:text-[14px]/[21px]',
  lineageLabel: SMALL_NOTE,
  lineage: 'tw:flex tw:flex-wrap tw:items-center tw:gap-[9px]',
  arrow: 'tw:flex-none',
  step: [
    'tw:flex tw:min-w-0 tw:flex-[1_1_150px] tw:items-center tw:gap-2',
    'tw:rounded-[9px] tw:border tw:border-article-line tw:bg-article-inset tw:px-[11px] tw:py-[9px]',
  ].join(' '),
  stepName: 'tw:text-[13px]/[19.5px] tw:font-medium tw:wrap-anywhere',
} as const;

const PICKER_ROW =
  'tw:flex tw:min-h-[50px] tw:w-full tw:cursor-pointer tw:items-center tw:gap-[11px] tw:rounded-[9px] tw:px-[11px] tw:py-1.5 tw:text-left';
const PICKER_TAB =
  'tw:inline-flex tw:h-8 tw:flex-none tw:cursor-pointer tw:items-center tw:rounded-[7px] tw:px-[11px] tw:text-[14px]/[21px] tw:font-medium tw:whitespace-nowrap';

/** Choosing what a catalog block shows, inside the block itself. */
export const CATALOG_PICKER = {
  frame: 'tw:relative tw:z-45 tw:text-article-text',
  field:
    'tw:flex tw:h-[46px] tw:items-center tw:gap-[11px] tw:rounded-[10px] tw:border tw:border-article-selected tw:bg-article-panel tw:pr-[13px] tw:pl-[15px] tw:text-article-text-muted',
  input: [
    'tw:h-full tw:min-w-0 tw:flex-1 tw:border-0 tw:bg-transparent',
    'tw:p-0 tw:text-[15px] tw:text-article-text tw:outline-none tw:placeholder:text-article-text-muted',
  ].join(' '),
  key: [
    'tw:inline-flex tw:h-5 tw:min-w-[26px] tw:flex-none tw:items-center tw:justify-center',
    'tw:rounded-md tw:border tw:border-article-line tw:px-1.5 tw:text-[11px] tw:font-medium tw:text-article-text-secondary',
  ].join(' '),
  menu: 'tw:absolute tw:inset-x-0 tw:top-[52px] tw:overflow-hidden tw:rounded-xl tw:border tw:border-article-line tw:bg-article-panel tw:shadow-article',
  tabs: 'tw:flex tw:items-center tw:gap-1.5 tw:border-b tw:border-article-line tw:px-2 tw:py-[7px]',
  tabList:
    'tw:flex tw:min-w-0 tw:flex-1 tw:gap-1.5 tw:overflow-x-auto tw:[scrollbar-width:none]',
  tab: `${PICKER_TAB} tw:text-article-text-secondary tw:hover:bg-article-raised`,
  tabOn: `${PICKER_TAB} tw:bg-article-line tw:text-article-text`,
  switch:
    'tw:flex tw:flex-none tw:items-center tw:gap-[7px] tw:pl-2 tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  list: 'tw:max-h-[308px] tw:overflow-y-auto tw:px-1.5 tw:pb-[7px] tw:[scrollbar-width:thin]',
  group:
    'tw:px-2.5 tw:pt-[9px] tw:pb-1 tw:text-[13px]/[19.5px] tw:font-medium tw:text-article-text-muted',
  row: PICKER_ROW,
  rowOn: `${PICKER_ROW} tw:bg-article-picked`,
  rowIcon:
    'tw:flex tw:size-[29px] tw:flex-none tw:items-center tw:justify-center tw:rounded-md tw:bg-article-tint tw:text-article-brand',
  rowName:
    'tw:flex tw:min-w-0 tw:items-center tw:gap-2 tw:text-[14px]/5 tw:font-medium',
  match: 'tw:text-article-brand',
  chip: 'tw:flex-none tw:rounded-[5px] tw:bg-article-inset tw:px-1.5 tw:text-[12px]/[18px] tw:font-medium tw:text-article-text-secondary',
  detail:
    'tw:block tw:truncate tw:text-[13px]/[18px] tw:text-article-text-muted',
  value: 'tw:flex-none tw:text-[14px]/[21px] tw:font-medium',
  note: 'tw:px-[11px] tw:py-[18px] tw:text-[12px]/[18px] tw:text-article-text-muted',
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
  list: 'tw:min-h-0 tw:flex-1 tw:overflow-auto tw:px-2 tw:pb-4 tw:[scrollbar-width:thin]',
  row: `${HISTORY_ROW} tw:border-transparent tw:hover:bg-article-raised`,
  rowOn: `${HISTORY_ROW} tw:border-article-selected tw:bg-article-tint`,
  now: 'tw:text-[13px]/[19.5px] tw:text-article-text-muted',
  read: `${ARTICLE_TAG.approved} tw:h-[21px]! tw:text-[11px]!`,
  summary:
    'tw:mt-0.5 tw:block tw:text-[14px]/[21px] tw:text-article-text-secondary',
  author: SMALL_NOTE,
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
