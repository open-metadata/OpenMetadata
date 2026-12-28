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
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx } from '@/utils/cx';
import { CSSProperties, FC, MouseEvent } from 'react';
import { Package } from '../../../icons/Package';
import { Badge, BadgeWithButton } from '../../base/badges/badges';
import { TagChipContent } from './tag-chip-content';
import {
  DEFAULT_TAG_COLOR,
  DEFAULT_TAG_MAX_WIDTH,
  ICON_PX,
} from './tag.constants';
import { EntityTagProps } from './tag.types';

/**
 * Data product tag — shadowed badge with NO background, 1px border on 3 sides,
 * and a prominent 4px left accent at full colour opacity.
 * Default icon: Package. Color defaults to DEFAULT_TAG_COLOR. Tint colors (border/
 * left-accent/text/close-icon) are computed in CSS via color-mix() off the
 * --tag-color custom property — see styles/globals.css.
 */
export const DataProductTag: FC<
  EntityTagProps & { variant?: 'accent' | 'neutral' }
> = ({
  variant = 'accent',
  label,
  color,
  icon,
  size = 'sm',
  onDelete,
  href,
  maxWidth = DEFAULT_TAG_MAX_WIDTH,
  disabled,
  className,
  tooltip,
  closeButtonTestId,
  ...otherProps
}) => {
  const { t } = useCoreTranslation();
  const neutral = variant === 'neutral';
  const iconSize = neutral && size === 'sm' ? 11 : ICON_PX[size];
  const resolvedColor = color ?? DEFAULT_TAG_COLOR;
  const tagColorStyle = { '--tag-color': resolvedColor } as CSSProperties;

  const content = (
    <TagChipContent
      defaultIcon={
        <Package
          className={neutral ? 'tw:text-fg-tertiary' : 'tag-color-text'}
          height={iconSize}
          width={iconSize}
        />
      }
      gap={neutral ? 'wide' : undefined}
      icon={icon}
      iconSize={iconSize}
      iconTestId="data-product-icon"
      label={label}
      labelClassName={neutral ? 'tw:text-secondary' : 'tag-color-text'}
      maxWidth={maxWidth}
    />
  );

  const sharedProps = {
    ...otherProps,
    className: cx(
      neutral
        ? 'tw:rounded-md tw:border tw:border-secondary tw:bg-utility-gray-100 tw:px-2 tw:py-px tw:font-medium tw:shadow-none'
        : 'tag-accent',
      neutral && size === 'sm' && 'tw:text-xs tw:leading-[15px]',
      disabled && 'tw:cursor-not-allowed tw:opacity-50',
      className
    ),
    bordered: !neutral,
    color: 'gray' as const,
    size,
    tooltip,
    type: 'modern' as const,
  };

  if (onDelete) {
    return (
      <BadgeWithButton
        {...sharedProps}
        buttonLabel={t('label.remove-entity', { entity: label })}
        buttonTestId={closeButtonTestId}
        className={cx(
          sharedProps.className,
          !neutral && 'tag-accent__close-icon'
        )}
        isDisabled={disabled}
        style={neutral ? undefined : tagColorStyle}
        onButtonClick={(e: MouseEvent<HTMLButtonElement>) => {
          e.stopPropagation();
          onDelete(e.nativeEvent);
        }}>
        {content}
      </BadgeWithButton>
    );
  }

  return (
    <Badge
      {...sharedProps}
      href={disabled ? undefined : href}
      style={neutral ? undefined : tagColorStyle}>
      {content}
    </Badge>
  );
};
