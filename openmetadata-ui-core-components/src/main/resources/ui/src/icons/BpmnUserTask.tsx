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

export const BpmnUserTask: FC<Props> = ({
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
      d="M16.222 17c0-1.085 0-1.628-.134-2.07a3.11 3.11 0 0 0-2.074-2.074c-.442-.134-.985-.134-2.07-.134H8.055c-1.085 0-1.628 0-2.07.134a3.11 3.11 0 0 0-2.074 2.074c-.134.442-.134.985-.134 2.07M13.5 6.5a3.5 3.5 0 1 1-7 0 3.5 3.5 0 0 1 7 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnUserTask.displayName = 'BpmnUserTask';
