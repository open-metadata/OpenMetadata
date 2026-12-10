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

export const AskCollate: FC<Props> = ({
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
      d="M13.077 1.934H6.923A4.923 4.923 0 0 0 2 6.857v5.612a4.923 4.923 0 0 0 4.923 4.923h6.154A4.923 4.923 0 0 0 18 12.47V6.857a4.923 4.923 0 0 0-4.923-4.923"
      fill="url(#ask-collate_a)"
    />
    <path
      d="M12.514 11.422h1.676c-1.26 3.045-5.268 3.625-7.503 1.512l-2.354.711c-.099.022-.186-.087-.12-.175l1.445-2.026c-1.37-3.1 1.183-6.516 4.622-6.297 1.642.11 3.417 1.27 3.91 2.847h-1.556c-1.073-1.675-3.45-2.08-4.917-.624-2.815 2.804 1.16 7.874 4.71 4.26.076-.065.076-.208.087-.208"
      fill="#fff"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ask-collate_a"
        x1={1.668}
        x2={17.545}
        y1={18.106}
        y2={2.02}>
        <stop stopColor="#03A0FF" />
        <stop offset={1} stopColor="#016AFB" />
      </linearGradient>
    </defs>
  </svg>
);
AskCollate.displayName = 'AskCollate';
