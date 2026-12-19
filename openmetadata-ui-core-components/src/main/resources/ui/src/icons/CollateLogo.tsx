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

export const CollateLogo: FC<Props> = ({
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
      d="M13.625 2h-7.25A4.375 4.375 0 0 0 2 6.375v7.25A4.375 4.375 0 0 0 6.375 18h7.25A4.375 4.375 0 0 0 18 13.625v-7.25A4.375 4.375 0 0 0 13.625 2"
      fill="#F0F9FF"
    />
    <path
      clipRule="evenodd"
      d="M5.004 7.781 10.002 5l.843.469-3.987 2.237 3.144 1.752 3.986-2.238L15 7.785l-4.998 2.781-4.998-2.781z"
      fill="#00D2FF"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="m5.003 12.22 1.449-.794.842.469-.44.246 3.144 1.751 3.987-2.237 1.011.565L9.998 15 5 12.22z"
      fill="#016AFB"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="m5.003 10 1.449-.793.842.469-.44.246 3.144 1.752 3.987-2.238 1.011.565-4.998 2.781L5 10.001z"
      fill="#03A0FF"
      fillRule="evenodd"
    />
  </svg>
);
CollateLogo.displayName = 'CollateLogo';
