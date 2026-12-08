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

export const BpmnSendTask: FC<Props> = ({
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
      d="m8.703 4.816 4.499 2.263C15.734 8.354 17 8.991 17 10s-1.266 1.646-3.799 2.92l-4.498 2.264c-2.87 1.444-4.304 2.167-5.085 1.649a1.6 1.6 0 0 1-.426-.411c-.545-.764.113-2.237 1.43-5.182.25-.56.376-.84.394-1.137a2 2 0 0 0 0-.206c-.018-.296-.144-.576-.394-1.137-1.317-2.945-1.975-4.418-1.43-5.182q.176-.245.426-.41c.78-.519 2.216.204 5.085 1.648M5.414 10H10"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnSendTask.displayName = 'BpmnSendTask';
