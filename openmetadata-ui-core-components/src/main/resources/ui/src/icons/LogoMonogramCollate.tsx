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

export const LogoMonogramCollate: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    viewBox="0 0 40 40"
    width={size}
    {...props}>
    <g clipPath="url(#logo-monogram-collate_a)">
      <mask
        height={40}
        id="logo-monogram-collate_b"
        mask-type="luminance"
        maskUnits="userSpaceOnUse"
        width={40}
        x={0}
        y={0}>
        <path d="M40 0H0v40h40z" fill="#fff" />
      </mask>
      <g
        clipRule="evenodd"
        fillRule="evenodd"
        mask="url(#logo-monogram-collate_b)">
        <path
          d="M0 11.127 20 0l3.37 1.874-15.955 8.941L20 17.817l15.955-8.94 4.046 2.25-20 11.126z"
          fill="#00D2FF"
        />
        <path
          d="m0 28.873 5.8-3.17 3.37 1.875-1.755.984 12.585 7 15.955-8.94 4.046 2.251L20 40z"
          fill="#016AFB"
        />
        <path
          d="m0 20.001 5.8-3.169 3.37 1.874-1.755.984 12.585 7 15.955-8.94 4.046 2.251-20 11.127z"
          fill="#03A0FF"
        />
      </g>
    </g>
    <defs>
      <clipPath id="logo-monogram-collate_a">
        <path d="M0 0h40v40H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
LogoMonogramCollate.displayName = 'LogoMonogramCollate';
