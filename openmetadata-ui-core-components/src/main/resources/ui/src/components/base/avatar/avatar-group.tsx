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
import { Teams as TeamsIcon } from '../../../icons/Teams';
import type { ReactNode } from 'react';
import { Button as AriaButton, Link as AriaLink } from 'react-aria-components';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx } from '@/utils/cx';
import { HoverCard } from '../../application/hover-card/hover-card';
import {
  getOwnerRenderer,
  resolveOwnerHref,
} from '../../application/owner/owner-renderer';
import {
  getSubtleOwnerAvatarProps,
  type OwnerAvatarVariant,
} from '../../application/owner/owner-utils';
import { OwnerInheritedBadge } from '../../application/owner/owner-inherited-badge';
import { OwnerOverflowPopoverContent } from '../../application/owner/owner-overflow-popover-content';
import type { OwnerInteractivity } from '../../application/owner/owner.types';
import type { AvatarSize, OwnerEntityReference } from '../../../types';
import { getFirstAlphanumeric } from './utils';
import type { AvatarProps } from './avatar';
import { Avatar } from './avatar';

// Maps numeric pixel size to Avatar size string
const groupAvatarSizeMap: Record<number, AvatarProps['size']> = {
  16: 'xxs',
  18: 'xxs',
  20: 'xs',
  24: 'xs',
  28: 'xs',
  32: 'sm',
  36: 'sm',
  40: 'md',
  48: 'lg',
  56: 'xl',
  64: '2xl',
};

export interface AvatarGroupProps {
  variant?: OwnerAvatarVariant;
  owners: OwnerEntityReference[];
  /** Max avatars shown before collapsing to +N. Default 3. */
  maxCount?: number;
  /** Avatar pixel size (16–64). Default 24. */
  avatarSize?: AvatarSize;
  className?: string;
  ownerDisplayName?: Map<string, ReactNode>;
  overflowTitleLabel?: string;
  overflowTeamsLabel?: string;
  overflowUsersLabel?: string;
  /** Show the "N Owners"/group labels in the overflow popover (default true). */
  showOverflowHeadings?: boolean;
  /**
   * `true`: avatars link to their profiles, carry the owner hover card, and
   * `+N` opens the list. `'links'`: the links only. `false`: none of them.
   * @default true
   */
  interactive?: OwnerInteractivity;
}

