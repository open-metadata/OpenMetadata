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
import { Badge, Box, Tree, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { FC, ReactNode } from 'react';
import { MenuAddAction, MenuIcon } from './ContextCenterMenu.types';
import MenuAddButton from './MenuAddButton';

const MENU_TREE_INDENT = 14;
const MENU_TREE_MAX_INDENT_LEVEL = 6;

export interface MenuTreeItemProps {
  id: string;
  label: string;
  /** Where the row's name leads. A row without it only runs `onAction`, or does nothing. */
  href?: string;
  onAction?: () => void;
  icon?: MenuIcon;
  /** A file's type, shown after its name (PDF, CSV, MD, DOC). */
  typeLabel?: string;
  hasChildren?: boolean;
  isActive?: boolean;
  /** Quieter text, for notes such as an empty level. */
  isMuted?: boolean;
  /** Reads as a link, for the "All N" rows. */
  isLink?: boolean;
  /** How many articles or files a folder holds; it makes room for the + on hover. */
  count?: number;
  addActions?: MenuAddAction[];
  addLabel?: string;
  testId: string;
  /** The row's child rows, rendered while it is open. */
  children?: ReactNode;
}

const MenuTreeItem: FC<MenuTreeItemProps> = ({
  id,
  label,
  href,
  onAction,
  icon,
  typeLabel,
  hasChildren = false,
  isActive = false,
  isMuted = false,
  isLink = false,
  count,
  addActions = [],
  addLabel = '',
  testId,
  children,
}) => {
  const mutedColor = isMuted ? 'secondary' : undefined;
  const labelColor = isLink ? 'brand' : mutedColor;

  return (
    <Tree.Item
      className={classNames('tw:group/menu-row', {
        'tw:bg-brand-primary': isActive,
        'tw:hover:bg-primary_hover': !isActive,
      })}
      data-testid={testId}
      href={href}
      id={id}
      textValue={label}
      onAction={onAction}>
      <Tree.ItemContent
        className={classNames('tw:h-8 tw:gap-1.5', {
          'tw:text-brand-secondary tw:hover:bg-transparent': isActive,
        })}
        hasChildItems={hasChildren}
        icon={icon}
        indentPerLevel={MENU_TREE_INDENT}
        maxIndentLevel={MENU_TREE_MAX_INDENT_LEVEL}>
        <Typography
          ellipsis
          className="tw:min-w-0 tw:flex-1"
          color={labelColor}
          size="text-sm"
          weight={isActive ? 'medium' : 'regular'}>
          {label}
        </Typography>
        {typeLabel ? (
          <Badge color="gray" size="sm">
            {typeLabel}
          </Badge>
        ) : null}
        <Box align="center" className="tw:relative tw:ml-auto tw:shrink-0">
          {count === undefined ? null : (
            <Badge
              className={classNames({
                'tw:group-hover/menu-row:opacity-0 tw:group-focus-within/menu-row:opacity-0 tw:[@media(hover:none)]:opacity-0':
                  addActions.length > 0,
              })}
              color="gray"
              data-testid={`${testId}-count`}
              size="sm"
              type="modern">
              {count.toLocaleString()}
            </Badge>
          )}
          <span
            className={classNames('tw:flex tw:items-center', {
              'tw:absolute tw:inset-y-0 tw:right-0': count !== undefined,
            })}>
            <MenuAddButton
              actions={addActions}
              isAlwaysShown={isActive && count === undefined}
              label={addLabel}
              testId={`${testId}-add`}
            />
          </span>
        </Box>
      </Tree.ItemContent>
      {children}
    </Tree.Item>
  );
};

export default MenuTreeItem;
