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

export const AiConnections: FC<Props> = ({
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
      d="M13.077 2H6.923C4.204 2 2 4.281 2 7.096v5.808C2 15.72 4.204 18 6.923 18h6.154C15.796 18 18 15.719 18 12.904V7.096C18 4.28 15.796 2 13.077 2"
      fill="url(#ai-connections_a)"
    />
    <path
      d="M7.467 14.454a5.06 5.06 0 0 1-2.533-4.388 5.066 5.066 0 1 1 6.35 4.901C10.59 15.15 10 14.55 10 13.833v-.924"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <path
      d="M7.42 10.34c0-.701.569-1.27 1.27-1.27h2.538c.701 0 1.27.569 1.27 1.27a2.54 2.54 0 1 1-5.078 0m1.271-1.269V7.484m2.538 1.587V7.484"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-connections_a"
        x1={2}
        x2={18}
        y1={2}
        y2={2}>
        <stop stopColor="#1570EF" />
        <stop offset={1} stopColor="#2E90FA" />
      </linearGradient>
    </defs>
  </svg>
);
AiConnections.displayName = 'AiConnections';
