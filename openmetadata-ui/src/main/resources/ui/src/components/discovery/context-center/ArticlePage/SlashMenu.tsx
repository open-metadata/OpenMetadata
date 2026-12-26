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

import type { Editor } from '@tiptap/core';
import {
  FC,
  RefObject,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_STYLES, BLOCK_MENU_STYLES } from './ArticlePage.styles';
import { BLOCK_MENU, BlockMenuItem } from './blocks.constants';
import { getSlashCommand, insertBlock } from './blocks.utils';

interface SlashMenuProps {
  editor: Editor;
  /** The element the menu is positioned in. */
  documentRef: RefObject<HTMLElement>;
}

interface OpenMenu {
  query: string;
  from: number;
  to: number;
  top: number;
}

const STEP: Partial<Record<string, number>> = { ArrowDown: 1, ArrowUp: -1 };

/** The blocks a person can add, opened by typing a slash and filtered as they type on. */
const SlashMenu: FC<SlashMenuProps> = ({ editor, documentRef }) => {
  const { t } = useTranslation();
  const [menu, setMenu] = useState<OpenMenu>();
  const [active, setActive] = useState(0);
  // Where the person chose to keep the slash as text, until they leave it.
  const dismissedRef = useRef<number>();
  const menuRef = useRef<HTMLDivElement>(null);
  const menuId = useId();

  useEffect(() => {
    const update = () => {
      const command = editor.isFocused ? getSlashCommand(editor) : undefined;
      if (command?.from !== dismissedRef.current) {
        dismissedRef.current = undefined;
      }
      const container = documentRef.current;
      if (!command || !container || dismissedRef.current !== undefined) {
        setMenu(undefined);

        return;
      }
      const { bottom } = editor.view.coordsAtPos(command.to);
      const { top } = container.getBoundingClientRect();
      setMenu({ ...command, top: bottom - top });
    };
    editor.on('transaction', update);
    editor.on('focus', update);
    editor.on('blur', update);
    update();

    return () => {
      editor.off('transaction', update);
      editor.off('focus', update);
      editor.off('blur', update);
    };
  }, [documentRef, editor]);

  const query = menu?.query;
  const groups = useMemo(
    () =>
      BLOCK_MENU.map(({ labelKey, items }) => ({
        labelKey,
        items: items.filter((item) =>
          `${t(item.labelKey)} ${t(labelKey)}`
            .toLowerCase()
            .includes(query ?? '')
        ),
      })).filter(({ items }) => items.length > 0),
    [query, t]
  );
  const items = useMemo(() => groups.flatMap((group) => group.items), [groups]);

  useEffect(() => setActive(0), [query]);

  useEffect(() => {
    menuRef.current
      ?.querySelector('[data-active=true]')
      ?.scrollIntoView({ block: 'nearest' });
  }, [active, query]);

  const choose = ({ type }: BlockMenuItem) => {
    if (menu) {
      insertBlock(editor.chain().focus(), menu, type);
    }
  };

  const handleKey = (event: KeyboardEvent) => {
    const step = STEP[event.key];
    const chosen = items[active];
    let isHandled = false;
    if (event.key === 'Escape') {
      dismissedRef.current = menu?.from;
      setMenu(undefined);
      isHandled = true;
    } else if (chosen && step) {
      setActive((active + step + items.length) % items.length);
      isHandled = true;
    } else if (chosen && (event.key === 'Enter' || event.key === 'Tab')) {
      choose(chosen);
      isHandled = true;
    }
    if (isHandled) {
      event.preventDefault();
      event.stopPropagation();
    }
  };
  const handleKeyRef = useRef(handleKey);
  handleKeyRef.current = handleKey;

  const isOpen = menu !== undefined;
  useEffect(() => {
    const container = documentRef.current;
    if (!isOpen || !container) {
      return undefined;
    }
    // The cursor stays in the text, so the menu takes its keys on their way to the editor.
    const listener = (event: KeyboardEvent) => handleKeyRef.current(event);
    container.addEventListener('keydown', listener, true);

    return () => container.removeEventListener('keydown', listener, true);
  }, [documentRef, isOpen]);

  const activeType = isOpen ? items[active]?.type : undefined;
  useEffect(() => {
    if (!activeType) {
      return undefined;
    }
    // Focus stays in the text, so the text says which item the keys have reached.
    const { dom } = editor.view;
    dom.setAttribute('aria-controls', menuId);
    dom.setAttribute('aria-activedescendant', `${menuId}-${activeType}`);

    return () => {
      dom.removeAttribute('aria-controls');
      dom.removeAttribute('aria-activedescendant');
    };
  }, [activeType, editor, menuId]);

  if (!menu) {
    return null;
  }

  return (
    <div
      aria-label={t('label.block-plural')}
      className={`${ARTICLE_STYLES.menu} ${BLOCK_MENU_STYLES.slash}`}
      id={menuId}
      ref={menuRef}
      role="menu"
      style={{ top: menu.top }} // style-guard-allow: under the line being typed
      tabIndex={-1}
      // Pressing an item would otherwise take the cursor out of the text.
      onMouseDown={(event) => event.preventDefault()}>
      {groups.map((group) => (
        <div key={group.labelKey}>
          <div className={BLOCK_MENU_STYLES.group}>{t(group.labelKey)}</div>
          {group.items.map((item) => (
            <button
              className={
                item === items[active]
                  ? BLOCK_MENU_STYLES.itemOn
                  : BLOCK_MENU_STYLES.item
              }
              data-active={item === items[active]}
              id={`${menuId}-${item.type}`}
              key={item.type}
              role="menuitem"
              tabIndex={-1}
              type="button"
              onClick={() => choose(item)}>
              <item.Icon size={17} />
              <span className={BLOCK_MENU_STYLES.itemName}>
                {t(item.labelKey)}
              </span>
              <span aria-hidden="true" className={BLOCK_MENU_STYLES.itemHint}>
                {item.markdown}
              </span>
            </button>
          ))}
        </div>
      ))}
      {items.length === 0 && (
        <div className={BLOCK_MENU_STYLES.none}>
          {t('message.no-blocks-match')}
        </div>
      )}
    </div>
  );
};

export default SlashMenu;
