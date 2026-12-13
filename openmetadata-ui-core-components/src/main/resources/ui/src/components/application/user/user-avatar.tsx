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

// The design system's eight user colours: a 100 background with 700 text, and in dark mode a 950
// background with 300 text and an 800 edge. Named palette steps carry the exact design values, so
// each colour sets its dark pair explicitly rather than relying on a utility token.
const USER_COLORS = [
  'tw:bg-orange-100 tw:text-orange-700 tw:dark:border tw:dark:border-orange-800 tw:dark:bg-orange-950 tw:dark:text-orange-300',
  'tw:bg-pink-100 tw:text-pink-700 tw:dark:border tw:dark:border-pink-800 tw:dark:bg-pink-950 tw:dark:text-pink-300',
  'tw:bg-indigo-100 tw:text-indigo-700 tw:dark:border tw:dark:border-indigo-800 tw:dark:bg-indigo-950 tw:dark:text-indigo-300',
  'tw:bg-blue-100 tw:text-blue-700 tw:dark:border tw:dark:border-blue-800 tw:dark:bg-blue-950 tw:dark:text-blue-300',
  'tw:bg-blue-light-100 tw:text-blue-light-700 tw:dark:border tw:dark:border-blue-light-800 tw:dark:bg-blue-light-950 tw:dark:text-blue-light-300',
  'tw:bg-teal-100 tw:text-teal-700 tw:dark:border tw:dark:border-teal-800 tw:dark:bg-teal-950 tw:dark:text-teal-300',
  'tw:bg-success-100 tw:text-success-700 tw:dark:border tw:dark:border-success-800 tw:dark:bg-success-950 tw:dark:text-success-300',
  'tw:bg-moss-100 tw:text-moss-700 tw:dark:border tw:dark:border-moss-800 tw:dark:bg-moss-950 tw:dark:text-moss-300',
];

// Deactivated accounts are always grey, so they never share a colour with an active user.
const DEACTIVATED_USER_COLOR =
  'tw:bg-utility-gray-100 tw:text-utility-gray-600 tw:dark:border tw:dark:border-secondary';

/** At most two capitals: the first letters of the first and last word ("Pere Miquel Brull" → "PB"). */
export const getUserInitials = (name: string): string => {
  const words = name.trim().split(/\s+/).filter(Boolean);
  const first = words[0]?.charAt(0) ?? '';
  const last = words.length > 1 ? words[words.length - 1].charAt(0) : '';

  return (first + last).toUpperCase();
};

/** The colour for a name, so the same user keeps one colour wherever this avatar is used. */
export const getUserColorClasses = (name: string): string => {
  let hash = 0;
  for (let i = 0; i < name.length; i++) {
    hash = (hash * 31 + name.charCodeAt(i)) | 0;
  }

  return USER_COLORS[Math.abs(hash) % USER_COLORS.length];
};

export type UserVariant = 'person' | 'agent' | 'deactivated';
export type UserAvatarSize = 20 | 24 | 32;

export interface UserAvatarProps {
  /** Display name; the source of the initials, the colour and the hover title. */
  name: string;
  /** A person or deactivated account shows initials; an agent shows the agent icon. @default 'person' */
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

/** A user's avatar alone: initials, or the agent icon, in the user's colour. */
export const UserAvatar = ({
  name,
  variant = 'person',
  size = 20,
  showTitle = true,
  className,
  'data-testid': dataTestId,
}: UserAvatarProps) => {
  const { root, icon } = sizeStyles[size];

  return (
    <span
      aria-hidden={showTitle ? undefined : true}
      aria-label={showTitle ? name : undefined}
      className={cx(
        'tw:flex tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:leading-none tw:font-semibold',
        root,
        variant === 'deactivated'
          ? DEACTIVATED_USER_COLOR
          : getUserColorClasses(name),
        className
      )}
      data-testid={dataTestId}
      role={showTitle ? 'img' : undefined}
      title={showTitle ? name : undefined}>
      {variant === 'agent' ? (
        <AiAgent aria-hidden size={icon} />
      ) : (
        getUserInitials(name)
      )}
    </span>
  );
};
