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
import {
  ChevronDown,
  Folder,
  NoSearch,
  RefreshCw01,
  Search,
  XClose,
} from '../../../icons';
import {
  DropdownSearchField,
  DropdownStagedFooter,
  DropdownStatusFooter,
  selectedTriggerClassName,
  TriggerCountBadge,
} from '../filter-select/filter-select.shared';
import {
  type MouseEvent,
  type ReactElement,
  type RefObject,
  useCallback,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  Fragment,
} from 'react';
import { FocusScope } from 'react-aria';
import type { Key, Selection } from 'react-aria-components';
import { Button } from '@/components/base/buttons/button';
import { ButtonUtility } from '@/components/base/buttons/button-utility';
import { Dropdown } from '@/components/base/dropdown/dropdown';
import { Checkbox } from '@/components/base/checkbox/checkbox';
import { HintText } from '@/components/base/input/hint-text';
import { Label } from '@/components/base/input/label';
import { FeaturedIcon } from '@/components/foundations/featured-icon/featured-icon';
import { sizes } from '@/components/base/select/select';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx } from '@/utils/cx';
import { Tree } from '../tree/tree';
import {
  TreeSelectEmptyItemContent,
  TreeSelectLoadMoreItemContent,
  TreeSelectTreeItemContent,
} from './tree-select-node';
import type { TreeSelectNode, TreeSelectProps } from './tree-select.types';
import { useTreeSelectData } from './use-tree-select-data';
import {
  getVisibleNodeIds,
  useTreeSelectSearch,
} from './use-tree-select-search';
import {
  getNodeSelectionState,
  hasExclusiveChildren,
  useTreeSelectSelection,
} from './use-tree-select-selection';

/** Row id of a branch's load-more item; a real node is matched first. */
const LOAD_MORE_SUFFIX = '__more';
/** Row id of the root listing's load-more item. Null byte: no node can collide. */
const ROOT_LOAD_MORE_ID = '\u0000root__more';

/** `tw:w-80` on the chrome dropdown, needed before it renders to pick a side. */
export const DROPDOWN_CHROME_WIDTH = 320;
/** Matches react-aria's default overlay `containerPadding`. */
const VIEWPORT_PADDING = 12;

type DropdownPlacement = 'bottom left' | 'bottom right';

// Left edge of the trigger, mirrored right when there is no room on screen.
// Width is measured: `--trigger-width` is unset for a bare Popover + triggerRef.
export const useDropdownPlacement = (
  triggerRef: RefObject<HTMLElement | null>,
  isOpen: boolean,
  width?: number
): { placement: DropdownPlacement; triggerWidth?: number } => {
  const [placement, setPlacement] = useState<DropdownPlacement>('bottom left');
  const [triggerWidth, setTriggerWidth] = useState<number>();

  useEffect(() => {
    if (!isOpen) {
      return;
    }

    const measure = () => {
      const rect = triggerRef.current?.getBoundingClientRect();
      if (!rect) {
        return;
      }
      setTriggerWidth(rect.width);
      const needed = (width ?? rect.width) + VIEWPORT_PADDING;
      const fitsRight = window.innerWidth - rect.left >= needed;
      const fitsLeft = rect.right >= needed;
      setPlacement(!fitsRight && fitsLeft ? 'bottom right' : 'bottom left');
    };

    measure();
    window.addEventListener('resize', measure);

    // The trigger can reflow while open, e.g. a grid cell editor mounting its
    // buttons beside it, and a width measured once would then be stale.
    const observer = new ResizeObserver(measure);
    if (triggerRef.current) {
      observer.observe(triggerRef.current);
    }

    return () => {
      window.removeEventListener('resize', measure);
      observer.disconnect();
    };
  }, [isOpen, width, triggerRef]);

  return { placement, triggerWidth };
};

const shouldLazyLoad = <T,>(
  node: TreeSelectNode<T> | undefined,
  componentLazyLoad: boolean
): boolean => {
  if (!node) {
    return componentLazyLoad;
  }

  return (
    node.lazyLoad !== false && (node.lazyLoad === true || componentLazyLoad)
  );
};

const findNode = <T,>(
  nodes: TreeSelectNode<T>[],
  id: string
): TreeSelectNode<T> | undefined => {
  for (const node of nodes) {
    if (node.id === id) {
      return node;
    }
    const found = node.children && findNode(node.children, id);
    if (found) {
      return found;
    }
  }

  return undefined;
};

const toArray = <T,>(
  value: TreeSelectNode<T> | TreeSelectNode<T>[] | null | undefined
): TreeSelectNode<T>[] => {
  if (!value) {
    return [];
  }

  return Array.isArray(value) ? value : [value];
};

const filterTreeToSelected = <T,>(
  nodes: TreeSelectNode<T>[],
  selectedIds: Set<string>
): TreeSelectNode<T>[] => {
  const result: TreeSelectNode<T>[] = [];
  for (const node of nodes) {
    const filteredChildren = node.children
      ? filterTreeToSelected(node.children, selectedIds)
      : [];
    if (selectedIds.has(node.id) || filteredChildren.length > 0) {
      result.push(
        filteredChildren.length > 0
          ? { ...node, children: filteredChildren }
          : node
      );
    }
  }

  return result;
};

// Ids of every node that has children, so a branch can be opened wholesale.
const collectParentKeys = <T,>(
  nodes: TreeSelectNode<T>[],
  keys: Set<Key>
): Set<Key> => {
  for (const node of nodes) {
    if (node.children?.length) {
      keys.add(node.id);
      collectParentKeys(node.children, keys);
    }
  }

  return keys;
};

