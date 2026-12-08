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

export const BpmnAnnotation: FC<Props> = ({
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
      d="M4.078 4.167c0-.31.104-.606.29-.825A.92.92 0 0 1 5.064 3h9.87c.261 0 .512.123.697.342s.29.515.29.825v7.583L11.48 17H5.065a.92.92 0 0 1-.698-.341 1.28 1.28 0 0 1-.289-.825z"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M11.48 17v-4.083c0-.31.104-.607.29-.825a.92.92 0 0 1 .697-.342h3.455"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnAnnotation.displayName = 'BpmnAnnotation';
