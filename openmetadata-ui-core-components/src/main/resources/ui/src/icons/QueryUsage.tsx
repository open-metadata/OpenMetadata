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

export const QueryUsage: FC<Props> = ({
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
      d="M5.722 3.777h8.556A2.72 2.72 0 0 1 17 6.5v7a2.72 2.72 0 0 1-2.722 2.722H5.722A2.72 2.72 0 0 1 3 13.5v-7a2.72 2.72 0 0 1 2.722-2.723"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="m6.111 7.665 2.334 2.333L6.11 12.33m5.445.778v-2.333m2.722 2.333V6.887"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
QueryUsage.displayName = 'QueryUsage';
