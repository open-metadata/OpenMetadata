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

export const CollateAi: FC<Props> = ({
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
      d="M16.498 8.839a10 10 0 0 1-1.303-.315c-3.021-.963-4.73-3.3-5.291-6.31-.053-.285-.488-.285-.54 0-.654 3.497-2.827 5.97-6.576 6.63a.258.258 0 0 0 0 .51c3.714.651 5.926 3.12 6.576 6.59.041.218.285.219.271.214a.27.27 0 0 0 .27-.215c.332-1.79 1.262-4.22 3.812-5.64.815-.452 1.75-.773 2.781-.952a.264.264 0 0 0 .225-.257.264.264 0 0 0-.225-.255"
      fill="#03A0FF"
    />
    <path
      d="M5.658 7.828c-.88.51-1.856.835-2.87 1.014a.258.258 0 0 0 0 .511c3.714.65 5.926 3.12 6.576 6.589.041.218.285.22.271.214a.27.27 0 0 0 .27-.215c.184-.99.551-2.177 1.275-3.28-.982-2.588-2.858-4.2-5.522-4.833"
      fill="#016AFB"
    />
    <path
      clipRule="evenodd"
      d="M17.435 15.039c-1.495 0-2.703-1.332-2.703-2.96 0 1.628-1.216 2.96-2.703 2.96 1.487 0 2.703 1.322 2.703 2.96 0-1.638 1.208-2.96 2.703-2.96"
      fill="url(#collate-ai_a)"
      fillRule="evenodd"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="collate-ai_a"
        x1={14.732}
        x2={14.732}
        y1={12.078}
        y2={17.999}>
        <stop stopColor="#27A2DB" />
        <stop offset={1} stopColor="#0F74FF" />
      </linearGradient>
    </defs>
  </svg>
);
CollateAi.displayName = 'CollateAi';
