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

export const AppModeOmd: FC<Props> = ({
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
    <g transform="translate(3.375 2)scale(.33126)">
      <g clipPath="url(#app-mode-omd_a)">
        <mask
          height={49}
          id="app-mode-omd_b"
          mask-type="luminance"
          maskUnits="userSpaceOnUse"
          width={40}
          x={0}
          y={0}>
          <path d="M40 0H0v48.302h40z" fill="#fff" />
        </mask>
        <g mask="url(#app-mode-omd_b)">
          <path
            d="M0 9.813v28.42c.086 5.57 9.008 10.07 20 10.07s19.913-4.5 20-10.07V9.814c-.086 5.568-9.008 10.069-20 10.069S.087 15.382 0 9.812"
            fill="url(#app-mode-omd_c)"
          />
          <path
            clipRule="evenodd"
            d="M20 20.377c11.046 0 20-4.561 20-10.188S31.046 0 20 0 0 4.562 0 10.189s8.954 10.188 20 10.188m.08-4.972c5.523 0 10-2.28 10-5.094s-4.477-5.094-10-5.094-10 2.28-10 5.094c0 2.813 4.477 5.094 10 5.094"
            fill="#8D6AF1"
            fillRule="evenodd"
          />
          <path
            d="M13.684 34.496v6.55c0 .58-.626.943-1.129.655L7.302 38.7a.76.76 0 0 1-.38-.655V22.757c0-.589.643-.95 1.146-.645l11.589 7.038a.76.76 0 0 0 .776.004l11.915-7.063a.755.755 0 0 1 1.14.65v15.606a.76.76 0 0 1-.404.67l-5.253 2.75a.755.755 0 0 1-1.105-.668v-6.635a.755.755 0 0 0-1.127-.657l-5.174 2.93a.76.76 0 0 1-.758-.008l-4.842-2.881a.755.755 0 0 0-1.14.648"
            fill="#fff"
          />
        </g>
      </g>
      <defs>
        <linearGradient
          gradientUnits="userSpaceOnUse"
          id="app-mode-omd_c"
          x1={20}
          x2={20}
          y1={14.197}
          y2={48.303}>
          <stop stopColor="#35198E" />
          <stop offset={1} stopColor="#8D6AF1" />
        </linearGradient>
        <clipPath id="app-mode-omd_a">
          <path d="M0 0h40v48.302H0z" fill="#fff" />
        </clipPath>
      </defs>
    </g>
  </svg>
);
AppModeOmd.displayName = 'AppModeOmd';
