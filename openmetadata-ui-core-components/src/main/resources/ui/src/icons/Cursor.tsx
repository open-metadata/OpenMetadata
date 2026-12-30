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

export const Cursor: FC<Props> = ({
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
    <g clipPath="url(#cursor_a)">
      <path
        d="m10 10 7.925 4.575a.56.56 0 0 1-.207.207l-7.406 4.276a.62.62 0 0 1-.622 0l-7.407-4.276a.56.56 0 0 1-.207-.207z"
        fill="#72716D"
      />
      <path
        d="M10 .86V10l-7.924 4.576A.6.6 0 0 1 2 14.293V5.708c0-.202.108-.388.282-.49L9.69.944A.6.6 0 0 1 10 .86"
        fill="#55544F"
      />
      <path
        d="M17.924 5.426a.56.56 0 0 0-.207-.207L10.311.943A.6.6 0 0 0 10 .859v9.142l7.924 4.575a.56.56 0 0 0 .076-.283V5.708a.56.56 0 0 0-.076-.282"
        fill="#43413C"
      />
      <path
        d="M17.37 5.746a.26.26 0 0 1 0 .266L10.178 18.47c-.048.085-.176.05-.176-.047v-8.21a.4.4 0 0 0-.05-.183z"
        fill="#D6D5D2"
      />
      <path
        d="m17.369 5.746-7.42 4.283a.4.4 0 0 0-.133-.134L2.706 5.79c-.084-.048-.05-.177.047-.177H17.14c.102 0 .185.055.23.133"
        fill="#fff"
      />
    </g>
    <defs>
      <clipPath id="cursor_a">
        <path d="M2 .86h16v18.282H2z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
Cursor.displayName = 'Cursor';
