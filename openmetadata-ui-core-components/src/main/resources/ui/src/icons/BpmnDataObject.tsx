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

export const BpmnDataObject: FC<Props> = ({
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
      d="M7.667 3H6.5a1.75 1.75 0 0 0-1.75 1.75v3.267L3 10l1.75 1.983v3.267A1.75 1.75 0 0 0 6.5 17h1.167m4.667-14H13.5a1.75 1.75 0 0 1 1.75 1.75v3.267L17 10l-1.75 1.983v3.267A1.75 1.75 0 0 1 13.5 17h-1.166"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnDataObject.displayName = 'BpmnDataObject';
