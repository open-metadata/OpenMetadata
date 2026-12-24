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
import * as React from 'react';
import type { SVGProps, FC } from 'react';
interface Props extends SVGProps<SVGSVGElement> {
  color?: string;
  size?: number;
}

export const CalloutWarning: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M3.038 18c-.88 0-1.28-.64-.88-1.414L9.28 2.58c.4-.773 1.04-.773 1.441 0l7.123 14.006c.4.774 0 1.414-.88 1.414z"
      fill="#FFCE31"
    />
    <path
      d="m8.837 7.757.747 4.935c.08.48.694.48.774 0l.72-4.935c.133-1.92-2.374-1.92-2.24 0m1.12 8.054a1.12 1.12 0 1 0 0-2.24 1.12 1.12 0 0 0 0 2.24"
      fill="#231F20"
    />
  </svg>
);
CalloutWarning.displayName = 'CalloutWarning';
