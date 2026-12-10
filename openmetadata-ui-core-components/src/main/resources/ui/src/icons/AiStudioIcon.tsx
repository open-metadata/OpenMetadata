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

export const AiStudioIcon: FC<Props> = ({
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
      fill="url(#ai-studio-icon_a)"
    />
    <path
      d="M15 9.25v3.867c0 .753-.61 1.364-1.364 1.364H8.89m-2.014 0h.347M5 10.746V6.88c0-.753.61-1.363 1.364-1.363h4.192m1.944 0h-.278M8.38 9.777a2 2 0 0 1-.167.038H8.21l-.003.001-.02.004h-.004c-.077.015-.077.126 0 .14l.004.001.02.004h.006l.023.005a2 2 0 0 1 .263.07 2.14 2.14 0 0 1 1.426 1.638v.005l.004.02.001.004c.015.078.125.078.14 0v-.003l.004-.02.001-.004v-.002l.005-.023a2 2 0 0 1 .07-.264 2.14 2.14 0 0 1 1.614-1.42l.023-.005h.003l.003-.001.02-.004h.004c.077-.015.077-.126 0-.14l-.004-.001-.01-.002-.01-.002h-.006a2 2 0 0 1-.286-.075 2.14 2.14 0 0 1-1.426-1.638v-.005l-.002-.007-.002-.013v-.004c-.016-.078-.126-.078-.141 0v.003q-.004.014-.004.021v.003l-.001.002a2 2 0 0 1-.038.167l-.036.12a2.14 2.14 0 0 1-1.472 1.387"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-studio-icon_a"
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
AiStudioIcon.displayName = 'AiStudioIcon';
