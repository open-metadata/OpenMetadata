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
import { borderAfter, borderAfter2 } from '@/utils/tailwindClasses';
import { cx, sortCx } from '@/utils/cx';
import type { HTMLAttributes, ReactNode } from 'react';
import { createContext, forwardRef, useContext, useMemo } from 'react';

// ─── Size context ──────────────────────────────────────────────────────────────

export type CardSize = 'sm' | 'md' | 'lg';

const CardContext = createContext<{ size: CardSize }>({ size: 'md' });

// ─── Shared size styles ────────────────────────────────────────────────────────

const sizes = sortCx({
  sm: { padding: 'tw:px-4 tw:py-2' },
  md: { padding: 'tw:px-6 tw:py-3' },
  lg: { padding: 'tw:px-8 tw:py-4' },
});

// ─── Root card styles ──────────────────────────────────────────────────────────

export const cardStyles = sortCx({
  common: {
    root: 'tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2 tw:relative tw:overflow-hidden tw:rounded-xl tw:transition tw:duration-100',
  },
  variants: {
    default: {
      root: 'tw:border-1 tw:border-subtle tw:bg-surface',
    },
    elevated: {
      root: 'tw:border-1 tw:border-subtle tw:bg-surface tw:shadow-md',
    },
    outlined: { root: 'tw:border-2 tw:border-primary tw:bg-surface' },
    ghost: { root: 'tw:bg-transparent' },
    // Matches the Explore search card: a solid border, white in light mode and
    // one step below the surrounding surface in dark mode (bg-primary_alt).
    muted: {
      root: 'tw:border-1 tw:border-secondary tw:bg-primary_alt',
    },
    // A clickable grid tile (Connections, Marketplace, Domains cards): white in
    // light, one step below the surface in dark, and it lightens on hover.
    tile: {
      root: 'tw:border-1 tw:border-secondary tw:bg-primary_alt tw:shadow-xs',
    },
    // A clickable summary tile (Ontology Studio overview counts): the default
    // surface, with a light brand edge and a soft lift on hover.
    stat: {
      root: 'tw:border-1 tw:border-subtle tw:bg-surface',
    },
  },
  colors: {
    default: { root: '' },
    secondary: { root: 'tw:bg-secondary' },
    brand: {
      root: 'tw:bg-utility-brand-50 tw:border-1 tw:border-utility-brand-200',
    },
    brandOutlined: {
      root: 'tw:border-1 tw:border-utility-brand-200',
    },
    error: {
      root: 'tw:bg-utility-error-50 tw:border-1 tw:border-utility-error-200',
    },
    warning: {
      root: 'tw:bg-utility-warning-50 tw:border-1 tw:border-utility-warning-200',
    },
    success: {
      root: 'tw:bg-utility-success-50 tw:border-1 tw:border-utility-success-200',
    },
  },
  interactive: { root: 'tw:cursor-pointer' },
  interactiveVariants: {
    default: { root: 'tw:hover:bg-primary_hover tw:hover:border-primary' },
    elevated: { root: 'tw:hover:bg-primary_hover tw:hover:shadow-lg' },
    outlined: { root: 'tw:hover:bg-secondary tw:hover:border-primary' },
    ghost: {
      root: 'tw:hover:bg-secondary tw:hover:border-1 tw:hover:border-inset tw:hover:border-secondary',
    },
    muted: {
      root: 'tw:hover:shadow-lg tw:motion-safe:hover:-translate-y-0.5',
    },
    tile: { root: 'tw:hover:bg-primary_hover' },
    stat: { root: 'tw:hover:border-utility-brand-300 tw:hover:shadow-sm' },
  },
  // A selected card shows a 2px brand edge without changing its layout or its
  // outline (the focus ring): the card's own border turns brand and ::after
  // adds whatever width is missing, which depends on the variant's border.
  selected: { root: 'tw:border-brand tw:after:outline-brand' },
  selectedVariants: {
    default: { root: borderAfter },
    elevated: { root: borderAfter },
    outlined: { root: '' },
    ghost: { root: borderAfter2 },
    muted: { root: borderAfter },
    tile: { root: borderAfter },
    stat: { root: borderAfter },
  },
});

// ─── Sub-component interfaces ──────────────────────────────────────────────────

export interface CardHeaderProps
  extends Omit<HTMLAttributes<HTMLDivElement>, 'title'> {
  title?: ReactNode;
  subtitle?: ReactNode;
  extra?: ReactNode;
  /** A header that opens a panel rather than a card body needs no rule under it. */
  hasDivider?: boolean;
}

