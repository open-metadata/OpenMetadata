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
import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import { FC, SVGProps } from 'react';

type KeyIcon = FC<SVGProps<SVGSVGElement> & { size?: number }>;

export interface GlobalSearchKeyHintProps {
  label?: string;
  keys: KeyIcon[];
}

/** A label followed by the keys that trigger it, drawn as key icons. */
const GlobalSearchKeyHint = ({ label, keys }: GlobalSearchKeyHintProps) => (
  <Box align="center" gap={2}>
    {label ? (
      <Typography color="secondary" size="text-xs" weight="medium">
        {label}
      </Typography>
    ) : null}
    <kbd
      aria-hidden
      className="tw:flex tw:items-center tw:gap-1"
      data-testid="global-search-key-hint">
      {keys.map((Key) => (
        <Badge color="gray" key={Key.displayName} size="sm" type="modern">
          {/* Word keys (esc, tab, Ctrl) are wider than 20×20; dropping width keeps their aspect ratio. */}
          <Key className="tw:text-fg-tertiary" height={18} width={undefined} />
        </Badge>
      ))}
    </kbd>
  </Box>
);

export default GlobalSearchKeyHint;
