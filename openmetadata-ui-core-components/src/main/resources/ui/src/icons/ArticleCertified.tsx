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

export const ArticleCertified: FC<Props> = ({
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
      d="M10 2.5 16.25 5v4.583c0 3.75-2.5 6.417-6.25 7.917-3.75-1.5-6.25-4.167-6.25-7.917V5z"
      stroke="currentColor"
      strokeWidth={1.417}
    />
    <path
      d="m10 6.667 1 2.083 2.333.333-1.667 1.583.417 2.25L10 11.833l-2.083 1.084.417-2.25-1.667-1.583L9 8.751z"
      stroke="currentColor"
      strokeWidth={1.417}
    />
  </svg>
);
ArticleCertified.displayName = 'ArticleCertified';
