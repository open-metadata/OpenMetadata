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

export const ArticleFilters: FC<Props> = ({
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
      d="M3.333 5.833h7.5m5 0h.833M3.333 14.167h.833m5.001 0h7.5m-3.334-6.25a2.083 2.083 0 1 0 0-4.167 2.083 2.083 0 0 0 0 4.167M6.667 16.25a2.083 2.083 0 1 0 0-4.167 2.083 2.083 0 0 0 0 4.167"
      stroke="currentColor"
      strokeWidth={1.417}
    />
  </svg>
);
ArticleFilters.displayName = 'ArticleFilters';
