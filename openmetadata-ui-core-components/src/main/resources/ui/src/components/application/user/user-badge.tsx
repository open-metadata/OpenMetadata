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
import { cx } from '@/utils/cx';
import { getOwnerRenderer } from '../owner/owner-renderer';
import type { UserAvatarSize, UserVariant } from './user-avatar';
import { UserAvatar } from './user-avatar';

export type UserBadgeSize = 'sm' | 'md' | 'lg';

export interface UserBadgeProps {
  /** Display name shown in the chip; also the source of a person's initials. */
  name: string;
  /** @default 'person' */
  variant?: UserVariant;
  /** `sm` is the 26px chip with a 20px avatar. @default 'sm' */
  size?: UserBadgeSize;
  /** Stable key (e.g. the user's id) that picks the colour; falls back to `name`. */
  colorKey?: string;
  /**
   * The person's login name. With it, hovering the chip opens the app's user card
   * (registered through `setOwnerRenderer`).
   */
  userName?: string;
  /**
   * Set false where the chip sits inside another hover or press target, so it
   * opens nothing of its own. @default true
   */
  interactive?: boolean;
  className?: string;
  'data-testid'?: string;
}

const sizeStyles: Record<
  UserBadgeSize,
  { root: string; avatar: UserAvatarSize }
> = {
  sm: {
    root: 'tw:max-w-50 tw:gap-1.5 tw:py-0.5 tw:pr-2.5 tw:pl-0.75 tw:text-[13px] tw:leading-5',
    avatar: 20,
  },
  md: {
    root: 'tw:max-w-60 tw:gap-2 tw:py-0.5 tw:pr-3 tw:pl-0.75 tw:text-sm',
    avatar: 24,
  },
  lg: {
    root: 'tw:max-w-72 tw:gap-2 tw:py-1 tw:pr-3.5 tw:pl-1 tw:text-md',
    avatar: 32,
  },
};

/** Who did something: a person, an agent or a deactivated account, as avatar and name in a pill. */
export const UserBadge = ({
  name,
  variant = 'person',
  size = 'sm',
  colorKey,
  userName,
  interactive = true,
  className,
  'data-testid': dataTestId,
}: UserBadgeProps) => {
  const isDeactivated = variant === 'deactivated';
  const { root, avatar } = sizeStyles[size] ?? sizeStyles.sm;

  const chip = (
    <span
      className={cx(
        'tw:inline-flex tw:items-center tw:whitespace-nowrap tw:rounded-full tw:border tw:border-secondary tw:font-medium',
        isDeactivated
          ? 'tw:bg-secondary tw:text-tertiary'
          : 'tw:bg-surface tw:text-primary tw:shadow-xs',
        root,
        className
      )}
      data-testid={dataTestId}
      title={name}>
      <UserAvatar
        colorKey={colorKey}
        name={name}
        showTitle={false}
        size={avatar}
        variant={variant}
      />
      <span className="tw:min-w-0 tw:truncate">{name}</span>
    </span>
  );

  // Only an active person has a user card to show; agents and deactivated accounts stay flat.
  const render =
    interactive && userName && variant === 'person'
      ? getOwnerRenderer()
      : undefined;

  return render && userName
    ? render({ id: userName, name: userName, type: 'user' }, chip)
    : chip;
};
