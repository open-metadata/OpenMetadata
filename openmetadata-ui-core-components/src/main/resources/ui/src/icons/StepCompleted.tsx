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

export const StepCompleted: FC<Props> = ({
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
      d="M2 10a8 8 0 1 1 16 0 8 8 0 0 1-16 0"
      fill="url(#step-completed_a)"
      fillOpacity={0.8}
    />
    <path
      d="m13.816 7.594-4.812 4.812-2.188-2.187"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
      strokeWidth={1.25}
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="step-completed_a"
        x1={2}
        x2={18}
        y1={18}
        y2={2}>
        <stop stopColor="#0017E4" />
        <stop offset={1} stopColor="#3793FF" />
      </linearGradient>
    </defs>
  </svg>
);
StepCompleted.displayName = 'StepCompleted';
