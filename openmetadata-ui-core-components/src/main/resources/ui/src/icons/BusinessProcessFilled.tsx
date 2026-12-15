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

export const BusinessProcessFilled: FC<Props> = ({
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
    <path
      d="M7.406 5.243V4.162A1.513 1.513 0 0 1 8.92 2.648h2.162a1.513 1.513 0 0 1 1.513 1.514v1.081"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <mask
      height={14}
      id="business-process-filled_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={18}
      x={1}
      y={4}>
      <path d="M1 4h18v14H1z" fill="#fff" />
      <path
        d="M7.622 9.133a1.297 1.297 0 1 1-2.595 0 1.297 1.297 0 0 1 2.595 0m5.232 3.031h1.21c.383 0 .693.31.693.692v1.21c0 .383-.31.693-.692.693h-1.211a.69.69 0 0 1-.692-.692v-1.211c0-.382.31-.692.692-.692"
        stroke="#000"
        strokeWidth={1.3}
      />
      <path
        d="M7.621 9.137h3.308c.639 0 1.25.182 1.702.506.45.325.704.765.704 1.223v1.298"
        stroke="#000"
        strokeWidth={1.3}
      />
    </mask>
    <g mask="url(#business-process-filled_a)">
      <path
        d="M15.405 5.246H4.595A2.595 2.595 0 0 0 2 7.841v6.919a2.595 2.595 0 0 0 2.595 2.594h10.81A2.595 2.595 0 0 0 18 14.76V7.84a2.595 2.595 0 0 0-2.595-2.594"
        fill="currentColor"
        stroke="currentColor"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
BusinessProcessFilled.displayName = 'BusinessProcessFilled';
