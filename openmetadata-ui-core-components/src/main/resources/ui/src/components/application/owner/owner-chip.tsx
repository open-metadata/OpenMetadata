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
import type { CSSProperties, ReactElement, ReactNode } from 'react';
import { Link as AriaLink } from 'react-aria-components';
import { User01 as OwnersIcon } from '../../../icons/User01';
import { Teams as TeamsIcon } from '../../../icons/Teams';
import { cx } from '@/utils/cx';
import { Avatar } from '../../base/avatar/avatar';
import type { AvatarProps } from '../../base/avatar/avatar';
import { OwnerInheritedBadge } from './owner-inherited-badge';
import { getOwnerRenderer, resolveOwnerHref } from './owner-renderer';
import { getSubtleOwnerAvatarProps } from './owner-utils';
import type { OwnerChipProps } from './owner.types';

/** Hash a display name to a stable hue in [0, 360). */
const nameToHue = (name: string): number => {
  let hash = 0;
  for (let i = 0; i < name.length; i++) {
    hash = name.charCodeAt(i) + ((hash << 5) - hash);
  }

  return Math.abs(hash) % 360;
};

// Light reproduces the original 92%/40% HSL tint exactly; dark uses a deep
// tint with a light glyph, and a ring in the same hue.
const USER_AVATAR_CLASSES = [
  'tw:bg-[hsl(var(--avatar-hue)_100%_92%)]',
  'tw:text-[hsl(var(--avatar-hue)_70%_40%)]',
  'tw:dark:bg-[hsl(var(--avatar-hue)_40%_22%)]',
  'tw:dark:text-[hsl(var(--avatar-hue)_85%_78%)]',
  'tw:dark:border-[hsl(var(--avatar-hue)_45%_38%)]',
].join(' ');

const avatarSizeMap: Record<number, AvatarProps['size']> = {
  16: 'xxs',
  18: 'xxs',
  20: 'xs',
  24: 'xs',
  32: 'sm',
  40: 'md',
  48: 'lg',
  56: 'xl',
  64: '2xl',
};

export const OwnerChip = ({
  owner,
  variant,
  avatarSize = 24,
  isCompactView = true,
  ownerDisplayName,
  className,
  interactive = true,
}: OwnerChipProps) => {
  const resolvedSize = avatarSizeMap[avatarSize] ?? 'xs';
  const displayName =
    ownerDisplayName?.get(owner.name ?? '') ??
    owner.displayName ??
    owner.name ??
    owner.id;
  const subtle = variant === 'subtle';
  const nameClass = subtle
    ? cx(
        'tw:font-medium',
        avatarSize <= 20
          ? 'tw:text-xs tw:text-tertiary'
          : 'tw:text-[13px] tw:text-secondary'
      )
    : 'tw:text-sm tw:text-primary';
  const isTeam = owner.type === 'team';
  const PlaceholderIcon = owner.icon ?? (isTeam ? TeamsIcon : OwnersIcon);
  const nameStr =
    typeof displayName === 'string' ? displayName : owner.name ?? '';
  const hue = nameToHue(nameStr);
  // Inline colours cannot follow the theme, so a user's hue travels as a CSS
  // variable and USER_AVATAR_CLASSES pick the lightness per theme.
  const avatarStyle = isTeam
    ? {
        backgroundColor: 'var(--tw-color-utility-gray-200)',
      }
    : ({ '--avatar-hue': hue } as CSSProperties);

  const avatar = (
    <Avatar
      alt={typeof displayName === 'string' ? displayName : owner.name}
      badge={
        owner.inherited ? (
          <OwnerInheritedBadge size={resolvedSize} />
        ) : undefined
      }
      className={isTeam ? undefined : USER_AVATAR_CLASSES}
      contrastBorder={!isTeam}
      initials={
        typeof displayName === 'string' && !isTeam
          ? displayName.slice(0, 1).toUpperCase()
          : undefined
      }
      placeholderIcon={PlaceholderIcon}
      size={resolvedSize}
      src={owner.profileUrl}
      style={avatarStyle}
      {...(subtle && !isTeam && getSubtleOwnerAvatarProps(nameStr, avatarSize))}
    />
  );

  // The registered app renderer (owner hover card) wraps the chip so hover
  // behaviour is identical across compact chips, avatar stacks and the overflow
  // popover — no `renderOwnerContent` prop is threaded through the call sites.
  const withRenderer = (chip: ReactElement): ReactNode => {
    const render = interactive === true ? getOwnerRenderer() : undefined;

    return render ? render(owner, chip) : chip;
  };

  if (!isCompactView) {
    // The owner name carries its own data-testid nested inside the `owner-link`
    // wrapper so tests can target either the link (`owner-link`) or the owner by
    // name, and `owner-link` → name chains both resolve.
    //
    // No `title` attribute: the pre-refactor owner display never set one, and a
    // `title=displayName` collides with `getByTitle()` selectors used to pick an
    // owner inside filter dropdowns (case-insensitive substring match), breaking
    // Lineage/Impact-analysis owner-filter tests. The accessible name is carried
    // by the avatar's `alt` and the surrounding owner hover card.
    const nameNode = <span data-testid={nameStr}>{displayName}</span>;
    const href = interactive ? resolveOwnerHref(owner) : undefined;

    return withRenderer(
      <span
        className={cx(
          'tw:flex tw:items-center tw:gap-1.5 tw:min-w-0',
          subtle && 'tw:gap-2',
          className
        )}>
        {avatar}
        {/* AriaLink: a plain left click navigates through the app's
            RouterProvider instead of the browser; modified clicks (new tab)
            stay native. */}
        {href ? (
          <AriaLink
            className={cx(
              'tw:truncate tw:rounded-xs tw:outline-focus-ring tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
              nameClass
            )}
            data-testid="owner-link"
            href={href}>
            {nameNode}
          </AriaLink>
        ) : (
          <span
            className={cx('tw:truncate', nameClass)}
            data-testid="owner-link">
            {nameNode}
          </span>
        )}
      </span>
    );
  }

  return withRenderer(
    <span
      className={cx('tw:flex tw:items-center tw:gap-1 tw:min-w-0', className)}
      data-testid={nameStr}>
      {avatar}
    </span>
  );
};