export interface CardContentProps extends HTMLAttributes<HTMLDivElement> {
  children?: ReactNode;
}

export interface CardFooterProps extends HTMLAttributes<HTMLDivElement> {
  children?: ReactNode;
}

// ─── Sub-components ────────────────────────────────────────────────────────────

const CardHeader = ({
  title,
  subtitle,
  extra,
  hasDivider = true,
  className,
  ...props
}: CardHeaderProps) => {
  const { size } = useContext(CardContext);

  return (
    <div
      {...props}
      className={cx(
        'tw:flex tw:items-start tw:justify-between tw:gap-4',
        hasDivider && 'tw:border-b tw:border-inherit',
        sizes[size].padding,
        className
      )}>
      {(title || subtitle) && (
        <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
          {title && (
            <div className="tw:text-sm tw:font-semibold tw:text-primary">
              {title}
            </div>
          )}
          {subtitle && (
            <div className="tw:text-sm tw:text-tertiary">{subtitle}</div>
          )}
        </div>
      )}
      {extra && <div className="tw:shrink-0">{extra}</div>}
    </div>
  );
};
CardHeader.displayName = 'Card.Header';

const CardContent = ({ children, className, ...props }: CardContentProps) => {
  const { size } = useContext(CardContext);

  return (
    <div {...props} className={cx(sizes[size].padding, className)}>
      {children}
    </div>
  );
};
CardContent.displayName = 'Card.Content';

const CardFooter = ({ children, className, ...props }: CardFooterProps) => {
  const { size } = useContext(CardContext);

  return (
    <div
      {...props}
      className={cx(
        'tw:border-t tw:border-subtle',
        sizes[size].padding,
        className
      )}>
      {children}
    </div>
  );
};
CardFooter.displayName = 'Card.Footer';

// ─── Root card ─────────────────────────────────────────────────────────────────

export interface CardProps extends HTMLAttributes<HTMLDivElement> {
  children?: ReactNode;
  variant?: keyof typeof cardStyles.variants;
  color?: keyof typeof cardStyles.colors;
  size?: CardSize;
  isClickable?: boolean;
  isSelected?: boolean;
}

const CardBase = forwardRef<HTMLDivElement, CardProps>(
  (
    {
      className,
      children,
      variant = 'default',
      color = 'default',
      size = 'md',
      isClickable = false,
      isSelected = false,
      ...props
    },
    ref
  ) => {
    const contextValue = useMemo(() => ({ size }), [size]);

    return (
      <CardContext.Provider value={contextValue}>
        <div
          ref={ref}
          {...props}
          className={cx(
            cardStyles.common.root,
            cardStyles.variants[variant].root,
            cardStyles.colors[color].root,
            isClickable && cardStyles.interactive.root,
            isClickable && cardStyles.interactiveVariants[variant].root,
            isSelected && cardStyles.selected.root,
            isSelected && cardStyles.selectedVariants[variant].root,
            className
          )}>
          {children}
        </div>
      </CardContext.Provider>
    );
  }
);

CardBase.displayName = 'Card';

type CardComponent = typeof CardBase & {
  Header: typeof CardHeader;
  Content: typeof CardContent;
  Footer: typeof CardFooter;
};

/**
 * **What it is:** a bordered panel with optional `Card.Header` (title, subtitle, `extra` actions),
 * `Card.Content` and `Card.Footer`.
 *
 * **Use for** any panel, tile or clickable item: item cards in a grid, section panels on detail
 * pages. A metric tile is a `StatCard`. **Don't use** a `div` with `rounded-xl border p-4`. Inside a modal, drawer or
 * another surface panel, use `variant="muted"`
 * (ADR:2026-11-05-nested-cards-sit-one-step-off-their-panel); a card on the page keeps the default.
 *
 * **Clickable cards:** `isClickable` only adds the pointer and hover styles. Make the card operable
 * too: a link, or `role="button"`, `tabIndex={0}` and an Enter/Space handler.
 *
 * **In AI mode:** `size="sm"` for tiles and item cards. Almost always `Card.Content` >
 * `Box direction="col"`.
 *
 * **Typography:** header title 14/600, subtitle 14/400 tertiary.
 *
 * **Compose with:** `FeaturedIcon` (leading tile), `Typography` title + meta pair,
 * `BadgeWithDot` status, `Button color="link-color"` "see all".
 */
export const Card = CardBase as CardComponent;
Card.Header = CardHeader;
Card.Content = CardContent;
Card.Footer = CardFooter;
