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

export const ContractRunning: FC<Props> = ({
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
      d="M9.999 4.277a5.724 5.724 0 1 1 0 11.448 5.724 5.724 0 0 1 0-11.448Z"
      opacity={0.3}
      stroke="#175CD3"
      strokeWidth={1.3}
    />
    <path
      d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16Z"
      opacity={0.1}
      stroke="#175CD3"
      strokeWidth={1.3}
    />
    <mask
      height={10}
      id="contract-running_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={10}
      x={5}
      y={5}>
      <path d="M14.555 5.445H5.45v9.106h9.106z" fill="#fff" />
    </mask>
    <g mask="url(#contract-running_a)">
      <path
        d="M10.002 6.3v.95m0 5.027v1.517M7.631 10H6.303m7.209 0h-.57m-.49 2.45-.268-.268m.347-4.68-.537.537m-4.678 4.647 1.073-1.073m-.994-4.19.805.805"
        stroke="#175CD3"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
ContractRunning.displayName = 'ContractRunning';
