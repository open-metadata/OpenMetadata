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

export const SquarePlusBottom: FC<Props> = ({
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
      d="M5.692 4.078h8.616A2.69 2.69 0 0 1 17 6.77v6.462a2.69 2.69 0 0 1-2.692 2.692H5.692A2.69 2.69 0 0 1 3 13.232V6.77a2.69 2.69 0 0 1 2.692-2.692M10 10.54v3.23m-1.615-1.615h3.23"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
SquarePlusBottom.displayName = 'SquarePlusBottom';
