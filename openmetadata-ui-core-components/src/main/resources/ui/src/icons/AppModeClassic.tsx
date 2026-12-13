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

export const AppModeClassic: FC<Props> = ({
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
    <g clipPath="url(#app-mode-classic_a)">
      <mask
        height={20}
        id="app-mode-classic_b"
        mask-type="luminance"
        maskUnits="userSpaceOnUse"
        width={20}
        x={0}
        y={0}>
        <path d="M20 0H0v20h20z" fill="#fff" />
      </mask>
      <g clipRule="evenodd" fillRule="evenodd" mask="url(#app-mode-classic_b)">
        <path
          d="M2 6.45 10 2l1.348.75-6.382 3.576L10 9.126l6.382-3.576 1.618.9-8 4.451z"
          fill="#00D2FF"
        />
        <path
          d="m2 13.55 2.32-1.269 1.348.75-.702.394 5.034 2.8 6.382-3.576 1.618.9L10 18z"
          fill="#016AFB"
        />
        <path
          d="M2 9.998 4.32 8.73l1.348.75-.702.393 5.034 2.8 6.382-3.575 1.618.9-8 4.45z"
          fill="#03A0FF"
        />
      </g>
    </g>
    <defs>
      <clipPath id="app-mode-classic_a">
        <path d="M0 0h20v20H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
AppModeClassic.displayName = 'AppModeClassic';
