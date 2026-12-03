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
import { Button } from '@/components/base/buttons/button';
import { CheckboxBase } from '@/components/base/checkbox/checkbox';
import { RadioButtonBase } from '@/components/base/radio-buttons/radio-buttons';
import { Typography } from '@/components/foundations/typography';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx } from '@/utils/cx';
import { RefreshCw01 } from '../../../icons';
import { Tree } from '../tree/tree';
import type { TreeSelectNode } from './tree-select.types';

export interface TreeSelectTreeItemContentProps<T> {
  node: TreeSelectNode<T>;
  isSelected: boolean;
  isIndeterminate: boolean;
  isLoading: boolean;
  showCheckbox: boolean;
  showIcon: boolean;
  showExpandIcon?: boolean;
  multiple: boolean;
  disabled: boolean;
  hasChildItems: boolean;
  maxIndentLevel?: number;
  onNodeClick: () => void;
}

// Tighter than the Tree default; every row shares it or they misalign. The
// inset keeps row content in line with the Select all checkbox.
const ROW_CLASS = 'tw:gap-2 tw:pl-1';

export const TreeSelectEmptyItemContent = ({
  message,
  parentId,
}: {
  message: string;
  parentId: string;
}) => (
  <Tree.ItemContent
    className={ROW_CLASS}
    indentPerLevel={28}
    maxIndentLevel={2}>
    {() => (
      <div
        className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:py-0.5 tw:text-xs tw:text-tertiary"
        data-testid={`tree-node-empty-${parentId}`}
        role="presentation">
        {message}
      </div>
    )}
  </Tree.ItemContent>
);

// The tail of a truncated branch, rendered only once a page has arrived.
export const TreeSelectLoadMoreItemContent = ({
  parentId,
  nextCount,
  remaining,
  isLoading,
  maxIndentLevel = 2,
  showExpandIcon,
  onLoadMore,
}: {
  parentId: string;
  /** What one more click fetches. */
  nextCount: number;
  /** Everything still unloaded; absent when the source reports no total. */
  remaining?: number;
  isLoading: boolean;
  maxIndentLevel?: number;
  showExpandIcon?: boolean;
  onLoadMore: () => void;
}) => {
  const { t } = useCoreTranslation();

  return (
    <Tree.ItemContent
      className={ROW_CLASS}
      hasChildItems={false}
      indentPerLevel={28}
      maxIndentLevel={maxIndentLevel}
      showExpandIcon={showExpandIcon}>
      {() => (
        <div
          className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-2 tw:py-0.5"
          data-testid={`tree-node-load-more-${parentId}`}>
          <Button
            showTextWhileLoading
            color="link-color"
            isLoading={isLoading}
            size="sm"
            onPress={onLoadMore}>
            {t('label.show-count-more', { count: nextCount })}
          </Button>
          {remaining !== undefined && (
            <Typography
              className="not-prose tw:shrink-0 tw:text-tertiary tw:tabular-nums"
              size="text-xs"
              weight="regular">
              {`· ${t('label.count-remaining', { count: remaining })}`}
            </Typography>
          )}
        </div>
      )}
    </Tree.ItemContent>
  );
};

export const TreeSelectTreeItemContent = <T,>({
  node,
  isSelected,
  isIndeterminate,
  isLoading,
  showCheckbox,
  showIcon,
  showExpandIcon,
  multiple,
  disabled,
  hasChildItems,
  maxIndentLevel = 2,
  onNodeClick,
}: TreeSelectTreeItemContentProps<T>) => {
  const isSelectable = node.allowSelection !== false;
  // A glossary row cannot be picked but is a live container, not a dead one.
  const isRowBlocked = Boolean(disabled || node.disabled);
  const isRowDisabled = isRowBlocked || !isSelectable;
  // bg-primary is the page colour in dark mode, so an empty radio or checkbox
  // would read as a hole in the popover.
  const emptyControlClassName =
    isSelected || isRowDisabled ? undefined : 'tw:bg-transparent';

  // One choice at a time reads as a radio: a single-select tree otherwise shows
  // no control at all, leaving the rows looking inert.
  const isSingleChoice = !multiple || Boolean(node.isParentMutuallyExclusive);

  return (
    <Tree.ItemContent
      className={cx('tw:text-sm tw:font-normal tw:text-primary', ROW_CLASS)}
      hasChildItems={hasChildItems}
      indentPerLevel={28}
      maxIndentLevel={maxIndentLevel}
      showExpandIcon={showExpandIcon}>
      {() => (
        <div
          className={cx(
            'tw:relative tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-2 tw:py-0.5',
            // not-allowed is for a blocked row, not one with nothing to pick.
            isRowBlocked
              ? 'tw:cursor-not-allowed'
              : isSelectable
              ? 'tw:cursor-pointer'
              : 'tw:cursor-default'
          )}
          data-selected={isSelected}
          data-testid={`tree-node-${node.id}`}
          role="presentation"
          onClick={(event) => {
            event.stopPropagation();
            if (!isRowDisabled) {
              onNodeClick();
            }
          }}>
          {showCheckbox && isSelectable && (
            <span
              data-selected={isSelected}
              data-testid={`${isSingleChoice ? 'radio' : 'checkbox'}-${
                node.id
              }`}>
              {isSingleChoice ? (
                <RadioButtonBase
                  className={emptyControlClassName}
                  isDisabled={isRowDisabled}
                  isSelected={isSelected}
                />
              ) : (
                <CheckboxBase
                  className={
                    isIndeterminate ? undefined : emptyControlClassName
                  }
                  isDisabled={isRowDisabled}
                  isIndeterminate={isIndeterminate}
                  isSelected={isSelected}
                  size="xs"
                />
              )}
            </span>
          )}

          {showIcon && node.icon && (
            <span
              aria-hidden="true"
              className={cx('tw:flex tw:shrink-0', node.iconClassName)}>
              {node.icon}
            </span>
          )}

          {node.description === undefined ? (
            <Typography
              className={cx(
                'not-prose tw:grow tw:truncate',
                // Single-choice rows carry no checkbox, so weight is the only
                // affordance telling the user which row is active.
                isSelected && 'tw:font-medium tw:text-primary',
                node.disabled && 'tw:text-disabled'
              )}
              title={node.title ?? node.label}>
              {node.label}
            </Typography>
          ) : (
            <span className="tw:flex tw:min-w-0 tw:grow tw:flex-col">
              <Typography
                className={cx(
                  'not-prose tw:truncate',
                  isSelected && 'tw:font-medium tw:text-primary',
                  node.disabled && 'tw:text-disabled'
                )}
                title={node.title ?? node.label}>
                {node.label}
              </Typography>
              <Typography
                className="not-prose tw:truncate tw:text-tertiary"
                data-testid="tree-node-description"
                size="text-xs">
                {node.description}
              </Typography>
            </span>
          )}

          {node.count !== undefined && node.count > 0 && (
            <Typography
              className={cx(
                'not-prose tw:shrink-0 tw:rounded-md tw:border tw:border-secondary tw:px-1.5 tw:tabular-nums',
                isSelected ? 'tw:text-tertiary' : 'tw:text-placeholder'
              )}
              data-testid="filter-count"
              size="text-xs"
              weight="regular">
              {node.count.toLocaleString()}
            </Typography>
          )}

          {isLoading && (
            <RefreshCw01
              aria-hidden="true"
              className="tw:size-3.5 tw:shrink-0 tw:animate-spin tw:text-fg-quaternary"
            />
          )}
        </div>
      )}
    </Tree.ItemContent>
  );
};
