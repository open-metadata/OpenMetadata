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
import { AiAgent } from '@/icons/AiAgent';
import { cx } from '@/utils/cx';
import {
  getUserAvatarInitial,
  getUserAvatarStyle,
  USER_AVATAR_CLASSES,
} from '../owner/owner-utils';

// Deactivated accounts are always grey, so they never share a colour with an active user.
const DEACTIVATED_USER_COLOR =
  'tw:bg-utility-gray-100 tw:text-utility-gray-600 tw:dark:border tw:dark:border-secondary';

export type UserVariant = 'person' | 'agent' | 'deactivated';
export type UserAvatarSize = 20 | 24 | 32;

export interface UserAvatarProps {
  /** Display name; the source of the initial, the colour and the hover title. */
  name: string;
  /** A person or deactivated account shows an initial; an agent shows the agent icon. @default 'person' */
  variant?: UserVariant;
  /** @default 20 */
  size?: UserAvatarSize;
  /** Show the name on hover. Off inside a badge, which already shows the name. @default true */
  showTitle?: boolean;
  className?: string;
  'data-testid'?: string;
}

const sizeStyles: Record<UserAvatarSize, { root: string; icon: number }> = {
  20: { root: 'tw:size-5 tw:text-[9px]', icon: 14 },
  24: { root: 'tw:size-6 tw:text-[10px]', icon: 16 },
  32: { root: 'tw:size-8 tw:text-xs', icon: 20 },
};

/**
 * A user's avatar alone: an initial, or the agent icon. A person gets the same
 * colour and initial as in an OwnerChip, so they look the same everywhere.
 */
export const UserAvatar = ({
  name,
  variant = 'person',
  size = 20,
  showTitle = true,
  className,
  'data-testid': dataTestId,
}: UserAvatarProps) => {
  const { root, icon } = sizeStyles[size];
  const isDeactivated = variant === 'deactivated';

  return (
    <span
      aria-hidden={showTitle ? undefined : true}
      aria-label={showTitle ? name : undefined}
      className={cx(
        'tw:flex tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:leading-none tw:font-semibold',
        root,
        isDeactivated ? DEACTIVATED_USER_COLOR : USER_AVATAR_CLASSES,
        className
      )}
      data-testid={dataTestId}
      role={showTitle ? 'img' : undefined}
      style={isDeactivated ? undefined : getUserAvatarStyle(name)}
      title={showTitle ? name : undefined}>
      {variant === 'agent' ? (
        <AiAgent aria-hidden size={icon} />
      ) : (
        getUserAvatarInitial(name)
      )}
    </span>
  );
};
