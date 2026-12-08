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

export const AiAutomations: FC<Props> = ({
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
      fill="url(#ai-automations_a)"
    />
    <path
      d="M9.922 8.477v2.156a.09.09 0 0 0 .049.08l1.215.607"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <path
      d="M14.624 9.663q.037.294.037.6a4.739 4.739 0 1 1-4.13-4.7m1.389.897q-.06.016-.12.028l-.018.003h-.002l-.003.001-.017.003h-.003c-.064.013-.064.105 0 .117h.003l.017.003h.003l.002.001a2 2 0 0 1 .237.061 1.77 1.77 0 0 1 1.178 1.339l.003.019v.002l.001.002.003.017v.003c.013.064.105.064.117 0v-.003l.003-.017v-.002l.001-.002.004-.02a2 2 0 0 1 .057-.218 1.77 1.77 0 0 1 1.358-1.18l.002-.001h.002l.017-.004h.003c.064-.012.064-.104 0-.116h-.003l-.009-.003-.008-.001h-.004a2 2 0 0 1-.238-.062 1.77 1.77 0 0 1-1.18-1.357l-.001-.002v-.003l-.002-.006-.002-.01v-.004c-.012-.064-.104-.064-.116 0v.003l-.004.017v.005l-.004.019a2 2 0 0 1-.058.218 1.77 1.77 0 0 1-1.22 1.15"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-automations_a"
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
AiAutomations.displayName = 'AiAutomations';
