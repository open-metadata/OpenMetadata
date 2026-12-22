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

export const AiAnalyticsColored: FC<Props> = ({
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
      fill="url(#ai-analytics-colored_a)"
    />
    <path
      d="M9.74 5.617H7.55c-.875 0-1.313 0-1.647.17-.295.15-.534.39-.684.684-.17.334-.17.772-.17 1.648v4.378c0 .875 0 1.313.17 1.648.15.294.39.533.684.683.334.17.772.17 1.647.17h4.378c.876 0 1.314 0 1.648-.17.294-.15.534-.39.683-.683.17-.335.17-.773.17-1.648v-2.19m-2.605.522v2.085m-4.17-3.127v3.127M9.74 7.702v5.212"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <path
      d="M11.49 6.744a2 2 0 0 1-.142.034l-.023.004h-.005l-.02.005h-.004c-.077.015-.077.124 0 .139h.003l.02.004h.004l.002.001a2 2 0 0 1 .284.073 2.12 2.12 0 0 1 1.407 1.6l.004.022v.003l.001.003.004.02v.004c.015.076.125.076.14 0v-.004l.004-.02v-.006l.005-.022a2 2 0 0 1 .069-.261 2.12 2.12 0 0 1 1.622-1.412h.005l.02-.004.004-.001c.077-.015.077-.124 0-.139h-.004l-.01-.002-.01-.002h-.003l-.002-.001-.023-.004a2 2 0 0 1-.26-.07 2.12 2.12 0 0 1-1.408-1.599l-.004-.022v-.002l-.001-.003-.002-.007-.002-.013v-.005c-.015-.076-.125-.076-.14 0v.004l-.004.02v.006l-.005.022a2 2 0 0 1-.069.261 2.12 2.12 0 0 1-1.457 1.374Z"
      stroke="#fff"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-analytics-colored_a"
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
AiAnalyticsColored.displayName = 'AiAnalyticsColored';
