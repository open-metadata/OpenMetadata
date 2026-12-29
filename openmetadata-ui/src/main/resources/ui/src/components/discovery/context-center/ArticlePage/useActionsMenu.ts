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

import { KeyboardEvent, useCallback, useRef, useState } from 'react';
import { useCloseOutside } from './useCloseOutside';

const ITEMS = '[role^=menuitem]';
const CHECKED = '[role=menuitemradio][aria-checked=true]';
const STEPS: Partial<Record<string, number>> = { ArrowDown: 1, ArrowUp: -1 };

const focusOnOpen = (menu: HTMLElement | null) =>
  (
    menu?.querySelector<HTMLElement>(CHECKED) ??
    menu?.querySelector<HTMLElement>(ITEMS)
  )?.focus();

const focusNext = (menu: HTMLElement, step: number) => {
  const items = [...menu.querySelectorAll<HTMLElement>(ITEMS)];
  const at = items.findIndex((item) => item === document.activeElement);
  items.at((at + step) % items.length)?.focus();
};

/**
 * A menu under a button: it takes the focus when it opens, arrow keys move through it, and Escape
 * goes back to the button.
 */
export const useActionsMenu = () => {
  const [isOpen, setIsOpen] = useState(false);
  /** Holds the button and the menu. */
  const containerRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const close = useCallback(() => setIsOpen(false), []);
  useCloseOutside(containerRef, isOpen, close);

  const closeToButton = () => {
    close();
    buttonRef.current?.focus();
  };

  const handleKey = (event: KeyboardEvent<HTMLDivElement>) => {
    const step = STEPS[event.key];
    if (step) {
      event.preventDefault();
      focusNext(event.currentTarget, step);
    } else if (event.key === 'Escape') {
      // Also tells the page to stay maximized.
      event.preventDefault();
      closeToButton();
    } else if (event.key === 'Tab') {
      close();
    }
  };

  return {
    isOpen,
    close,
    closeToButton,
    containerRef,
    buttonProps: {
      'aria-expanded': isOpen,
      'aria-haspopup': 'menu' as const,
      ref: buttonRef,
      onClick: () => setIsOpen(!isOpen),
    },
    menuProps: {
      ref: focusOnOpen,
      role: 'menu',
      tabIndex: -1,
      onKeyDown: handleKey,
    },
  };
};