const collectSelectableNodes = <T,>(
  nodes: TreeSelectNode<T>[]
): TreeSelectNode<T>[] => {
  const result: TreeSelectNode<T>[] = [];
  for (const node of nodes) {
    if (node.allowSelection !== false && !hasExclusiveChildren(node)) {
      result.push(node);
    }
    if (node.children) {
      result.push(
        ...collectSelectableNodes(
          node.children.filter(
            (child) =>
              !child.isParentMutuallyExclusive && !hasExclusiveChildren(child)
          )
        )
      );
    }
  }

  return result;
};

const collectDisabledIds = <T,>(
  nodes: TreeSelectNode<T>[],
  ids: Set<string>
): Set<string> => {
  for (const node of nodes) {
    if (node.disabled) {
      ids.add(node.id);
    }
    if (node.children) {
      collectDisabledIds(node.children, ids);
    }
  }

  return ids;
};

export const TreeSelect = <T = unknown,>({
  label,
  id,
  'aria-label': ariaLabel,
  placeholder,
  hint,
  tooltip,
  required,
  disabled = false,
  isInvalid = false,
  size = 'sm',
  autoFocus,
  className,
  'data-testid': dataTestId,
  popoverClassName,
  fetchData,
  value,
  onChange,
  multiple = false,
  searchable = false,
  lazyLoad = false,
  showCheckbox = true,
  showExpandIcon = true,
  showIcon = true,
  cascadeSelection = false,
  debounceMs = 300,
  pageSize = 50,
  noDataMessage,
  emptyBranchMessage,
  loadingMessage,
  searchPlaceholder,
  triggerVariant = 'input',
  triggerClassName,
  fullWidthTrigger = false,
  onFetchError,
  renderSelectedItem,
  isLoading = false,
  maxVisibleItems,
  selectedDisplayStrategy = 'all',
  onFocus,
  onBlur,
  bordered = false,
  showSelectAll = false,
  commitMode = 'immediate',
  offset,
  placement,
  isOpen: controlledIsOpen,
  onOpenChange,
  renderTrigger,
  triggerIcon,
  onNodeExpand,
  onNodeCollapse,
  defaultExpandedKeys,
  maxIndentLevel,
  onSearch,
  filterNode,
}: TreeSelectProps<T>): ReactElement => {
  const { t } = useCoreTranslation();
  const treeId = useId();
  const inputId = id ?? `${treeId}-input`;
  const [pendingTreeFocus, setPendingTreeFocus] = useState<
    'first' | 'last' | null
  >(null);
  const [internalOpen, setInternalOpen] = useState(false);
  const isOpen = controlledIsOpen ?? internalOpen;
  const [expandedKeys, setExpandedKeys] = useState<Set<Key>>(
    () => new Set(defaultExpandedKeys ?? [])
  );
  const [showSelectedOnly, setShowSelectedOnly] = useState(false);
  const triggerRef = useRef<HTMLDivElement>(null);
  const popoverRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const prevValueKeyRef = useRef<string | undefined>(undefined);
  // Armed until a focus event consumes it; a timed reset loses the race and reopens.
  const skipNextFocusOpen = useRef(false);
  // What was expanded before a search took over, restored when it clears.
  const preSearchExpandedRef = useRef<Set<Key> | null>(null);
  // Parents already opened for this search, so a later result never reopens one.
  const autoExpandedRef = useRef<Set<Key>>(new Set());
  const lastSearchRef = useRef('');
  // Which defaultExpandedKeys have been applied. Per-key, not a single boolean:
  // the keys form an ancestor chain and a lazy tree only reveals one level per
  // fetch, so deeper keys do not exist yet on the pass that applies the root.
  // Each key is still applied at most once, so a later user collapse sticks.
  const appliedDefaultExpandRef = useRef<Set<Key>>(new Set());
  // Stable root IDs captured before any search replaces treeData, so
  // displayedSelectedCount is not zeroed out while the user is searching.
  const [stableRootIds, setStableRootIds] = useState<Set<string>>(new Set());

  const isCustomTrigger = Boolean(renderTrigger);
  const isButtonVariant = !isCustomTrigger && triggerVariant === 'button';
  // Button and custom triggers put search, width and footer in the dropdown.
  const usesDropdownChrome = isButtonVariant || isCustomTrigger;
  const isStaged = commitMode === 'staged';
  const { placement: autoPlacement, triggerWidth } = useDropdownPlacement(
    triggerRef,
    isOpen,
    usesDropdownChrome ? DROPDOWN_CHROME_WIDTH : undefined
  );

  const setOpen = useCallback(
    (open: boolean) => {
      setInternalOpen(open);
      onOpenChange?.(open);
    },
    [onOpenChange]
  );

  const { inputValue, searchTerm, setInputValue, clearSearch } =
    useTreeSelectSearch({ debounceMs, onSearch });

  // Latched on first open so reopening reuses the loaded tree.
  const [hasOpened, setHasOpened] = useState(isOpen);
  if (isOpen && !hasOpened) {
    setHasOpened(true);
  }

  // The button badge excludes root ids, so it needs the tree while closed.
  const {
    treeData,
    loading: dataLoading,
    loadingNodes,
    loadChildren,
    loadMoreChildren,
    hasMoreRoot,
    rootTotal,
    loadingMoreRoot,
    loadMoreRoot,
  } = useTreeSelectData<T>({
    fetchData,
    searchTerm,
    pageSize,
    onFetchError,
    enabled: hasOpened || isButtonVariant,
  });

  // A remote search is pending from the keystroke, not only once the debounce fires,
  // so the gap never shows "No data found".
  const searchPending =
    searchable && Boolean(fetchData) && inputValue !== searchTerm;
  const loading = dataLoading || isLoading || searchPending;

  const visibleNodeIds = useMemo(
    () =>
      searchable ? getVisibleNodeIds(treeData, searchTerm, filterNode) : null,
    [searchable, treeData, searchTerm, filterNode]
  );
  const isNodeVisible = useCallback(
    (nodeId: string) => visibleNodeIds === null || visibleNodeIds.has(nodeId),
    [visibleNodeIds]
  );

  // Staged mode reports once on Apply, not per toggle.
  const commit = isStaged ? undefined : onChange;

  const {
    selectedData,
    isNodeSelected,
    getDescendantSelection,
    toggleNodeSelection,
    setSelection,
  } = useTreeSelectSelection<T>({
    multiple,
    cascadeSelection,
    treeData,
    onChange: commit,
  });

  // A disabled node keeps its state, ticked or not, through every control that
  // reaches it, not only a click on its row. The flag can come from the tree or
  // from `value`, which the chips and Backspace see before the tree has loaded.
  const lockedIds = useMemo(() => {
    const ids = collectDisabledIds(treeData, new Set());
    selectedData.forEach((node) => {
      if (node.disabled) {
        ids.add(node.id);
      }
    });

    return ids;
  }, [treeData, selectedData]);
  const isLocked = useCallback(
    (node: TreeSelectNode<T>) =>
      Boolean(node.disabled) || lockedIds.has(node.id),
    [lockedIds]
  );
  const lockedSelection = useMemo(
    () => selectedData.filter((node) => isLocked(node)),
    [selectedData, isLocked]
  );

  // Keyed by the selected nodes' content, not the array's identity: a parent
  // that re-renders with an equal array (an entity refetch rebuilds its tags)
  // must not discard a staged draft, but a changed label or data (a renamed
  // domain) still updates the selection.
  const valueKey = JSON.stringify(
    toArray(value).map((node) => [node.id, node.label, node.data ?? null])
  );
  useEffect(() => {
    if (valueKey !== prevValueKeyRef.current) {
      prevValueKeyRef.current = valueKey;
      setSelection(toArray(value));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [valueKey, setSelection]);

  // Resync on open, including a programmatic one via `isOpen`. Staged mode
  // drops the draft; a controlled immediate picker drops an optimistic pick the
  // parent never echoed back (its save failed), which `value` alone cannot
  // signal because the rejected parent keeps passing the same reference.
  useEffect(() => {
    if (isOpen && (isStaged || value !== undefined)) {
      setSelection(toArray(value));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isOpen]);

  useEffect(() => {
    if (!searchTerm && treeData.length > 0) {
      setStableRootIds(new Set(treeData.map((n) => n.id)));
    }
  }, [treeData, searchTerm]);

  // Expand each defaultExpandedKeys node as it first appears in the tree, and
  // fetch its children when it loads lazily. Both halves are needed to reveal a
  // selection nested more than one level deep: expanding an ancestor is what
  // makes the next key materialise, and without the fetch that ancestor opens
  // empty, so the chain stops at the first lazy node.
  useEffect(() => {
    if (!defaultExpandedKeys?.length) {
      return;
    }
    const pending = defaultExpandedKeys.filter(
      (key) =>
        !appliedDefaultExpandRef.current.has(key) && findNode(treeData, key)
    );
    if (pending.length === 0) {
      return;
    }
    pending.forEach((key) => appliedDefaultExpandRef.current.add(key));
    setExpandedKeys((prev) => {
      const next = new Set(prev);
      pending.forEach((key) => next.add(key));

      return next;
    });
    pending.forEach((key) => {
      const id = String(key);
      if (
        shouldLazyLoad(findNode(treeData, id), lazyLoad) &&
        !loadingNodes.has(id)
      ) {
        loadChildren(id);
      }
    });
  }, [treeData, defaultExpandedKeys, lazyLoad, loadingNodes, loadChildren]);

  // Each parent opens once as it appears; clearing the search restores the old set.
  useEffect(() => {
    if (!searchTerm) {
      if (preSearchExpandedRef.current !== null) {
        setExpandedKeys(preSearchExpandedRef.current);
        preSearchExpandedRef.current = null;
        autoExpandedRef.current = new Set();
        lastSearchRef.current = '';
      }

      return;
    }

    if (preSearchExpandedRef.current === null) {
      preSearchExpandedRef.current = expandedKeys;
    }
    // A different term is a fresh result set, so its branches open again.
    if (lastSearchRef.current !== searchTerm) {
      lastSearchRef.current = searchTerm;
      autoExpandedRef.current = new Set();
    }

    const unopened = Array.from(collectParentKeys(treeData, new Set())).filter(
      (id) => !autoExpandedRef.current.has(id)
    );

    if (unopened.length === 0) {
      return;
    }

    unopened.forEach((id) => autoExpandedRef.current.add(id));
    setExpandedKeys((prev) => {
      const next = new Set(prev);
      unopened.forEach((id) => next.add(id));

      return next;
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [searchTerm, treeData]);

  const loadAllDescendants = useCallback(
    async (node: TreeSelectNode<T>): Promise<TreeSelectNode<T>> => {
      // A truncated branch is refetched whole; its page is only a subset.
      if (node.children?.length && !node.hasMoreChildren) {
        const deepChildren = await Promise.all(
          node.children.map((child) => loadAllDescendants(child))
        );

        return { ...node, children: deepChildren };
      }

      if (node.isLeaf === true || !shouldLazyLoad(node, lazyLoad)) {
        return node;
      }

      // Fetch directly — do NOT call loadChildren here to avoid a duplicate
      // API request (loadChildren would re-fetch the same parentId).
      // `loadAll`: a cascade cannot select a page, so it opts out of paging.
      const response = await fetchData({ parentId: node.id, loadAll: true });

      if (response.nodes.length > 0) {
        const deepChildren = await Promise.all(
          response.nodes.map((child) => loadAllDescendants(child))
        );

        return { ...node, children: deepChildren };
      }

      return node;
    },
    [fetchData, lazyLoad]
  );

  const handleNodeAction = useCallback(
    async (node: TreeSelectNode<T>, parentNode?: TreeSelectNode<T>) => {
      // Keyboard activation arrives here without the row's own click guard.
      if (disabled || isLocked(node) || node.allowSelection === false) {
        return;
      }

      let nodeForSelection = node;
      // Rendered state, not membership: a parent checked via descendants deselects.
      const { isFullySelected } = getNodeSelectionState(
        getDescendantSelection(node),
        isNodeSelected(node.id),
        multiple && cascadeSelection
      );

      // Both directions: a branch selected while collapsed keeps children out of the tree.
      if (cascadeSelection && multiple && node.isLeaf !== true) {
        try {
          nodeForSelection = await loadAllDescendants(node);
        } catch {
          // Fetch failed — skip selection rather than selecting a partial tree
          return;
        }
      }

      toggleNodeSelection(nodeForSelection, parentNode, isFullySelected);
      // Staged single-select waits for Apply, so the dropdown stays open.
      if (!multiple && !isStaged) {
        clearSearch();
        // The pick returns focus to the trigger; reopening would hide the value.
        skipNextFocusOpen.current = true;
        setOpen(false);
      }
    },
    [
      disabled,
      isLocked,
      toggleNodeSelection,
      multiple,
      clearSearch,
      cascadeSelection,
      isNodeSelected,
      getDescendantSelection,
      loadAllDescendants,
      isStaged,
      setOpen,
    ]
  );

  const handleExpandedChange = useCallback(
    (keys: Selection) => {
      if (keys === 'all') {
        return;
      }
      const nextKeys = keys as Set<Key>;
      const expandedId = Array.from(nextKeys).find(
        (key) => !expandedKeys.has(key)
      );
      const collapsedId = Array.from(expandedKeys).find(
        (key) => !nextKeys.has(key)
      );

      setExpandedKeys(nextKeys);

      if (expandedId !== undefined) {
        const id = String(expandedId);
        onNodeExpand?.(id);
        const node = findNode(treeData, id);
        if (shouldLazyLoad(node, lazyLoad) && !loadingNodes.has(id)) {
          loadChildren(id);
        }
      }
      if (collapsedId !== undefined) {
        onNodeCollapse?.(String(collapsedId));
      }
    },
    [
      expandedKeys,
      treeData,
      lazyLoad,
      loadingNodes,
      loadChildren,
      onNodeExpand,
      onNodeCollapse,
    ]
  );

  const resolvedEmptyBranchMessage =
    emptyBranchMessage ?? noDataMessage ?? t('label.no-data-found');

  // Only once a page has landed; before that `remaining` is the whole branch.
  const renderLoadMore = useCallback(
    (node: TreeSelectNode<T>) => {
      if (!node.hasMoreChildren) {
        return null;
      }

      const loaded = node.children?.length ?? 0;
      const remaining = node.childrenTotal
        ? node.childrenTotal - loaded
        : undefined;
      const nextCount = Math.min(pageSize, remaining ?? pageSize);

      if (nextCount <= 0) {
        return null;
      }

      return (
        <Tree.Item
          id={`${node.id}${LOAD_MORE_SUFFIX}`}
          key={`${node.id}${LOAD_MORE_SUFFIX}`}
          textValue={t('label.show-count-more', { count: nextCount })}>
          <TreeSelectLoadMoreItemContent
            isLoading={loadingNodes.has(node.id)}
            maxIndentLevel={maxIndentLevel}
            nextCount={nextCount}
            parentId={node.id}
            remaining={remaining}
            showExpandIcon={showExpandIcon}
            onLoadMore={() => loadMoreChildren(node.id)}
          />
        </Tree.Item>
      );
    },
    [
      pageSize,
      loadingNodes,
      maxIndentLevel,
      showExpandIcon,
      loadMoreChildren,
      t,
    ]
  );

  // The root listing's own tail — the glossary level of a glossary/term tree.
  const renderRootLoadMore = useCallback(() => {
    if (!hasMoreRoot) {
      return null;
    }

    const remaining = rootTotal ? rootTotal - treeData.length : undefined;
    const nextCount = Math.min(pageSize, remaining ?? pageSize);

    if (nextCount <= 0) {
      return null;
    }

    return (
      <Tree.Item
        id={ROOT_LOAD_MORE_ID}
        key={ROOT_LOAD_MORE_ID}
        textValue={t('label.show-count-more', { count: nextCount })}>
        <TreeSelectLoadMoreItemContent
          isLoading={loadingMoreRoot}
          maxIndentLevel={maxIndentLevel}
          nextCount={nextCount}
          parentId="root"
          remaining={remaining}
          showExpandIcon={showExpandIcon}
          onLoadMore={loadMoreRoot}
        />
      </Tree.Item>
    );
  }, [
    hasMoreRoot,
    rootTotal,
    treeData.length,
    pageSize,
    loadingMoreRoot,
    maxIndentLevel,
    showExpandIcon,
    loadMoreRoot,
    t,
  ]);

  const renderNodes = useCallback(
    (
      nodes: TreeSelectNode<T>[],
      parentNode?: TreeSelectNode<T>
    ): ReactElement[] => {
      const visibleNodes = nodes.filter((node) => isNodeVisible(node.id));

      return visibleNodes.map((node) => {
        const isExclusiveGroup = hasExclusiveChildren(node);
        const { isFullySelected, isPartiallySelected } = getNodeSelectionState(
          getDescendantSelection(node),
          isNodeSelected(node.id),
          multiple && cascadeSelection
        );

        return (
          <Tree.Item id={node.id} key={node.id} textValue={node.label}>
            <TreeSelectTreeItemContent
              disabled={disabled || isLocked(node)}
              hasChildItems={
                Boolean(node.children?.length) || node.isLeaf === false
              }
              isIndeterminate={isPartiallySelected}
              isLoading={loadingNodes.has(node.id)}
              isSelected={isFullySelected}
              maxIndentLevel={maxIndentLevel}
              multiple={multiple}
              node={node}
              showCheckbox={showCheckbox && !isExclusiveGroup}
              showExpandIcon={showExpandIcon}
              showIcon={showIcon}
              onNodeClick={() => {
                if (!isExclusiveGroup) {
                  handleNodeAction(node, parentNode);
                }
              }}
            />
            {node.children?.length || node.hasMoreChildren ? (
              <Fragment key={`${node.id}__children`}>
                {renderNodes(node.children ?? [], node)}
                {renderLoadMore(node)}
              </Fragment>
            ) : (
              node.children &&
              node.isLeaf === false &&
              !loadingNodes.has(node.id) && (
                <Tree.Item
                  id={`${node.id}__empty`}
                  key={`${node.id}__empty`}
                  textValue={resolvedEmptyBranchMessage}>
                  <TreeSelectEmptyItemContent
                    message={resolvedEmptyBranchMessage}
                    parentId={node.id}
                  />
                </Tree.Item>
              )
            )}
          </Tree.Item>
        );
      });
    },
    [
      resolvedEmptyBranchMessage,
      isNodeVisible,
      isNodeSelected,
      getDescendantSelection,
      loadingNodes,
      disabled,
      isLocked,
      multiple,
      cascadeSelection,
      showCheckbox,
      showExpandIcon,
      showIcon,
      maxIndentLevel,
      handleNodeAction,
      renderLoadMore,
    ]
  );

  const removeSelection = useCallback(
    (id: string) => {
      const node = selectedData.find((n) => n.id === id);
      if (node && !isLocked(node)) {
        toggleNodeSelection(node);
      }
    },
    [selectedData, isLocked, toggleNodeSelection]
  );

  const displayedNodes = useMemo(() => {
    if (selectedDisplayStrategy === 'all') {
      return selectedData;
    }
    const parents = new Map<string, string>();
    const walk = (nodes: TreeSelectNode<T>[], parentId?: string) => {
      nodes.forEach((node) => {
        if (parentId) {
          parents.set(node.id, parentId);
        }
        if (node.children) {
          walk(node.children, node.id);
        }
      });
    };
    walk(treeData);
    // Selected branches can arrive before their async options have loaded.
    walk(selectedData);
    selectedData.forEach((node) => {
      if (node.parentId && !parents.has(node.id)) {
        parents.set(node.id, node.parentId);
      }
    });
    const selectedIds = new Set(selectedData.map((node) => node.id));

    return selectedData.filter((node) => {
      let parentId = parents.get(node.id);
      while (parentId) {
        if (selectedIds.has(parentId)) {
          return false;
        }
        parentId = parents.get(parentId);
      }

      return true;
    });
  }, [selectedData, selectedDisplayStrategy, treeData]);
  const visibleNodes = displayedNodes.slice(
    0,
    maxVisibleItems === undefined
      ? displayedNodes.length
      : Math.max(0, maxVisibleItems)
  );
  const hiddenNodes = displayedNodes.slice(visibleNodes.length);

  const displayValue = isOpen
    ? inputValue
    : !multiple && !renderSelectedItem
    ? selectedData[0]?.label ?? ''
    : '';

  const openTrigger = () => {
    if (!disabled) {
      setOpen(true);
    }
  };

  const openOnFocus = () => {
    if (skipNextFocusOpen.current) {
      skipNextFocusOpen.current = false;

      return;
    }
    openTrigger();
  };

  // Every close but Apply drops the draft, else the trigger shows stale state.
  const dismiss = useCallback(() => {
    skipNextFocusOpen.current = true;
    if (isStaged) {
      setSelection(toArray(value));
    }
    clearSearch();
    setOpen(false);
    setShowSelectedOnly(false);
  }, [isStaged, setSelection, value, clearSearch, setOpen]);

  // Closing through the trigger is a non-Apply close, so it discards the draft.
  const toggleOpen = useCallback(() => {
    if (disabled) {
      return;
    }
    if (isOpen) {
      dismiss();
    } else {
      setOpen(true);
    }
  }, [disabled, isOpen, dismiss, setOpen]);

  useEffect(() => {
    if (!isOpen) {
      return undefined;
    }
    const handlePointerDown = (event: PointerEvent) => {
      const target = event.target as Node;
      if (
        triggerRef.current?.contains(target) ||
        popoverRef.current?.contains(target)
      ) {
        return;
      }
      dismiss();
    };
    // On the document so Escape works from the search box, tree or trigger.
    const handleEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        dismiss();
      }
    };
    // Capture: an overlay stopping propagation would otherwise hide the click.
    document.addEventListener('pointerdown', handlePointerDown, true);
    document.addEventListener('keydown', handleEscape, true);

    return () => {
      document.removeEventListener('pointerdown', handlePointerDown, true);
      document.removeEventListener('keydown', handleEscape, true);
    };
  }, [isOpen, dismiss]);

  const resolvedNoDataMessage = noDataMessage ?? t('label.no-data-found');
  const resolvedLoadingMessage = loadingMessage ?? t('label.loading');

  // A cascade root only groups its descendants, which are already counted. In
  // any other tree a root is a real pick, e.g. a top-level domain.
  const displayedSelectedCount = useMemo(
    () =>
      cascadeSelection
        ? selectedData.filter((n) => !stableRootIds.has(n.id)).length
        : selectedData.length,
    [cascadeSelection, selectedData, stableRootIds]
  );

  // Select all counts and toggles only the nodes it may change.
  const selectableNodes = useMemo(
    () => collectSelectableNodes(treeData).filter((node) => !isLocked(node)),
    [treeData, isLocked]
  );
  const allSelectedCount = useMemo(
    () => selectableNodes.filter((n) => isNodeSelected(n.id)).length,
    [selectableNodes, isNodeSelected]
  );
  const allSelected =
    selectableNodes.length > 0 && allSelectedCount === selectableNodes.length;

  // Write local state: an uncontrolled or staged parent never echoes `value`.
  const replaceSelection = useCallback(
    (nodes: TreeSelectNode<T>[]) => {
      setSelection(nodes);
      commit?.(multiple ? nodes : nodes[0] ?? null);
    },
    [setSelection, commit, multiple]
  );

  // For Clear and Select all: locked picks stay, other locked nodes stay out.
  const replaceUnlocked = useCallback(
    (nodes: TreeSelectNode<T>[]) =>
      replaceSelection([
        ...lockedSelection,
        ...nodes.filter((node) => !isLocked(node)),
      ]),
    [replaceSelection, lockedSelection, isLocked]
  );
  const hasClearableSelection = selectedData.length > lockedSelection.length;

  const handleSelectAll = useCallback(
    async (checked: boolean) => {
      if (!checked) {
        replaceUnlocked([]);

        return;
      }
      if (cascadeSelection && lazyLoad) {
        const deep = await Promise.all(treeData.map(loadAllDescendants));
        replaceUnlocked(collectSelectableNodes(deep));
      } else {
        replaceUnlocked(selectableNodes);
      }
    },
    [
      selectableNodes,
      replaceUnlocked,
      cascadeSelection,
      lazyLoad,
      treeData,
      loadAllDescendants,
    ]
  );

  const showSelectAllRow =
    showSelectAll && multiple && selectableNodes.length > 0;

  const selectedIdsSet = useMemo(
    () => new Set(selectedData.map((n) => n.id)),
    [selectedData]
  );
  const filteredTreeData = useMemo(
    () =>
      showSelectedOnly
        ? filterTreeToSelected(treeData, selectedIdsSet)
        : treeData,
    [showSelectedOnly, treeData, selectedIdsSet]
  );
  const filteredExpandedKeys = useMemo(() => {
    if (!showSelectedOnly) {
      return expandedKeys;
    }

    return collectParentKeys(filteredTreeData, new Set(expandedKeys));
  }, [showSelectedOnly, expandedKeys, filteredTreeData]);
  const showFooter = isStaged;
  // Immediate mode has nothing to apply, so it shows a quiet footer instead.
  const showStatusFooter = usesDropdownChrome && multiple && !isStaged;

  const handleClearAll = useCallback(() => {
    replaceUnlocked([]);
  }, [replaceUnlocked]);

  const handleApply = useCallback(() => {
    onChange?.(multiple ? selectedData : selectedData[0] ?? null);
    clearSearch();
    setOpen(false);
    setShowSelectedOnly(false);
  }, [onChange, multiple, selectedData, clearSearch, setOpen]);

  // Wait for async rows before handing focus to React Aria's keyboard navigation.
  useEffect(() => {
    if (!isOpen) {
      setPendingTreeFocus(null);

      return;
    }
    if (!pendingTreeFocus || loading) {
      return;
    }
    const rows = popoverRef.current?.querySelectorAll<HTMLElement>(
      '[role="row"]:not([aria-disabled="true"])'
    );
    const row =
      pendingTreeFocus === 'first' ? rows?.[0] : rows?.[rows.length - 1];
    if (row) {
      row.focus();
      setPendingTreeFocus(null);
    }
  }, [isOpen, pendingTreeFocus, loading, filteredTreeData]);

  const treeDropdownContent = (
    <div
      className="tw:contents"
      data-testid={dataTestId ? `${dataTestId}-popover` : undefined}
      ref={popoverRef}
      // Portaled, but still a React child of the trigger: keys typed here must
      // not reach an ancestor menu's arrow-key and typeahead handlers.
      onKeyDown={(event) => event.stopPropagation()}>
      {usesDropdownChrome && searchable && (
        <DropdownSearchField
          autoFocus={isCustomTrigger}
          inputDataTestId={dataTestId ? `${dataTestId}-search` : undefined}
          placeholder={searchPlaceholder ?? t('label.search')}
          value={inputValue}
          onChange={(val) => searchable && setInputValue(val)}
        />
      )}
      {showSelectAllRow && (
        <div
          className="tw:px-4 tw:py-2"
          onMouseDown={(event) => event.preventDefault()}>
          <Checkbox
            isIndeterminate={allSelectedCount > 0 && !allSelected}
            isSelected={allSelected}
            label={t('label.select-all')}
            size="xs"
            onChange={handleSelectAll}
          />
        </div>
      )}
      <div
        className={cx(
          // With the row's 2px indent, a row's hover fill spans the search
          // field's 12px inset on both sides.
          'tw:max-h-64 tw:overflow-y-auto tw:pl-2.5 tw:pr-3',
          // The staged footer brings its own top margin.
          !showFooter && 'tw:pb-2'
        )}
        onMouseDown={(event) => event.preventDefault()}>
        {loading ? (
          <div className="tw:flex tw:items-center tw:justify-center tw:gap-2 tw:px-4 tw:py-2 tw:text-xs tw:text-tertiary">
            <RefreshCw01
              aria-hidden="true"
              className="tw:size-4 tw:animate-spin"
            />
            {resolvedLoadingMessage}
          </div>
        ) : filteredTreeData.length === 0 ? (
          <div
            className="tw:flex tw:flex-col tw:items-center tw:gap-2 tw:px-4 tw:py-4 tw:text-center tw:text-xs tw:text-tertiary"
            data-testid="tree-select-empty">
            <FeaturedIcon
              color="gray"
              icon={searchTerm ? NoSearch : Folder}
              size="sm"
              theme="modern"
            />
            {resolvedNoDataMessage}
          </div>
        ) : (
          <Tree
            aria-label={ariaLabel ?? label ?? placeholder ?? t('label.select')}
            expandedKeys={filteredExpandedKeys}
            id={treeId}
            selectionMode="none"
            onAction={(key) => {
              const id = String(key);
              const node = findNode(treeData, id);
              // Keyboard activation lands here too, so the load-more row needs
              // to answer it — its button alone is not reachable by arrow keys.
              if (!node) {
                if (id === ROOT_LOAD_MORE_ID) {
                  loadMoreRoot();
                } else if (id.endsWith(LOAD_MORE_SUFFIX)) {
                  loadMoreChildren(id.slice(0, -LOAD_MORE_SUFFIX.length));
                }

                return;
              }
              if (!hasExclusiveChildren(node)) {
                handleNodeAction(node);
              }
            }}
            onExpandedChange={handleExpandedChange}>
            {[...renderNodes(filteredTreeData), renderRootLoadMore()].filter(
              Boolean
            )}
          </Tree>
        )}
      </div>
      {showFooter && (
        <DropdownStagedFooter
          count={displayedSelectedCount}
          isClearDisabled={!hasClearableSelection}
          onApply={handleApply}
          onCancel={dismiss}
          onClear={handleClearAll}
        />
      )}

      {showStatusFooter && (
        <DropdownStatusFooter
          count={displayedSelectedCount}
          isClearDisabled={!hasClearableSelection}
          onClear={() => {
            handleClearAll();
            setShowSelectedOnly(false);
          }}
        />
      )}
    </div>
  );

  // Portaled: an absolute dropdown gets clipped by a card or drawer.
  const treeDropdown = (
    <Dropdown.Popover
      isNonModal
      className={cx(
        // `w-full` would size against the portal root.
        usesDropdownChrome && 'tw:w-80',
        popoverClassName
      )}
      // Stops a dismissable ancestor reading clicks here as outside ones.
      data-react-aria-top-layer="true"
      isOpen={isOpen}
      offset={offset}
      placement={placement ?? autoPlacement}
      // No DialogTrigger, so the pointerdown effect above owns dismissal.
      shouldCloseOnInteractOutside={() => false}
      // The input variant matches its trigger; measured, not `--trigger-width`.
      style={
        usesDropdownChrome || triggerWidth === undefined
          ? undefined
          : { width: triggerWidth }
      }
      triggerRef={triggerRef}
      // `isNonModal` makes react-aria close the popover on any ancestor scroll
      // (`usePopover` passes `onClose: state.close` to `useOverlayPosition`).
      // Opening the dropdown scrolls the trigger into view, and a page still
      // settling after an unrelated save scrolls too, so the picker closed
      // itself ~100ms after it opened and the next press only reopened it. This
      // component owns dismissal — Escape and outside-pointerdown listeners
      // above, plus the explicit apply/select/cancel paths — so a close request
      // from react-aria is dropped and only its open request is honoured.
      onOpenChange={(open: boolean) => {
        if (open) {
          setOpen(true);
        }
      }}>
      {treeDropdownContent}
    </Dropdown.Popover>
  );

  if (renderTrigger) {
    return (
      <div
        className={cx('tw:relative tw:inline-flex', className)}
        onBlur={onBlur}
        onFocus={onFocus}>
        <div
          className={cx('tw:flex tw:min-w-0', fullWidthTrigger && 'tw:w-full')}
          ref={triggerRef}>
          {renderTrigger({
            isOpen,
            toggle: toggleOpen,
            open: openTrigger,
            close: dismiss,
            selectedCount: displayedSelectedCount,
          })}
        </div>
        {isOpen && treeDropdown}
      </div>
    );
  }

  if (isButtonVariant) {
    const hasSelection = selectedData.length > 0;
    const triggerText = label ?? placeholder ?? '';

    return (
      <div
        className={cx('tw:relative tw:inline-flex', className)}
        onBlur={onBlur}
        onFocus={onFocus}>
        <div className="tw:flex" ref={triggerRef}>
          <Button
            className={cx(
              'tw:whitespace-nowrap',
              !bordered && 'tw:p-1',
              hasSelection && selectedTriggerClassName(bordered),
              triggerClassName
            )}
            color={bordered ? 'secondary' : 'tertiary'}
            data-testid={dataTestId}
            iconLeading={triggerIcon}
            // A disabled trigger opens nothing, so the affordance would lie.
            iconTrailing={disabled ? undefined : ChevronDown}
            isDisabled={disabled}
            size={bordered ? 'md' : 'sm'}
            onPress={toggleOpen}>
            {triggerText}
            {multiple && hasSelection && (
              <TriggerCountBadge count={displayedSelectedCount} />
            )}
          </Button>
        </div>
        {isOpen && treeDropdown}
      </div>
    );
  }

  return (
    <div
      className={cx('tw:flex tw:flex-col tw:gap-1.5', className)}
      onBlur={onBlur}
      onFocus={onFocus}>
      {label && (
        <Label htmlFor={inputId} isRequired={required} tooltip={tooltip}>
          {label}
        </Label>
      )}

      <div className="tw:relative">
        <div
          className={cx(
            'tw:relative tw:flex tw:w-full tw:cursor-text tw:flex-wrap tw:items-center tw:gap-1.5 tw:rounded-lg tw:bg-primary tw:shadow-xs tw:outline-1 tw:-outline-offset-1 tw:outline-primary tw:transition tw:duration-100 tw:ease-linear',
            sizes[size].root,
            isOpen && 'tw:outline-2 tw:-outline-offset-2 tw:outline-brand',
            isInvalid && 'tw:outline-error_subtle',
            isInvalid &&
              isOpen &&
              'tw:outline-2 tw:-outline-offset-2 tw:outline-error',
            disabled && 'tw:cursor-not-allowed tw:bg-disabled_subtle'
          )}
          data-testid={dataTestId}
          ref={triggerRef}
          onClick={() => {
            openTrigger();
            inputRef.current?.focus();
          }}>
          <Search className="tw:shrink-0 tw:text-fg-quaternary" size={20} />

          {renderSelectedItem
            ? visibleNodes.map((node) => (
                <Fragment key={node.id}>{renderSelectedItem(node)}</Fragment>
              ))
            : null}

          {!renderSelectedItem &&
            multiple &&
            visibleNodes.map((node) => {
              const isNodeLocked = isLocked(node);

              return (
                <span
                  className={cx(
                    'tw:flex tw:max-w-full tw:min-w-0 tw:items-center tw:gap-1 tw:rounded-md tw:bg-primary tw:py-0.5 tw:pl-1.5 tw:outline-1 tw:-outline-offset-1 tw:outline-primary',
                    // With no remove button, the label's padding is even.
                    isNodeLocked ? 'tw:pr-1.5' : 'tw:pr-1'
                  )}
                  key={node.id}>
                  <p className="tw:max-w-40 tw:truncate tw:text-sm tw:font-medium tw:text-secondary">
                    {node.label}
                  </p>
                  {!isNodeLocked && (
                    <ButtonUtility
                      aria-label={`${t('label.remove')} ${node.label}`}
                      icon={XClose}
                      isDisabled={disabled}
                      size="xs"
                      onClick={(event: MouseEvent<HTMLButtonElement>) => {
                        event.stopPropagation();
                        removeSelection(node.id);
                      }}
                    />
                  )}
                </span>
              );
            })}

          {hiddenNodes.length > 0 && (
            <span
              className="tw:text-sm tw:text-secondary"
              title={hiddenNodes.map((node) => node.label).join(', ')}>
              +{hiddenNodes.length}
            </span>
          )}

          <FocusScope autoFocus={false} contain={false} restoreFocus={false}>
            <input
              aria-controls={isOpen ? treeId : undefined}
              aria-expanded={isOpen}
              aria-haspopup="grid"
              aria-invalid={isInvalid || undefined}
              aria-label={
                ariaLabel ?? label ?? placeholder ?? t('label.select')
              }
              aria-required={required || undefined}
              autoFocus={autoFocus}
              className="tw:min-w-[6rem] tw:flex-1 tw:appearance-none tw:bg-transparent tw:text-sm tw:text-primary tw:outline-hidden tw:placeholder:text-placeholder tw:disabled:cursor-not-allowed"
              disabled={disabled}
              id={inputId}
              placeholder={
                selectedData.length > 0
                  ? undefined
                  : searchPlaceholder ?? placeholder
              }
              readOnly={!searchable}
              ref={inputRef}
              role="combobox"
              value={displayValue}
              onChange={(event) =>
                searchable && setInputValue(event.target.value)
              }
              onFocus={openOnFocus}
              onKeyDown={(event) => {
                if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
                  event.preventDefault();
                  openTrigger();
                  setPendingTreeFocus(
                    event.key === 'ArrowDown' ? 'first' : 'last'
                  );

                  return;
                }
                if (event.key === 'Escape') {
                  dismiss();

                  return;
                }
                if (event.key === 'Backspace' && multiple && !inputValue) {
                  // Skip locked chips, or a locked last chip would absorb every press.
                  const removable = [...selectedData]
                    .reverse()
                    .find((node) => !isLocked(node));
                  if (removable) {
                    removeSelection(removable.id);
                  }
                }
              }}
            />
          </FocusScope>

          <ChevronDown
            aria-hidden="true"
            className={cx(
              'tw:size-4 tw:shrink-0 tw:transition-transform',
              selectedData.length > 0
                ? 'tw:text-fg-brand-primary'
                : 'tw:text-fg-quaternary',
              isOpen && 'tw:rotate-180'
            )}
          />
        </div>

        {isOpen && treeDropdown}
      </div>

      {hint && <HintText isInvalid={isInvalid}>{hint}</HintText>}
    </div>
  );
};
