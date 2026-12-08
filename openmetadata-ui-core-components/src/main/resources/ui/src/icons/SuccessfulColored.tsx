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

export const SuccessfulColored: FC<Props> = ({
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
    <path d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16" fill="#ECFDF3" />
    <path
      d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16Z"
      stroke="#ABEFC6"
      strokeWidth={1.3}
    />
    <path
      d="M14.167 9.618V10a4.166 4.166 0 1 1-2.47-3.808m2.47.472-4.166 4.171-1.25-1.25"
      stroke="#067647"
      strokeLinecap="round"
      strokeLinejoin="round"
      strokeWidth={1.3}
    />
  </svg>
);
SuccessfulColored.displayName = 'SuccessfulColored';
