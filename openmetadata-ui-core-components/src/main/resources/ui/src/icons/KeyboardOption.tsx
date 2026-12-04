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

export const KeyboardOption: FC<Props> = ({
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
      id="keyboard-option_a"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g mask="url(#keyboard-option_a)">
      <path
        d="M4.5 6h4l3.5 8h3.5M12 6h3.5"
        stroke="currentColor"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
KeyboardOption.displayName = 'KeyboardOption';
