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

export const AiSuggestionCollate: FC<Props> = ({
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
      clipRule="evenodd"
      d="M8.063 2.751 8.466 2l.404.751a.76.76 0 0 0 .318.315l.76.398-.76.399a.76.76 0 0 0-.318.314l-.404.752-.403-.752a.76.76 0 0 0-.318-.314l-.76-.399.76-.398a.76.76 0 0 0 .318-.315M3.304 17.847l2.91-1.094-1.802-1.781zM14.141 5l-9.293 9.183 2.167 2.14 9.293-9.183zm.543-.536.812-.803a1.16 1.16 0 0 1 1.627 0l.54.533a1.13 1.13 0 0 1 0 1.607l-.813.803zm.876 8.714.735 1.37a.76.76 0 0 0 .318.315l1.387.726-1.387.727a.76.76 0 0 0-.318.315L15.559 18l-.735-1.37a.76.76 0 0 0-.318-.315l-1.387-.727 1.387-.726a.76.76 0 0 0 .318-.315zM3.33 7.357l.535-1 .536 1a.76.76 0 0 0 .319.314l1.01.53-1.01.529a.76.76 0 0 0-.319.315l-.536.999-.536-1a.76.76 0 0 0-.318-.314L2 8.2l1.011-.53a.76.76 0 0 0 .318-.314"
      fill="url(#ai-suggestion-collate_a)"
      fillRule="evenodd"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="ai-suggestion-collate_a"
        x1={18}
        x2={2}
        y1={2}
        y2={18}>
        <stop stopColor="#43CBFF" />
        <stop offset={1} stopColor="#9708CC" />
      </linearGradient>
    </defs>
  </svg>
);
AiSuggestionCollate.displayName = 'AiSuggestionCollate';
