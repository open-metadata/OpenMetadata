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

import { Box } from '@openmetadata/ui-core-components';
import { FC, useEffect, useId, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { CATALOG_PICKER } from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { useCloseOutside } from '../../../discovery/context-center/ArticlePage/useCloseOutside';
import { CATALOG_ASSETS, CATALOG_KIND_WORDS } from './catalogItem.constants';
import { CatalogKind, CatalogOption } from './catalogItem.types';
import { KIND_ICONS } from './CatalogItemIcon';
import CatalogOptionList from './CatalogOptionList';
import { useCatalogPicker } from './useCatalogPicker';

interface CatalogItemPickerProps {
  kind: CatalogKind;
  /** What the block shows now, if anything. */
  chosenId?: string;
  /** What the article already uses, which is offered first. */
  usedIds: string[];
  onPick: (option: CatalogOption) => void;
  /** For a click elsewhere, which leaves the block as it is. */
  onClose: () => void;
  /** For Escape, and for Backspace when the field is empty and the block shows nothing yet. */
  onCancel: () => void;
}

/** What is printed on the keys, which is not translated. */
const KEY_HINTS = { cancel: 'esc', nextTab: 'tab' };

/**
 * Searches the catalog for what a block shows, inside the block.
 *
 * This is not the core combobox. While its list is open, that one hides everything around it from
 * screen readers by changing the elements of the text it stands in. The editor takes that for an
 * edit and draws them again, the new ones are hidden too, and the page never answers again.
 */
const CatalogItemPicker: FC<CatalogItemPickerProps> = ({
  kind,
  chosenId,
  usedIds,
  onPick,
  onClose,
  onCancel,
}) => {
  const { t } = useTranslation();
  const id = useId();
  const frameRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const picker = useCatalogPicker({
    kind,
    chosenId,
    usedIds,
    onPick,
    onCancel,
  });
  const Icon = KIND_ICONS[kind];
  const label = t(CATALOG_KIND_WORDS[kind].search);

  useCloseOutside(frameRef, true, onClose);

  useEffect(() => {
    // After the editor, which puts the cursor back into the text once it has added the block.
    const timer = setTimeout(() =>
      inputRef.current?.focus({ preventScroll: true })
    );

    return () => clearTimeout(timer);
  }, []);

  useEffect(() => {
    if (!picker.isLoading) {
      menuRef.current?.scrollIntoView({ block: 'nearest' });
    }
  }, [picker.isLoading]);

  useEffect(() => {
    menuRef.current
      ?.querySelectorAll('[aria-selected=true], [aria-pressed=true]')
      .forEach((shown) =>
        shown.scrollIntoView({ block: 'nearest', inline: 'nearest' })
      );
  }, [picker.activeId, picker.type]);

  return (
    <div
      data-catalog-picker
      className={CATALOG_PICKER.frame}
      data-testid="catalog-picker"
      ref={frameRef}>
      <div className={CATALOG_PICKER.field}>
        <Icon aria-hidden="true" className="tw:flex-none" size={18} />
        <input
          aria-activedescendant={
            picker.activeId ? `${id}-${picker.activeId}` : undefined
          }
          aria-autocomplete="list"
          aria-controls={id}
          aria-expanded="true"
          aria-label={label}
          autoComplete="off"
          className={CATALOG_PICKER.input}
          placeholder={label}
          ref={inputRef}
          role="combobox"
          spellCheck={false}
          value={picker.text}
          onChange={({ target }) => picker.search(target.value)}
          onKeyDown={picker.handleKey}
        />
        <span aria-hidden="true" className={CATALOG_PICKER.key}>
          {KEY_HINTS.cancel}
        </span>
      </div>
      {/* Pressing something in the list would otherwise take the cursor out of the field. */}
      <Box
        className={CATALOG_PICKER.menu}
        direction="col"
        ref={menuRef}
        onMouseDown={(event) => event.preventDefault()}>
        {picker.tabs.length > 0 && (
          <div className={CATALOG_PICKER.tabs}>
            <div className={CATALOG_PICKER.tabList}>
              {picker.tabs.map((tab) => (
                <button
                  aria-pressed={tab === picker.type}
                  className={
                    tab === picker.type
                      ? CATALOG_PICKER.tabOn
                      : CATALOG_PICKER.tab
                  }
                  key={tab ?? 'all'}
                  tabIndex={-1}
                  type="button"
                  onClick={() => picker.openTab(tab)}>
                  {t(tab ? CATALOG_ASSETS[tab].label : 'label.all')}
                </button>
              ))}
            </div>
            <span aria-hidden="true" className={CATALOG_PICKER.switch}>
              {t('label.switch')}
              <span className={CATALOG_PICKER.key}>{KEY_HINTS.nextTab}</span>
            </span>
          </div>
        )}
        <CatalogOptionList
          chosenId={chosenId}
          id={id}
          kind={kind}
          picker={picker}
          onPick={onPick}
        />
      </Box>
    </div>
  );
};

export default CatalogItemPicker;
