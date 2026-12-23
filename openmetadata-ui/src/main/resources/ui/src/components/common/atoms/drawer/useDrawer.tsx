/*
 *  Copyright 2024 Collate.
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

import { SlideoutMenu } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { ReactNode, useCallback, useMemo, useState } from 'react';

export interface DrawerConfig {
  width?: number | string;
  onClose?: () => void;
  /**
   * Runs once before the drawer closes regardless of how the close is
   * triggered: a programmatic `closeDrawer()` call, the header close button,
   * the footer Cancel button, the Escape key, or a backdrop click. Use this for
   * cleanup that must run on every close (e.g. resetting form state, discarding
   * pending edits). It fires before `onClose`.
   */
  onBeforeClose?: () => void;
  onOpen?: () => void;
  closeOnEscape?: boolean;
  /**
   * Whether a backdrop click closes the drawer. Off by default so a stray
   * click never discards a half-filled form
   * (ADR:2026-12-04-creation-drawers-are-slideout-menu-guide-variants).
   */
  closeOnBackdrop?: boolean;
  children?: ReactNode;
  defaultOpen?: boolean;
  testId?: string;
  /** Accessible name of the drawer's dialog; a dialog without one is announced by role only. */
  ariaLabel?: string;
  className?: string;
  /**
   * Animates width changes over the Form Hint column's 240ms collapse, so the
   * drawer and the column move together instead of the drawer snapping first.
   */
  animateWidth?: boolean;
}

export const useDrawer = (config: DrawerConfig = {}) => {
  const [open, setOpen] = useState(config.defaultOpen || false);

  const openDrawer = useCallback(() => {
    setOpen(true);
    config.onOpen?.();
  }, [config.onOpen]);

  const closeDrawer = useCallback(() => {
    config.onBeforeClose?.();
    setOpen(false);
    config.onClose?.();
  }, [config.onBeforeClose, config.onClose]);

  const toggleDrawer = useCallback(() => {
    setOpen((prev) => !prev);
  }, []);

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (isOpen) {
        openDrawer();
      } else {
        closeDrawer();
      }
    },
    [openDrawer, closeDrawer]
  );

  const drawer = useMemo(
    () => (
      <SlideoutMenu
        aria-label={config.ariaLabel}
        className={({ isEntering, isExiting }) =>
          // Not while sliding in or out: `duration-*` also sets the slide
          // animation's duration.
          classNames(
            config.className,
            config.animateWidth &&
              !isEntering &&
              !isExiting &&
              'tw:transition-[max-width] tw:duration-[240ms] tw:ease-in-out'
          )
        }
        data-testid={config.testId}
        isDismissable={config.closeOnBackdrop === true}
        isKeyboardDismissDisabled={config.closeOnEscape === false}
        isOpen={open}
        variant="floating"
        width={config.width}
        onOpenChange={handleOpenChange}>
        {config.children}
      </SlideoutMenu>
    ),
    [
      open,
      config.children,
      config.testId,
      config.ariaLabel,
      config.closeOnBackdrop,
      config.className,
      config.animateWidth,
      config.closeOnEscape,
      config.width,
      handleOpenChange,
    ]
  );

  return {
    open,
    isOpen: open,

    openDrawer,
    closeDrawer,
    toggleDrawer,
    setOpen,

    drawer,
  };
};
