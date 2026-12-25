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
import { ButtonUtility, Dropdown } from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { MenuAddAction } from './ContextCenterMenu.types';

// Shown while the row is hovered or holds keyboard focus, and always where there is no hover.
const REVEAL_CLASS =
  'tw:opacity-0 tw:group-hover/menu-row:opacity-100 tw:group-focus-within/menu-row:opacity-100 tw:aria-expanded:opacity-100 tw:[@media(hover:none)]:opacity-100';

export interface MenuAddButtonProps {
  /** What the + offers. One action runs on press; several open a menu. */
  actions: MenuAddAction[];
  /** Accessible name of the + when it opens a menu. */
  label: string;
  /** The open article's row keeps its + in view. */
  isAlwaysShown?: boolean;
  testId: string;
}

const MenuAddButton: FC<MenuAddButtonProps> = ({
  actions,
  label,
  isAlwaysShown = false,
  testId,
}) => {
  const className = classNames('tw:shrink-0', {
    [REVEAL_CLASS]: !isAlwaysShown,
  });

  if (actions.length === 0) {
    return null;
  }

  if (actions.length === 1) {
    return (
      <ButtonUtility
        className={className}
        data-testid={testId}
        icon={Plus}
        size="xs"
        tooltip={actions[0].label}
        onPress={actions[0].onAction}
      />
    );
  }

  return (
    <Dropdown.Root>
      <ButtonUtility
        className={className}
        data-testid={testId}
        icon={Plus}
        size="xs"
        tooltip={label}
      />
      <Dropdown.Popover className="tw:w-48">
        <Dropdown.Menu
          selectionMode="none"
          onAction={(key) =>
            actions.find((action) => action.id === key)?.onAction()
          }>
          {actions.map((action) => (
            <Dropdown.Item
              data-testid={`${testId}-${action.id}`}
              icon={action.icon}
              id={action.id}
              key={action.id}
              label={action.label}
            />
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default MenuAddButton;
