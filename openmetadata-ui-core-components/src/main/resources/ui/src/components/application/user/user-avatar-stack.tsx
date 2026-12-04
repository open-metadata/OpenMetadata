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
import type { UserVariant } from './user-avatar';
import { UserAvatar } from './user-avatar';

export interface UserAvatarStackUser {
  name: string;
  /** @default 'person' */
  variant?: UserVariant;
}

export interface UserAvatarStackProps {
  users: UserAvatarStackUser[];
  /** Avatars shown before the rest collapse into a count. @default 3 */
  maxVisible?: number;
  className?: string;
  'data-testid'?: string;
}

// Agents lead and deactivated accounts trail; people keep their given order between them.
const VARIANT_ORDER: Record<UserVariant, number> = {
  agent: 0,
  person: 1,
  deactivated: 2,
};

// Each mark sits 2px over the previous one, separated by a 2px ring in the surface colour.
const STACKED =
  'tw:outline-2 tw:outline-solid tw:outline-[var(--tw-background-color-surface)]';

/** Several users as overlapping 24px avatars: the first few, then a count of the rest. */
export const UserAvatarStack = ({
  users,
  maxVisible = 3,
  className,
  'data-testid': dataTestId,
}: UserAvatarStackProps) => {
  const ordered = [...users].sort(
    (a, b) =>
      VARIANT_ORDER[a.variant ?? 'person'] -
      VARIANT_ORDER[b.variant ?? 'person']
  );
  const visible = ordered.slice(0, maxVisible);
  const hiddenCount = ordered.length - visible.length;

  return (
    <span
      className={cx('tw:inline-flex tw:items-center tw:p-0.5', className)}
      data-testid={dataTestId}>
      {visible.map((user, index) => (
        <UserAvatar
          className={cx(STACKED, index > 0 && 'tw:-ml-0.5')}
          key={`${user.name}-${index}`}
          name={user.name}
          size={24}
          variant={user.variant}
        />
      ))}
      {hiddenCount > 0 && (
        <span
          className={cx(
            STACKED,
            'tw:-ml-0.5 tw:flex tw:h-6 tw:min-w-6 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:bg-utility-gray-100 tw:px-1.25 tw:text-[10px] tw:leading-none tw:font-semibold tw:text-utility-gray-700'
          )}
          data-testid="user-avatar-stack-count">
          +{hiddenCount}
        </span>
      )}
    </span>
  );
};
