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

import { KeyboardEvent, useState } from 'react';
import { AssetType, CatalogKind, CatalogOption } from './catalogItem.types';
import { useCatalogOptions } from './useCatalogOptions';

interface CatalogPickerRequest {
  kind: CatalogKind;
  /** What the block shows now, if anything. */
  chosenId?: string;
  usedIds: string[];
  onPick: (option: CatalogOption) => void;
  onCancel: () => void;
}

/** What is typed, which tab and row it is on, and what the keys do in the search field. */
export const useCatalogPicker = ({
  kind,
  chosenId,
  usedIds,
  onPick,
  onCancel,
}: CatalogPickerRequest) => {
  const [text, setText] = useState('');
  const [tab, setTab] = useState<AssetType>();
  const [active, setActive] = useState(0);
  const found = useCatalogOptions({ kind, text, type: tab, usedIds });
  const options = [...found.used, ...found.others];
  const activeIndex = Math.min(active, options.length - 1);
  /** The first tab has every type. One type alone needs no tabs. */
  const tabs: Array<AssetType | undefined> =
    found.types.length > 1 ? [undefined, ...found.types] : [];

  const search = (next: string) => {
    setText(next);
    setActive(0);
  };

  const openTab = (next?: AssetType) => {
    setTab(next);
    setActive(0);
  };

  const switchTab = (by: number) =>
    openTab(tabs[(tabs.indexOf(found.type) + by + tabs.length) % tabs.length]);

  const step = (by: number) => {
    const next = (activeIndex + by + options.length) % options.length;
    setActive(next);
    if (next === options.length - 1) {
      found.loadMore();
    }
  };

  const pickActive = () => {
    // Not from a list that is still for what was typed before.
    if (found.isCurrent) {
      onPick(options[activeIndex]);
    }
  };

  const getKeyAction = ({
    key,
    shiftKey,
  }: KeyboardEvent): (() => void) | undefined => {
    const isBlank = !text && !chosenId;
    const actions: Partial<Record<string, () => void>> = {
      Escape: onCancel,
      ...(isBlank && { Backspace: onCancel }),
      ...(tabs.length > 0 && { Tab: () => switchTab(shiftKey ? -1 : 1) }),
      ...(options.length > 0 && {
        ArrowDown: () => step(1),
        ArrowUp: () => step(-1),
        Enter: pickActive,
      }),
    };

    return actions[key];
  };

  const handleKey = (event: KeyboardEvent) => {
    // Enter and the arrows first belong to the characters someone is still composing.
    const action = event.nativeEvent.isComposing
      ? undefined
      : getKeyAction(event);
    if (action) {
      event.preventDefault();
      event.stopPropagation();
      action();
    }
  };

  return {
    ...found,
    text,
    tabs,
    activeIndex,
    activeId: options[activeIndex]?.id,
    search,
    openTab,
    handleKey,
    setActive,
  };
};
