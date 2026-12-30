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

export const Mobile: FC<Props> = ({
  size = 20,
  color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    color={color}
    fill="none"
    height={size}
    strokeLinecap="round"
    strokeLinejoin="round"
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M11.05 3h-2.1c-1.65 0-2.476 0-2.988.513-.513.512-.513 1.337-.513 2.987v7c0 1.65 0 2.475.513 2.988C6.474 17 7.299 17 8.949 17h2.1c1.65 0 2.475 0 2.988-.512.512-.513.512-1.338.512-2.988v-7c0-1.65 0-2.475-.512-2.987C13.524 3 12.699 3 11.049 3"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M10.089 14.902H10m.175 0a.175.175 0 1 1-.35 0 .175.175 0 0 1 .35 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
Mobile.displayName = 'Mobile';
