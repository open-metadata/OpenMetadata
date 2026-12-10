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

export const SuggestionsActive: FC<Props> = ({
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
      d="M15.225 2H4.775A2.776 2.776 0 0 0 2 4.776v10.449A2.775 2.775 0 0 0 4.776 18h10.449A2.775 2.775 0 0 0 18 15.225V4.775A2.775 2.775 0 0 0 15.225 2"
      fill="url(#suggestions-active_a)"
    />
    <path
      d="M4.776 2h10.449A2.775 2.775 0 0 1 18 4.776v10.449A2.775 2.775 0 0 1 15.225 18H4.775A2.775 2.775 0 0 1 2 15.225V4.775A2.776 2.776 0 0 1 4.776 2Z"
      stroke="#D9C2FF"
      strokeWidth={0.5}
    />
    <path
      clipRule="evenodd"
      d="M4.992 7.267a3 3 0 0 0-.468-.127c-.1-.018-.1-.161 0-.18l.033-.005a2.73 2.73 0 0 0 2.173-2.2c.018-.1.161-.1.18 0l.005.033a2.73 2.73 0 0 0 2.2 2.173c.1.018.1.16 0 .179l-.033.006a2.73 2.73 0 0 0-2.173 2.2c-.018.1-.16.1-.179 0l-.006-.033a2.73 2.73 0 0 0-1.732-2.046m3.339 3.55a4 4 0 0 0-.344-.078h-.005l-.007-.002-.042-.007-.008-.002c-.16-.03-.16-.259 0-.289l.008-.001.042-.008.007-.001.005-.001.047-.009a4 4 0 0 0 .544-.144 4.42 4.42 0 0 0 2.936-3.336l.009-.047v-.005l.002-.006.007-.042.002-.008c.03-.16.259-.16.289 0l.001.007.008.043.001.006.001.005a4 4 0 0 0 .078.344q.034.126.075.248a4.42 4.42 0 0 0 3.336 2.935l.047.009h.005l.006.002.043.008.007.001c.16.03.16.26 0 .29h-.007l-.023.005-.02.003-.006.002h-.005l-.047.01a4 4 0 0 0-.544.143 4.42 4.42 0 0 0-2.945 3.383v.005l-.002.007-.003.014-.005.027-.001.009c-.03.16-.26.16-.29 0v-.008l-.008-.042-.002-.007v-.005l-.01-.047a4 4 0 0 0-.143-.544 4.42 4.42 0 0 0-3.04-2.866m-2.204 3.066a1.725 1.725 0 0 1 1.372 1.39c.012.063.102.063.113 0l.004-.021a1.72 1.72 0 0 1 1.39-1.373c.063-.01.063-.101 0-.113l-.021-.004a1.72 1.72 0 0 1-1.373-1.39c-.01-.062-.101-.062-.113 0l-.003.022a1.72 1.72 0 0 1-1.39 1.372c-.063.011-.063.102 0 .113z"
      fill="#fff"
      fillRule="evenodd"
    />
    <defs>
      <radialGradient
        cx={0}
        cy={0}
        gradientTransform="translate(1.184 10)scale(19.5232)"
        gradientUnits="userSpaceOnUse"
        id="suggestions-active_a"
        r={1}>
        <stop stopColor="#2575FC" />
        <stop offset={1} stopColor="#6008F1" />
      </radialGradient>
    </defs>
  </svg>
);
SuggestionsActive.displayName = 'SuggestionsActive';
