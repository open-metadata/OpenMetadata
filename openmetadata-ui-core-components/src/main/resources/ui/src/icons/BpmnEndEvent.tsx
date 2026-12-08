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

export const BpmnEndEvent: FC<Props> = ({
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
      d="M17.36 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M11.651 7.848H9.067a.86.86 0 0 0-.862.861v2.585c0 .476.386.861.862.861h2.584a.86.86 0 0 0 .862-.861V8.709a.86.86 0 0 0-.862-.861"
      fill="currentColor"
    />
  </svg>
);
BpmnEndEvent.displayName = 'BpmnEndEvent';
