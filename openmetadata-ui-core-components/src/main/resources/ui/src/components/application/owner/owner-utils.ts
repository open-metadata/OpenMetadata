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
import { getInitials } from '../../base/avatar/utils';
import type { OwnerEntityReference } from '../../../types';

/**
 * Structural interface satisfied by any object that carries the fields Owner
 * needs. Both OpenMetadata and Collate's generated EntityReference types match
 * this shape, so neither repo needs to import the other's generated types.
 */
export interface OwnerDetails {
  id: string;
  type?: string;
  name?: string;
  displayName?: string;
  href?: string;
  profileUrl?: string;
  inherited?: boolean;
}

export const toOwnerRef = (ref: OwnerDetails): OwnerEntityReference => ({
  id: ref.id,
  name: ref.name,
  displayName: ref.displayName,
  type: (ref.type ?? 'user') as OwnerEntityReference['type'],
  // `href` is intentionally NOT copied from the source ref: on an API
  // EntityReference it is the backend self-link (/api/v1/users/<id>), and Owner
  // renders the owner name as `<a href>`, so copying it makes the name navigate
  // to the API and 401. Consumers that want a clickable owner must supply an
  // in-app route via the app-level `getOwnersWithHref` helper, which sets `href`
  // after this conversion. `profileUrl` (the avatar image) is safe to carry.
  profileUrl: ref.profileUrl,
  inherited: ref.inherited,
});

export const toOwnerRefs = (refs?: OwnerDetails[]): OwnerEntityReference[] =>
  (refs ?? []).map(toOwnerRef);

export type OwnerAvatarVariant = 'default' | 'subtle';

export const getSubtleOwnerAvatarProps = (name: string, size: number) => ({
  initials: getInitials(name.trim().replace(/\s+/gu, ' ')).toUpperCase(),
  className: 'tw:bg-utility-blue-50 tw:text-utility-blue-700',
  style: { width: size, height: size },
});
