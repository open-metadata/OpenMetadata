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
import {
  colGapClassMapping,
  gapClassMapping,
  rowGapClassMapping,
} from '@/constants/tailwindClasses.constants';
import { cx } from '@/utils/cx';
import { Children, Fragment, forwardRef, isValidElement } from 'react';
import type { HTMLAttributes, ReactNode } from 'react';

export type Direction = 'row' | 'col' | 'row-reverse' | 'col-reverse';
type Align = 'start' | 'center' | 'end' | 'stretch' | 'baseline';
type Justify = 'start' | 'center' | 'end' | 'between' | 'around' | 'evenly';
type Wrap = 'wrap' | 'nowrap' | 'wrap-reverse';

export type GapValues =
  | 0
  | 1
  | 2
  | 3
  | 4
  | 5
  | 6
  | 7
  | 8
  | 9
  | 10
  | 11
  | 12
  | 14
  | 16
  | 20
  | 24
  | 28
  | 32
  | 36
  | 40
  | 44
  | 48
  | 52
  | 56
  | 60
  | 64
  | 72
  | 80
  | 96;

const DIRECTION_CLASS: Record<Direction, string> = {
  row: 'tw:flex-row',
  col: 'tw:flex-col',
  'row-reverse': 'tw:flex-row-reverse',
  'col-reverse': 'tw:flex-col-reverse',
};

const ALIGN_CLASS: Record<Align, string> = {
  start: 'tw:items-start',
  center: 'tw:items-center',
  end: 'tw:items-end',
  stretch: 'tw:items-stretch',
  baseline: 'tw:items-baseline',
};

const JUSTIFY_CLASS: Record<Justify, string> = {
  start: 'tw:justify-start',
  center: 'tw:justify-center',
  end: 'tw:justify-end',
  between: 'tw:justify-between',
  around: 'tw:justify-around',
  evenly: 'tw:justify-evenly',
};

const WRAP_CLASS: Record<Wrap, string> = {
  wrap: 'tw:flex-wrap',
  nowrap: 'tw:flex-nowrap',
  'wrap-reverse': 'tw:flex-wrap-reverse',
};

export interface BoxProps extends HTMLAttributes<HTMLDivElement> {
  direction?: Direction;
  align?: Align;
  justify?: Justify;
  wrap?: Wrap;
  gap?: GapValues;
  rowGap?: GapValues;
  colGap?: GapValues;
  inline?: boolean;
  /** Group children so flex sizing applies to each item rather than its control. */
  itemClassName?: string;
  children?: ReactNode;
}

const getBoxItems = (
  children: ReactNode,
  itemClassName: string,
  keyPrefix = ''
): ReactNode[] =>
  Children.toArray(children).flatMap<ReactNode>((child, index) => {
    const key = `${keyPrefix}/${isValidElement(child) ? child.key : index}`;

    // Fragments group JSX, not layout items; keep their children independently spaced.
    if (
      isValidElement<{ children?: ReactNode }>(child) &&
      child.type === Fragment
    ) {
      return getBoxItems(child.props.children, itemClassName, key);
    }

    return [
      <div className={itemClassName} key={key}>
        {child}
      </div>,
    ];
  });

/**
 * **What it is:** a flex container. Layout goes through props: `direction`, `align`, `justify`,
 * `gap`, `wrap`.
 *
 * **Use for** every row or column of things. **Don't use** a raw `div` with `tw:flex` — and don't
 * put colours or borders on a Box when a `Card` is what you mean.
 *
 * **In AI mode** (316 files, the most used component): `direction="col"` and `align="center"` on
 * most; `gap={2}` (8px) is the default spacing, `gap={1}` for title + meta pairs,
 * `gap={3}`/`gap={4}` between groups and cards; `justify="between"` for a title row with actions
 * on the right.
 */
export const Box = forwardRef<HTMLDivElement, BoxProps>(function Box(
  {
    direction,
    align,
    justify,
    wrap,
    gap,
    rowGap,
    colGap,
    inline,
    itemClassName,
    className,
    children,
    ...props
  },
  ref
) {
  const gapClassName = gap === undefined ? undefined : gapClassMapping[gap];
  const rowGapClassName =
    rowGap === undefined ? undefined : rowGapClassMapping[rowGap];
  const colGapClassName =
    colGap === undefined ? undefined : colGapClassMapping[colGap];
  const items = itemClassName
    ? getBoxItems(children, itemClassName)
    : undefined;

  if (items?.length === 0) {
    return null;
  }

  return (
    <div
      ref={ref}
      {...props}
      className={cx(
        inline ? 'tw:inline-flex' : 'tw:flex',
        direction ? DIRECTION_CLASS[direction] : undefined,
        align ? ALIGN_CLASS[align] : undefined,
        justify ? JUSTIFY_CLASS[justify] : undefined,
        wrap ? WRAP_CLASS[wrap] : undefined,
        gapClassName,
        rowGapClassName,
        colGapClassName,
        className
      )}>
      {items ?? children}
    </div>
  );
});

Box.displayName = 'Box';
