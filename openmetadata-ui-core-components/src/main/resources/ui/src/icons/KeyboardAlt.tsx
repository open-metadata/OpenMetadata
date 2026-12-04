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

export const KeyboardAlt: FC<Props> = ({
  size = 20,
  color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    color={color}
    fill="none"
    height={size}
    strokeLinecap="round"
    strokeLinejoin="round"
    viewBox="0 -1.6 20 20"
    width={size}
    {...props}>
    <path
      d="M17.443 6.181v1.023h-3.576V6.181zm-2.617-1.568H16.1v6.192q0 .37.11.558.112.183.286.252.18.063.388.064.153 0 .269-.022l.179-.034.23 1.053a2.5 2.5 0 0 1-.827.136 2.2 2.2 0 0 1-.937-.179 1.6 1.6 0 0 1-.703-.58q-.27-.39-.269-.984zM12.673 4v8.727h-1.275V4zm-8.836 8.727H2.44L5.58 4h1.521l3.141 8.727H8.844L6.377 5.585h-.068zm.235-3.417h4.534v1.108H4.072z"
      fill="currentColor"
    />
  </svg>
);
KeyboardAlt.displayName = 'KeyboardAlt';