export const AvatarGroup = ({
  variant,
  owners,
  maxCount = 3,
  avatarSize = 24,
  className,
  ownerDisplayName,
  overflowTitleLabel,
  overflowTeamsLabel,
  overflowUsersLabel,
  showOverflowHeadings = true,
  interactive = true,
}: AvatarGroupProps) => {
  const { t } = useCoreTranslation();
  const resolvedSize = groupAvatarSizeMap[avatarSize] ?? 'xs';
  const visibleOwners = owners.slice(0, maxCount);
  const overflowCount = Math.max(0, owners.length - maxCount);
  const overlapPx = Math.round(avatarSize / 4);

  const renderSingleAvatar = (owner: OwnerEntityReference) => {
    const rawDisplayName =
      ownerDisplayName?.get(owner.name ?? '') ??
      owner.displayName ??
      owner.name ??
      owner.id;
    const nameStr =
      typeof rawDisplayName === 'string'
        ? rawDisplayName
        : owner.name ?? owner.id;
    const isTeam = owner.type === 'team';
    const TeamIcon = owner.icon;

    // Users get an auto theme-adapting color from their name (Avatar's default
    // `colorVariant`); teams keep a neutral gray surface.
    const avatar = (
      <Avatar
        alt={nameStr}
        badge={
          owner.inherited ? (
            <OwnerInheritedBadge size={resolvedSize} />
          ) : undefined
        }
        className={isTeam ? 'tw:bg-utility-gray-200' : undefined}
        contrastBorder={!isTeam}
        initials={
          !isTeam ? getFirstAlphanumeric(nameStr).toUpperCase() : undefined
        }
        placeholderIcon={isTeam ? TeamIcon ?? TeamsIcon : undefined}
        size={resolvedSize}
        {...(variant === 'subtle' &&
          !isTeam && {
            ...getSubtleOwnerAvatarProps(nameStr, avatarSize),
            src: owner.profileUrl,
          })}
      />
    );

    // No `title`: a title matching the display name collides with
    // `getByTitle()` owner-filter selectors (see owner-chip.tsx). Identity is
    // carried by `data-testid` and the avatar's `alt`.
    //
    // The `owner-link` wrapper with the name test id nested inside is the same
    // shape OwnerChip documents for its non-compact branch, so `owner-link` ->
    // name chains resolve for a stacked group exactly as they do for a lone
    // owner. It is also the only way to reach an owner's page from the stack:
    // without the anchor, an entity with two or more owners renders avatars
    // that cannot be clicked at all.
    const nameNode = (
      <span className="tw:block" data-testid={nameStr}>
        {avatar}
      </span>
    );

    // Same source as OwnerChip: `Owner` normalises inputs before rendering and
    // strips any incoming href, so the profile link exists only in the
    // registered resolver -- reading `owner.href` here would never match and
    // every stacked owner would render unclickable.
    const href = interactive ? resolveOwnerHref(owner) : undefined;

    const chip = href ? (
      <AriaLink
        // The link's aria-label overrides the badge's own label, so the
        // inherited state has to be part of it.
        aria-label={
          owner.inherited ? `${nameStr}, ${t('label.inherited')}` : nameStr
        }
        className="tw:block tw:rounded-full tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2"
        data-testid="owner-link"
        href={href}
        key={owner.id}>
        {nameNode}
      </AriaLink>
    ) : (
      <span className="tw:block" data-testid="owner-link" key={owner.id}>
        {nameNode}
      </span>
    );

    // Wrap with the app-registered owner hover card so stacked avatars behave
    // like every other owner chip on hover.
    const render = interactive === true ? getOwnerRenderer() : undefined;

    return render ? render(owner, chip) : chip;
  };

  const overflowStyle = {
    marginLeft: `-${overlapPx}px`,
    zIndex: visibleOwners.length + 1,
  };
  const overflowAvatar = (
    <Avatar
      contrastBorder
      className="tw:bg-secondary tw:text-secondary"
      colorVariant="neutral"
      initials={`+${overflowCount}`}
      size={resolvedSize}
    />
  );

  return (
    <div className={cx('tw:flex tw:items-center', className)}>
      {visibleOwners.map((owner, i) => (
        <span
          // Avatar tints can be translucent; an opaque backing stops the
          // previous avatar from showing through the overlap.
          className="tw:relative tw:block tw:rounded-full tw:bg-surface"
          data-testid="avatar-group-item"
          key={owner.id}
          style={{
            marginLeft: i > 0 ? `-${overlapPx}px` : undefined,
            // Ascending z-index: each avatar overlaps the previous; +N sits on top
            zIndex: i + 1,
          }}>
          {renderSingleAvatar(owner)}
        </span>
      ))}
      {overflowCount > 0 &&
        (interactive === true ? (
          // A hover card, not a Tooltip: the list holds owner links, and a
          // react-aria Link inside a TooltipTrigger takes over the trigger's ref,
          // so the tooltip positioned itself against its own last link.
          <HoverCard
            className="tw:max-h-96 tw:w-72 tw:overflow-y-auto tw:p-0 tw:py-2"
            content={
              <OwnerOverflowPopoverContent
                avatarSize={avatarSize}
                overflowTeamsLabel={overflowTeamsLabel}
                overflowTitleLabel={overflowTitleLabel}
                overflowUsersLabel={overflowUsersLabel}
                ownerDisplayName={ownerDisplayName}
                owners={owners}
                showHeadings={showOverflowHeadings}
              />
            }
            placement="bottom start">
            <AriaButton
              aria-label={`+${overflowCount} more ${
                overflowTitleLabel ?? 'owners'
              }`}
              className="tw:h-max tw:w-max tw:rounded-full tw:bg-transparent tw:p-0 tw:outline-hidden"
              data-testid="avatar-group-overflow"
              style={overflowStyle}>
              {overflowAvatar}
            </AriaButton>
          </HoverCard>
        ) : (
          <span
            className="tw:block tw:rounded-full"
            data-testid="avatar-group-overflow"
            style={overflowStyle}>
            {overflowAvatar}
          </span>
        ))}
    </div>
  );
};
