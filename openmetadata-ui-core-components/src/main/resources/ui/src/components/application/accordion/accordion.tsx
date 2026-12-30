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
import type { ReactNode } from 'react';
import { useContext } from 'react';
import { ChevronDown } from '../../../icons';
import type {
  ButtonProps as AriaButtonProps,
  DisclosureGroupProps as AriaDisclosureGroupProps,
  DisclosurePanelProps as AriaDisclosurePanelProps,
  DisclosureProps as AriaDisclosureProps,
} from 'react-aria-components';
import {
  Button as AriaButton,
  Disclosure as AriaDisclosure,
  DisclosureGroup as AriaDisclosureGroup,
  DisclosurePanel as AriaDisclosurePanel,
  DisclosureStateContext,
  Heading as AriaHeading,
} from 'react-aria-components';
import { cx } from '@/utils/cx';

export interface AccordionProps extends AriaDisclosureGroupProps {
  /**
   * Optional className for the accordion container.
   */
  className?: string;
}

export type AccordionItemVariant = 'default' | 'muted';

export type AccordionItemProps = AriaDisclosureProps & {
  /**
   * `muted` sits the item on the muted step, like a muted Card.
   * ADR:2026-10-27-settings-modal-surfaces-use-the-muted-step
   */
  variant?: AccordionItemVariant;
};

export interface AccordionHeaderProps extends AriaButtonProps {
  /**
   * The content to display in the accordion header trigger.
   */
  children: ReactNode;
  /**
   * When false, renders children directly without the grow-span wrapper or
   * built-in chevron — gives children full layout control (e.g. custom grids).
   * Defaults to true.
   */
  showChevron?: boolean;
  /**
   * Controls shown at the right of the header, before the chevron. They render
   * beside the trigger rather than inside it, because a button inside the
   * trigger button is invalid HTML and is announced as part of its name.
   */
  actions?: ReactNode;
}

export interface AccordionPanelProps extends AriaDisclosurePanelProps {
  /**
   * The content to display when the accordion item is expanded.
   */
  children: ReactNode;
  /**
   * Optional className for the panel content container.
   */
  className?: string;
  /**
   * When true, children are unmounted while the panel is collapsed instead of
   * just visually hidden. Use for heavy static content; leave false (default)
   * for content with internal state (e.g. form inputs), which would otherwise
   * reset on collapse.
   */
  unmountOnCollapse?: boolean;
}

/**
 * Accordion is a grouped set of expandable/collapsible sections, built on
 * react-aria DisclosureGroup for full accessibility support.
 *
 * @example
 * <Accordion>
 *   <AccordionItem id="item-1">
 *     <AccordionHeader>Section 1</AccordionHeader>
 *     <AccordionPanel>Content for section 1</AccordionPanel>
 *   </AccordionItem>
 *   <AccordionItem id="item-2">
 *     <AccordionHeader>Section 2</AccordionHeader>
 *     <AccordionPanel>Content for section 2</AccordionPanel>
 *   </AccordionItem>
 * </Accordion>
 */
export const Accordion = ({
  children,
  className,
  ...props
}: AccordionProps) => {
  return (
    <AriaDisclosureGroup
      {...props}
      className={cx(
        'tw:w-full tw:divide-y tw:divide-border-secondary tw:rounded-xl tw:outline-1 tw:-outline-offset-1 tw:outline-border-secondary tw:overflow-hidden',
        className
      )}>
      {children}
    </AriaDisclosureGroup>
  );
};

/**
 * AccordionItem represents a single collapsible section within an Accordion.
 * Must receive a unique `id` prop for the DisclosureGroup to track expanded state.
 */
export const AccordionItem = ({
  children,
  className,
  variant = 'default',
  ...props
}: AccordionItemProps) => {
  return (
    <AriaDisclosure
      {...props}
      className={(state) =>
        cx(
          'tw:group/item tw:w-full',
          variant === 'muted' ? 'tw:bg-primary_alt' : 'tw:bg-surface',
          state.isDisabled && 'tw:cursor-not-allowed tw:opacity-50',
          typeof className === 'function' ? className(state) : className
        )
      }>
      {children}
    </AriaDisclosure>
  );
};

/**
 * AccordionHeader renders the clickable trigger button for an AccordionItem.
 * It displays the header text and an animated chevron icon.
 */
export const AccordionHeader = ({
  children,
  className,
  showChevron = true,
  actions,
  ...props
}: AccordionHeaderProps) => {
  // With actions, the header is a grid: the trigger spans every column as a subgrid, so the
  // title stays in its own track and never runs under the actions in the middle column.
  const layout = actions
    ? 'tw:col-span-full tw:row-start-1 tw:grid tw:grid-cols-subgrid'
    : 'tw:flex tw:justify-between';

  const header = (
    <AriaHeading className={cx('tw:m-0', actions && layout)}>
      <AriaButton
        slot="trigger"
        {...props}
        className={(state) =>
          cx(
            // `outline-hidden` removed: the outline now draws the focus indicator (it
            // replaced a ring, which WebKit does not pixel-snap).
            'tw:w-full tw:cursor-pointer tw:items-center tw:gap-3 tw:px-6 tw:py-4 tw:text-left tw:transition tw:duration-200 tw:ease-in-out',
            layout,
            'tw:text-sm tw:font-semibold tw:text-primary',
            'tw:hover:bg-primary_hover',
            state.isFocusVisible &&
              'tw:outline-2 tw:-outline-offset-2 tw:outline-brand-300',
            state.isDisabled && 'tw:cursor-not-allowed tw:text-disabled',
            typeof className === 'function' ? className(state) : className
          )
        }>
        {showChevron || actions ? (
          <>
            <span className="tw:min-w-0 tw:grow">{children}</span>
            {showChevron && (
              <ChevronDown
                aria-hidden="true"
                className="tw:col-start-3 tw:size-5 tw:shrink-0 tw:text-fg-quaternary tw:transition-transform tw:duration-200 tw:ease-in-out tw:group-data-expanded/item:rotate-180"
              />
            )}
          </>
        ) : (
          children
        )}
      </AriaButton>
    </AriaHeading>
  );

  // The wrapper renders even without actions, so actions that come and go (e.g. hidden while
  // collapsed) never remount the trigger and drop keyboard focus.
  return (
    <div
      className={cx(
        actions && 'tw:grid tw:gap-x-3',
        actions &&
          (showChevron
            ? 'tw:grid-cols-[minmax(0,1fr)_auto_auto]'
            : 'tw:grid-cols-[minmax(0,1fr)_auto]')
      )}>
      {header}
      {actions && (
        <div className="tw:relative tw:z-10 tw:col-start-2 tw:row-start-1 tw:flex tw:items-center">
          {actions}
        </div>
      )}
    </div>
  );
};

/**
 * AccordionPanel is the collapsible content area of an AccordionItem.
 */
export const AccordionPanel = ({
  children,
  className,
  unmountOnCollapse = false,
  ...props
}: AccordionPanelProps) => {
  const state = useContext(DisclosureStateContext);
  const shouldRenderChildren = !unmountOnCollapse || state?.isExpanded;

  return (
    <AriaDisclosurePanel
      {...props}
      className={cx(
        'tw:overflow-hidden tw:border-t tw:border-border-secondary tw:px-6 tw:py-4 tw:text-sm tw:text-secondary',
        !state?.isExpanded && 'tw:hidden',
        className
      )}>
      {shouldRenderChildren ? children : null}
    </AriaDisclosurePanel>
  );
};
