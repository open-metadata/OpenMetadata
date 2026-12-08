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

export const ContractFailed: FC<Props> = ({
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
      d="M10 4.277a5.723 5.723 0 1 1 .001 11.447 5.723 5.723 0 0 1 0-11.447Z"
      opacity={0.3}
      stroke="#D92D20"
      strokeWidth={1.3}
    />
    <path
      d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16Z"
      opacity={0.1}
      stroke="#D92D20"
      strokeWidth={1.3}
    />
    <mask
      height={10}
      id="contract-failed_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={10}
      x={5}
      y={5}>
      <path d="M14.553 5.445H5.447v9.106h9.106z" fill="#fff" />
    </mask>
    <g mask="url(#contract-failed_a)">
      <path
        d="m11.14 8.859-2.277 2.277m0-2.277 2.276 2.277m2.656-1.139a3.794 3.794 0 1 1-7.588 0 3.794 3.794 0 0 1 7.588 0"
        stroke="#D92D20"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
ContractFailed.displayName = 'ContractFailed';
