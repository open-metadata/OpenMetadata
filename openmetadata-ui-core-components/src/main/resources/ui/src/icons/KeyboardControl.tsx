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

export const KeyboardControl: FC<Props> = ({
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
    <mask
      height={16}
      id="keyboard-control_a"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g mask="url(#keyboard-control_a)">
      <path
        d="M8 7.2c-.333-.567-.76-.956-1.227-1.117s-.952-.087-1.394.214c-.441.3-.819.813-1.084 1.472-.266.66-.408 1.436-.408 2.231s.142 1.571.408 2.23c.265.66.643 1.173 1.084 1.473s.927.375 1.394.214c.466-.16.894-.55 1.228-1.117m2.4-6V13c0 .7.4 1 1 1m-2-5h1.9m1.7 5V9m0 2c0-1.3.7-2 2-2m1.8-3v8"
        stroke="currentColor"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
KeyboardControl.displayName = 'KeyboardControl';
