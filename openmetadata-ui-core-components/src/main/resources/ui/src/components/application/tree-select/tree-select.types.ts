/*
 *  Copyright 2025 Collate.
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
import type { FC, FocusEventHandler, ReactNode } from 'react';
import type { Placement } from 'react-aria';

export interface TreeSelectNode<T = unknown> {
  id: string;
  label: string;
  value: string;
  children?: TreeSelectNode<T>[];
  data?: T;
  isLeaf?: boolean;
  disabled?: boolean;
  icon?: ReactNode;
  /** Secondary line rendered under the label, e.g. the parent group of a flat result. */
  description?: ReactNode;
  /** Hover text for the row; defaults to `label`. */
  title?: string;
  /** Additional class name for the icon wrapper. */
  iconClassName?: string;
  allowSelection?: boolean;
  lazyLoad?: boolean;
  isParentMutuallyExclusive?: boolean;
  /** Parent id, for selections seeded before that branch is in the tree. */
  parentId?: string;
  /** Child count displayed as a trailing badge on parent nodes. */
  count?: number;
  /** Set when the loaded children are a truncated page, not the whole branch. */
  hasMoreChildren?: boolean;
  /** Direct-child total; with `children.length` it gives the "N remaining" count. */
  childrenTotal?: number;
  /** Cursor for this branch's next page, echoed back as `after`. */
  childrenCursor?: string;
  /**
   * When true, children of this node are mutually exclusive (radio buttons)
   * and this node itself will not render a selection control.
   * Use this on lazy-loaded parents whose children have `isParentMutuallyExclusive`.
   */
  hasExclusiveChildren?: boolean;
  /**
   * Marks a `disabled` selection as display-only: the lock still keeps the
   * row and chip visible (no remove button, Enter/Backspace/Clear skip it),
   * but a sibling pick in a mutually-exclusive group overrides it rather
   * than freezing the group. Mirrors the backend's exclusion of DERIVED
   * (inherited/implied) labels from mutual-exclusivity enforcement.
   */
  displayOnly?: boolean;
}

export interface TreeSelectDataFetcherParams {
  searchTerm?: string;
  parentId?: string;
  pageSize?: number;
  /** Cursor from the previous page; set only when loading more of a branch. */
  after?: string;
  /** Every descendant in one response; a cascade cannot select a page. */
  loadAll?: boolean;
  signal?: AbortSignal;
}

export interface TreeSelectDataResponse<T = unknown> {
  nodes: TreeSelectNode<T>[];
  hasMore?: boolean;
  total?: number;
  /** Cursor for the next page; required for `hasMore` to be actionable. */
  nextCursor?: string;
}

export type TreeSelectDataFetcher<T = unknown> = (
  params: TreeSelectDataFetcherParams
) => Promise<TreeSelectDataResponse<T>>;

export type TreeSelectTriggerVariant = 'input' | 'button';

/** 'staged' buffers toggles and reports once on Apply; any other close discards. */
export type TreeSelectCommitMode = 'immediate' | 'staged';

/** Arguments handed to `renderTrigger` for a consumer-owned trigger. */
export interface TreeSelectTriggerRenderProps {
  isOpen: boolean;
  toggle: () => void;
  open: () => void;
  close: () => void;
  /** Selected node count — the draft count while staged. */
  selectedCount: number;
}

export interface TreeSelectProps<T = unknown> {
  id?: string;
  'aria-label'?: string;
  /** Label text rendered above the field. */
  label?: string;
  /** Placeholder shown in the trigger when nothing is selected. */
  placeholder?: string;
  /** Helper text rendered below the field. */
  hint?: ReactNode;
  tooltip?: string;
  required?: boolean;
  disabled?: boolean;
  isLoading?: boolean;
  isInvalid?: boolean;
  size?: 'sm' | 'md';
  autoFocus?: boolean;
  className?: string;
  'data-testid'?: string;
  popoverClassName?: string;

  /** Async data source. Called for root nodes, on node expand (lazy load), and on search. */
  fetchData: TreeSelectDataFetcher<T>;
  value?: TreeSelectNode<T> | TreeSelectNode<T>[] | null;
  onChange?: (value: TreeSelectNode<T> | TreeSelectNode<T>[] | null) => void;

