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

export const StopCircleColored: FC<Props> = ({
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
    <g clipPath="url(#stop-circle-colored_a)">
      <mask
        height={20}
        id="stop-circle-colored_b"
        mask-type="luminance"
        maskUnits="userSpaceOnUse"
        width={20}
        x={0}
        y={0}>
        <path d="M20 0H0v20h20z" fill="#fff" />
      </mask>
      <g
        mask="url(#stop-circle-colored_b)"
        stroke="#B42318"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={1.3}>
        <path d="M10 18a8 8 0 1 0 0-16 8 8 0 0 0 0 16" />
        <path d="M12.4 7.602H7.6v4.8h4.8z" />
      </g>
    </g>
    <defs>
      <clipPath id="stop-circle-colored_a">
        <path d="M0 0h20v20H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
StopCircleColored.displayName = 'StopCircleColored';
