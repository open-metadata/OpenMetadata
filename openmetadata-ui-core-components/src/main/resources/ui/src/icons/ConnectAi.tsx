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

export const ConnectAi: FC<Props> = ({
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
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M4.025 16.395 2.42 18m7.226-9.637L7.639 10.37m4.415.403-2.007 2.008m-4.256-4 5.845 5.845M6.21 9.203l-1.253 1.253a3.54 3.54 0 0 0-1.038 2.504.6.6 0 0 1-.121.324c-.544.778-.795 1.688-.124 2.36l1.105 1.104c.671.671 1.581.42 2.36-.124a.6.6 0 0 1 .323-.121c.94 0 1.84-.373 2.505-1.038l1.252-1.252zm5.44-4.214a4 4 0 0 1-.282.064h-.004l-.006.002-.035.006-.006.001c-.131.025-.131.213 0 .238l.006.001.035.006.006.001.004.001a4 4 0 0 1 .485.125 3.63 3.63 0 0 1 2.419 2.78v.003l.002.005.006.035.001.007c.025.13.213.13.238 0v-.007l.007-.035.001-.005v-.004l.008-.038a4 4 0 0 1 .118-.448 3.63 3.63 0 0 1 2.779-2.418h.004l.005-.002.035-.006.006-.001c.132-.025.132-.213 0-.238h-.006l-.019-.004-.016-.003-.005-.001h-.004a4 4 0 0 1-.486-.126 3.63 3.63 0 0 1-2.418-2.78l-.001-.003-.001-.005-.002-.012-.004-.023-.001-.007c-.025-.13-.213-.13-.238 0l-.001.007-.006.035-.001.005-.001.004-.008.039a4 4 0 0 1-.117.447 3.63 3.63 0 0 1-2.497 2.354"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
ConnectAi.displayName = 'ConnectAi';
