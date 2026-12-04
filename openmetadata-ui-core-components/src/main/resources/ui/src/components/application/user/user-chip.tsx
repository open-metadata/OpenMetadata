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

export type UserChipVariant = 'person' | 'agent';

export interface UserChipProps {
  /** Display name shown in the chip; also the source of a person's initials. */
  name: string;
  /** A person shows initials; an agent shows the agent icon. @default 'person' */
  variant?: UserChipVariant;
  /** Stable key (e.g. the user's id) that picks the colour; falls back to `name`. */
  colorKey?: string;
  className?: string;
  'data-testid'?: string;
}

// Eight colours shared by people and agents, each a 100 background with 700 text.
const USER_COLORS = [
  'tw:bg-utility-orange-100 tw:text-utility-orange-700',
  'tw:bg-utility-pink-100 tw:text-utility-pink-700',
  'tw:bg-utility-indigo-100 tw:text-utility-indigo-700',
  'tw:bg-utility-blue-100 tw:text-utility-blue-700',
  'tw:bg-utility-blue-light-100 tw:text-utility-blue-light-700',
  'tw:bg-utility-teal-100 tw:text-utility-teal-700',
  'tw:bg-utility-success-100 tw:text-utility-success-700',
  'tw:bg-utility-moss-100 tw:text-utility-moss-700',
];

/** At most two capitals: the first letters of the first and last word ("Pere Miquel Brull" → "PB"). */
export const getUserInitials = (name: string): string => {
  const words = name.trim().split(/\s+/).filter(Boolean);
  const first = words[0]?.charAt(0) ?? '';
  const last = words.length > 1 ? words[words.length - 1].charAt(0) : '';

  return (first + last).toUpperCase();
};

/** The colour classes for a key, so the same user keeps one colour everywhere. */
export const getUserColorClasses = (key: string): string => {
  let hash = 0;
  for (let i = 0; i < key.length; i++) {
    hash = (hash * 31 + key.charCodeAt(i)) | 0;
  }

  return USER_COLORS[Math.abs(hash) % USER_COLORS.length];
};

/** Who did something: a person's initials, or the agent icon, beside their name. */
export const UserChip = ({
  name,
  variant = 'person',
  colorKey,
  className,
  'data-testid': dataTestId,
}: UserChipProps) => {
  const isAgent = variant === 'agent';

  return (
    <span
      className={cx(
        'tw:inline-flex tw:max-w-50 tw:items-center tw:gap-1.5 tw:whitespace-nowrap tw:rounded-full tw:border tw:border-secondary tw:bg-surface tw:py-0.5 tw:pr-2.5 tw:pl-0.75 tw:text-[13px] tw:leading-5 tw:font-medium tw:text-primary tw:shadow-xs',
        className
      )}
      data-testid={dataTestId}
      title={name}>
      <span
        aria-hidden="true"
        className={cx(
          'tw:flex tw:size-5 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:text-[9px] tw:leading-none tw:font-semibold',
          getUserColorClasses(colorKey || name)
        )}>
        {isAgent ? <AiAgent size={14} /> : getUserInitials(name)}
      </span>
      <span className="tw:min-w-0 tw:truncate">{name}</span>
    </span>
  );
};
