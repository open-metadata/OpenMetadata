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

export const BpmnDataStore: FC<Props> = ({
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
      d="M15.924 5.154c0 1.19-2.651 2.154-5.923 2.154-3.271 0-5.923-.965-5.923-2.154S6.73 3 10.001 3s5.923.964 5.923 2.154"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M4.078 5.152v9.693c0 1.184 2.692 2.154 5.923 2.154s5.923-.97 5.923-2.154V5.152M4.078 10c0 1.184 2.692 2.153 5.923 2.153s5.923-.969 5.923-2.153"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnDataStore.displayName = 'BpmnDataStore';
