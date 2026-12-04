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
    viewBox="0 1.71 20 20"
    width={size}
    {...props}>
    <path
      d="M5.619 16.145q-.622 0-1.125-.23a1.9 1.9 0 0 1-.797-.678q-.29-.443-.29-1.086 0-.555.213-.912.213-.359.575-.567.363-.209.81-.316.447-.105.912-.161l.955-.111q.366-.046.532-.15.166-.1.166-.332v-.03q0-.558-.315-.865-.31-.306-.929-.306-.644 0-1.014.285-.366.281-.507.627l-1.198-.273q.213-.597.623-.963.413-.37.95-.537a3.7 3.7 0 0 1 1.13-.17q.39 0 .83.093.444.09.827.332.387.243.635.695.247.447.247 1.163V16H7.605v-.895h-.052a1.8 1.8 0 0 1-.37.486 2 2 0 0 1-.635.396 2.5 2.5 0 0 1-.93.158m.277-1.023q.528 0 .903-.209.38-.208.575-.545.2-.34.2-.729v-.843a.7.7 0 0 1-.263.127q-.192.056-.44.098-.247.039-.48.073l-.393.05a3 3 0 0 0-.678.159q-.302.11-.485.32-.18.203-.18.545 0 .473.35.716.35.238.89.238m5.924-7.85V16h-1.274V7.273zm4.77 2.183v1.022h-3.576V9.455zm-2.617-1.569h1.274v6.192q0 .37.111.558.111.184.286.252.178.064.387.064.154 0 .269-.022l.179-.034.23 1.053a2.5 2.5 0 0 1-.827.136 2.2 2.2 0 0 1-.937-.179 1.6 1.6 0 0 1-.703-.58q-.27-.39-.269-.984z"
      fill="currentColor"
    />
  </svg>
);
KeyboardAlt.displayName = 'KeyboardAlt';
