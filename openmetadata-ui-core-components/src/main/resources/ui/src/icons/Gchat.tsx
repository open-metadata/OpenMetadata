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

export const Gchat: FC<Props> = ({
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
    <mask
      height={16}
      id="gchat_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M17.67 2H2.33v16h15.34z" fill="#fff" />
    </mask>
    <g mask="url(#gchat_a)">
      <path
        d="M5.812 10.63v-5.2H3.54c-.67 0-1.21.544-1.21 1.212v10.75c0 .54.653.809 1.034.428l2.499-2.5h7.117c.668 0 1.21-.54 1.21-1.209V11.84H7.023a1.21 1.21 0 0 1-1.212-1.21"
        fill="#00AC47"
      />
      <path
        d="M16.46 2H7.025c-.669 0-1.21.54-1.21 1.21v2.22h7.165c.669 0 1.21.541 1.21 1.21v5.197h2.272a1.21 1.21 0 0 0 1.21-1.21V3.21c0-.67-.541-1.21-1.21-1.21"
        fill="#5BB974"
      />
      <path
        d="M12.98 5.43H5.813v5.197c0 .668.54 1.21 1.21 1.21h7.164V6.641A1.207 1.207 0 0 0 12.98 5.43"
        fill="#00832D"
      />
    </g>
  </svg>
);
Gchat.displayName = 'Gchat';