  multiple?: boolean;
  /** @default false */
  searchable?: boolean;
  /** @default false */
  lazyLoad?: boolean;
  /** @default true */
  showCheckbox?: boolean;
  /** @default true */
  showIcon?: boolean;
  /**
   * When false, suppresses the expand/collapse chevron entirely — use for flat
   * trees where no node has children (e.g. a classification tag list).
   * @default true
   */
  showExpandIcon?: boolean;
  /** Selecting a node also selects/deselects all of its descendants. @default false */
  cascadeSelection?: boolean;

  /** @default 300 */
  debounceMs?: number;
  /** @default 50 */
  pageSize?: number;

  noDataMessage?: string;
  /** Shown under a branch that loaded no children; defaults to noDataMessage. */
  emptyBranchMessage?: string;
  loadingMessage?: string;
  searchPlaceholder?: string;

  /**
   * Trigger style: 'input' (default) renders a combobox-like search field;
   * 'button' renders a FilterSelect-style button (compact, suitable for
   * filter bars and toolbars).
   * @default 'input'
   */
  triggerVariant?: TreeSelectTriggerVariant;
  /**
   * Extra classes for the built-in `button` trigger — e.g. a max width plus
   * `tw:truncate` so a long label cannot stretch its container.
   */
  triggerClassName?: string;
  /**
   * Let a custom `renderTrigger` stretch to its container. Opt-in: the wrapper
   * is content-sized by default, which is what inline triggers (tag and
   * glossary pickers, TeamsSelectable) expect.
   */
  fullWidthTrigger?: boolean;
  /**
   * Render each selected value in the `input` trigger yourself — e.g. as the
   * domain chip rather than plain label text. Applies to single and multiple
   * alike; when set, the built-in chip/label rendering steps aside so the two
   * cannot disagree.
   */
  renderSelectedItem?: (node: TreeSelectNode<T>) => ReactNode;
  maxVisibleItems?: number;
  /** Condense selected descendants under a selected parent in the trigger only. */
  selectedDisplayStrategy?: 'all' | 'parent';
  onFocus?: FocusEventHandler<HTMLDivElement>;
  onBlur?: FocusEventHandler<HTMLDivElement>;
  /**
   * Handle a failed `fetchData` yourself. Without this the raw error message
   * is toasted, which for an HTTP transport is an untranslated string like
   * "Request failed with status code 500".
   */
  onFetchError?: (error: unknown) => void;
  /**
   * Draw a border around the button-variant trigger. Only applies when
   * `triggerVariant` is `'button'`. Defaults to `false` (borderless text
   * button — the quick-filter look).
   */
  bordered?: boolean;
  /**
   * Show a "Select all" checkbox row at the top of the tree dropdown.
   * Only applies when `multiple` is `true`. @default false
   */
  showSelectAll?: boolean;
  /** @default 'immediate' */
  commitMode?: TreeSelectCommitMode;
  /** Gap between trigger and dropdown, in px. @default 8 */
  offset?: number;
  /**
   * Fixed dropdown placement, e.g. `right top` beside a menu row. Omit to keep
   * the default: below the trigger, mirrored right when there is no room.
   */
  placement?: Placement;
  /** Controls the dropdown; omit to let the component own its open state. */
  isOpen?: boolean;
  onOpenChange?: (open: boolean) => void;
  /** Consumer-owned trigger, rendered in place of the built-in one. */
  renderTrigger?: (props: TreeSelectTriggerRenderProps) => ReactNode;
  /**
   * Leading icon for the built-in `button` trigger (e.g. a domain glyph),
   * mirroring FilterSelect's button. Ignored by the `input` variant.
   */
  triggerIcon?: FC<{ className?: string }>;
  /** Node ids expanded on first render (e.g. a synthetic root shown open). */
  defaultExpandedKeys?: string[];
  /**
   * Cap the visual indent at this tree depth (deeper nodes share that indent).
   * @default 2
   */
  maxIndentLevel?: number;

  onNodeExpand?: (nodeId: string) => void;
  onNodeCollapse?: (nodeId: string) => void;
  onSearch?: (searchTerm: string) => void;

  /**
   * Override the default case-insensitive label match, e.g. to disable
   * client-side filtering when the server already filtered.
   */
  filterNode?: (node: TreeSelectNode<T>, searchTerm: string) => boolean;
}
