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

import { CloseButton } from '@/components/base/buttons/close-button';
import { FeaturedIcon } from '@/components/foundations/featured-icon/featured-icon';
import { cx } from '@/utils/cx';
import {
  AlertCircle,
  Alert as AlertIcon,
  CheckCircle,
  InfoCircle,
} from '../../../icons';
import type { FC, HTMLAttributes, ReactNode } from 'react';

export type AlertVariant = 'success' | 'warning' | 'error' | 'brand' | 'gray';

type FeaturedIconColor = 'brand' | 'gray' | 'success' | 'warning' | 'error';

const variantStyles: Record<
  AlertVariant,
  {
    root: string;
    iconColor: FeaturedIconColor;
    defaultIcon: FC<{ className?: string }>;
  }
> = {
  // Severity roles preserve the intended contrast on each theme surface;
  // palette steps invert independently and are reserved for data-bound color.
  success: {
    root: 'tw:border-success-subtle tw:bg-success-primary',
    iconColor: 'success',
    defaultIcon: CheckCircle,
  },
  warning: {
    root: 'tw:border-warning-subtle tw:bg-warning-primary',
    iconColor: 'warning',
    defaultIcon: AlertIcon,
  },
  error: {
    root: 'tw:border-error-subtle tw:bg-error-primary',
    iconColor: 'error',
    defaultIcon: AlertCircle,
  },
  brand: {
    root: 'tw:border-utility-blue-300 tw:bg-utility-blue-50',
    iconColor: 'brand',
    defaultIcon: InfoCircle,
  },
  gray: {
    root: 'tw:border-utility-gray-300 tw:bg-primary',
    iconColor: 'gray',
    defaultIcon: InfoCircle,
  },
};

export interface AlertProps
  extends Omit<HTMLAttributes<HTMLDivElement>, 'title'> {
  /** success, warning, error, brand or gray */
  variant: AlertVariant;
  /**
   * Bold heading text. Optional: an alert may carry only a body, which is how
   * antd's `description`-only alerts are shaped, and requiring a title there
   * would mean inventing user-facing copy at the call site.
   */
  title?: ReactNode;
  /** Body content and optional action buttons */
  children?: ReactNode;
  /** Override the default variant icon */
  icon?: FC<{ className?: string }>;
  /** Set false to drop the leading icon, like antd's Alert without `showIcon`. */
  showIcon?: boolean;
  /** Size forwarded to FeaturedIcon — defaults to 'md' */
  iconSize?: 'sm' | 'md' | 'lg' | 'xl';
  /** 'square' renders the icon in a rounded-rect container instead of a circle */
  iconShape?: 'circle' | 'square';
  /** Corner radius for a square icon container */
  iconRadius?: 'sm' | 'md' | 'lg' | 'xl';
  /** Adds a variant-coloured border around the icon container */
  iconOutlined?: boolean;
  /** 'white' overrides the coloured icon background with a plain white fill */
  iconBgColor?: 'colored' | 'white';
  /** Node rendered on the far right, always vertically centred */
  rightContent?: ReactNode;
  /** Shows the × close button when true. */
  closable?: boolean;
  /** Called when the × close button is clicked. */
  onClose?: () => void;
}

/**
 * **What it is:** an inline banner with `variant` success / warning / error / brand / gray, a title,
 * text and optional actions.
 *
 * **Use for** page- or section-level notices: a limit reached, a feature unavailable, a failed run.
 * **Don't use** for transient confirmation (`toast`) or field errors (`Input hint`).
 *
 * **In AI mode** (32 files): mostly `warning` and `error`; actions as `Button color="secondary"`
 * or `link-color` `size="sm"` in `rightContent`.
 *
 * **Typography:** title 14/600, body 14/400.
 */
export const Alert = ({
  variant,
  title,
  children,
  icon,
  showIcon = true,
  iconSize = 'md',
  iconShape,
  iconRadius,
  iconOutlined,
  iconBgColor,
  rightContent,
  closable = false,
  onClose,
  className,
  ...props
}: AlertProps) => {
  const styles = variantStyles[variant];
  const Icon = icon ?? styles.defaultIcon;
  // Only stack (and top-align the icon) when there is a heading above a body.
  // A body on its own reads as a single block, so it stays centred next to the
  // icon exactly as a title on its own already did.
  const hasTitle = title !== undefined && title !== null && title !== '';
  const isStacked = Boolean(children) && hasTitle;

  return (
    <div
      {...props}
      className={cx(
        'tw:flex tw:w-full tw:gap-3 tw:rounded-xl tw:border tw:px-4',
        isStacked ? 'tw:items-start tw:py-4' : 'tw:items-center tw:py-2',
        styles.root,
        className
      )}
      role="alert">
      {showIcon && (
        <FeaturedIcon
          bgColor={iconBgColor}
          className={cx('tw:shrink-0', isStacked && 'tw:self-start')}
          color={styles.iconColor}
          data-testid="alert-icon"
          icon={Icon}
          outlined={iconOutlined}
          radius={iconRadius}
          shape={iconShape}
          size={iconSize}
        />
      )}

      <div className="tw:flex tw:min-w-0 tw:flex-1 tw:flex-col tw:text-sm">
        {hasTitle && (
          // A div rather than a p: `title` takes a ReactNode now, and block
          // content inside a <p> is invalid nesting that React will warn on
          // and the parser will silently restructure.
          <div
            className="tw:font-semibold tw:text-secondary"
            data-testid="alert-title">
            {title}
          </div>
        )}

        {children && (
          <div className="tw:text-tertiary" data-testid="alert-children">
            {children}
          </div>
        )}
      </div>

      {rightContent && (
        <div
          className="tw:shrink-0 tw:self-center"
          data-testid="alert-right-content">
          {rightContent}
        </div>
      )}

      {closable && (
        <CloseButton
          className="tw:shrink-0"
          data-testid="alert-close-button"
          label="Close alert"
          size="sm"
          onPress={onClose}
        />
      )}
    </div>
  );
};
