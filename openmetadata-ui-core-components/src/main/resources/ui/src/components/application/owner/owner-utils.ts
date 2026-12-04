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
import type { CSSProperties } from 'react';
import type { OwnerEntityReference } from '../../../types';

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
export const USER_AVATAR_CLASSES = [
  'tw:bg-[hsl(var(--avatar-hue)_100%_92%)]',
  'tw:text-[hsl(var(--avatar-hue)_70%_40%)]',
  'tw:dark:bg-[hsl(var(--avatar-hue)_40%_22%)]',
  'tw:dark:text-[hsl(var(--avatar-hue)_85%_78%)]',
  'tw:dark:border-[hsl(var(--avatar-hue)_45%_38%)]',
].join(' ');

/**
 * A person's avatar hue. Inline colours cannot follow the theme, so the hue
 * travels as a CSS variable and USER_AVATAR_CLASSES pick the lightness per theme.
 */
export const getUserAvatarStyle = (name: string): CSSProperties =>
  ({ '--avatar-hue': nameToHue(name) } as CSSProperties);

/** The single capital a person's avatar shows. */
export const getUserAvatarInitial = (name: string): string =>
  name.slice(0, 1).toUpperCase();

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
