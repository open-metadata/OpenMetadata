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

export const Desktop: FC<Props> = ({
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
      d="M13.2 17.2H6.8m6.4-14.4H6.8c-2.263 0-3.394 0-4.097.704C2 4.207 2 5.338 2 7.6v1.6c0 2.262 0 3.394.703 4.097S4.537 14 6.8 14h6.4c2.263 0 3.394 0 4.097-.703S18 11.463 18 9.2V7.6c0-2.263 0-3.394-.703-4.097S15.463 2.8 13.2 2.8M10 17.2V14"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
Desktop.displayName = 'Desktop';
