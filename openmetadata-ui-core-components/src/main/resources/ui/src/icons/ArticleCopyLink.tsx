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

export const ArticleCopyLink: FC<Props> = ({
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
      d="M8.333 11.667a3.333 3.333 0 0 0 4.75 0l2.5-2.5a3.333 3.333 0 0 0-4.75-4.75L10 5.25m1.667 3.083a3.333 3.333 0 0 0-4.75 0l-2.5 2.5a3.333 3.333 0 0 0 4.75 4.75L10 14.75"
      stroke="currentColor"
      strokeWidth={1.417}
    />
  </svg>
);
ArticleCopyLink.displayName = 'ArticleCopyLink';
