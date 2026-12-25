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
import { Badge, Tree, Typography } from '@openmetadata/ui-core-components';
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
  /** Quieter text, for the "All N" link and for notes such as an empty level. */
  isMuted?: boolean;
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
  addActions = [],
  addLabel = '',
  testId,
  children,
}) => (
  <Tree.Item
    className="tw:group/menu-row"
    data-testid={testId}
    href={href}
    id={id}
    textValue={label}
    onAction={onAction}>
    <Tree.ItemContent
      className={classNames('tw:gap-1.5', {
        'tw:bg-brand-primary tw:text-brand-secondary': isActive,
      })}
      hasChildItems={hasChildren}
      icon={icon}
      indentPerLevel={MENU_TREE_INDENT}
      maxIndentLevel={MENU_TREE_MAX_INDENT_LEVEL}>
      <Typography
        ellipsis
        className="tw:min-w-0 tw:flex-1"
        color={isMuted ? 'secondary' : undefined}
        size="text-sm"
        weight={isActive ? 'medium' : 'regular'}>
        {label}
      </Typography>
      {typeLabel ? (
        <Badge color="gray" size="sm">
          {typeLabel}
        </Badge>
      ) : null}
      <MenuAddButton
        actions={addActions}
        label={addLabel}
        testId={`${testId}-add`}
      />
    </Tree.ItemContent>
    {children}
  </Tree.Item>
);

export default MenuTreeItem;
