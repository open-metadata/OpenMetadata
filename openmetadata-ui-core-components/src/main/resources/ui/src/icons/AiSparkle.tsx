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

export const AiSparkle: FC<Props> = ({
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
      d="M17.745 9.728a11 11 0 0 1-1.472-.356c-3.414-1.088-5.344-3.73-5.98-7.13-.06-.323-.55-.323-.61 0-.738 3.952-3.194 6.746-7.43 7.491a.292.292 0 0 0 0 .578c4.197.735 6.696 3.525 7.431 7.445.046.247.322.248.306.243.15 0 .28-.103.305-.243.375-2.022 1.426-4.769 4.308-6.373.92-.511 1.978-.874 3.143-1.077a.3.3 0 0 0 .254-.29.3.3 0 0 0-.255-.288"
      fill="url(#ai-sparkle_a)"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-sparkle_a"
        x1={-2.819}
        x2={12.077}
        y1={6.428}
        y2={16.99}>
        <stop stopColor="#03A0FF" />
        <stop offset={1} stopColor="#C55BED" />
      </linearGradient>
    </defs>
  </svg>
);
AiSparkle.displayName = 'AiSparkle';
