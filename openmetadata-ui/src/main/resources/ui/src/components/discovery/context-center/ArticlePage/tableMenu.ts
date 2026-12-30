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

import { ARTICLE_TABLE, BLOCK_MENU_STYLES } from './ArticlePage.styles';
import { createIcon } from './icon.utils';

const MENU_WIDTH = 214;
const MENU_GAP = 5;
const ICON_SIZE = 16;

export interface TableMenuItem {
  label: string;
  path: string;
  strokeWidth?: number;
  isDisabled?: boolean;
  run: () => void;
}

interface TableMenuInput {
  /** The element the menu is positioned in. */
  frame: HTMLElement;
  handle: HTMLElement;
  items: TableMenuItem[];
  onClose: () => void;
}

const createItem = (item: TableMenuItem, close: () => void) => {
  const button = document.createElement('button');
  button.type = 'button';
  button.role = 'menuitem';
  button.className = `${BLOCK_MENU_STYLES.item} ${ARTICLE_TABLE.menuItem}`;
  button.disabled = Boolean(item.isDisabled);
  button.append(createIcon(item.path, ICON_SIZE, item.strokeWidth), item.label);
  button.addEventListener('mousedown', (event) => event.preventDefault());
  button.addEventListener('click', () => {
    close();
    item.run();
  });

  return button;
};

/** Opens the menu of a row or column under its handle, and gives back what closes it. */
export const openTableMenu = ({
  frame,
  handle,
  items,
  onClose,
}: TableMenuInput) => {
  const listeners = new AbortController();
  const menu = document.createElement('div');
  const close = () => {
    listeners.abort();
    menu.remove();
    handle.setAttribute('aria-expanded', 'false');
    onClose();
  };
  const buttons = items.map((item) => createItem(item, close));
  const frameBox = frame.getBoundingClientRect();
  const handleBox = handle.getBoundingClientRect();
  const left = Math.min(
    handleBox.left - frameBox.left,
    frame.offsetWidth - MENU_WIDTH
  );
  menu.role = 'menu';
  menu.contentEditable = 'false';
  menu.ariaLabel = handle.ariaLabel;
  menu.className = ARTICLE_TABLE.menu;
  menu.style.left = `${Math.round(Math.max(0, left))}px`;
  menu.style.top = `${Math.round(
    handleBox.bottom - frameBox.top + MENU_GAP
  )}px`;
  menu.append(...buttons);
  frame.append(menu);
  handle.setAttribute('aria-expanded', 'true');

  const enabled = buttons.filter(({ disabled }) => !disabled);
  const moveBy = (step: number) => {
    const at = enabled.findIndex((button) => button === document.activeElement);
    enabled.at((at + step) % enabled.length)?.focus();
  };
  const handleKey = (event: KeyboardEvent) => {
    const actions: Partial<Record<string, () => void>> = {
      ArrowDown: () => moveBy(1),
      ArrowUp: () => moveBy(-1),
      Escape: () => {
        close();
        handle.focus();
      },
      Tab: close,
    };
    const action = actions[event.key];
    if (action) {
      event.preventDefault();
      event.stopPropagation();
      action();
    }
  };
  const { signal } = listeners;
  menu.addEventListener('keydown', handleKey, { signal });
  document.addEventListener(
    'pointerdown',
    ({ target }) => {
      if (
        target instanceof Node &&
        !menu.contains(target) &&
        !handle.contains(target)
      ) {
        close();
      }
    },
    { signal }
  );
  enabled[0]?.focus();

  return close;
};
