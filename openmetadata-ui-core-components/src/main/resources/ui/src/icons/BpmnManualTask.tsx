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

export const BpmnManualTask: FC<Props> = ({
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
      d="M6.621 11.474v-2.58m0 0V4.29a1.29 1.29 0 0 1 2.58 0v3.869l2.266.352h.001c1.42.213 2.131.32 2.632.62.826.495 1.425 1.238 1.425 2.324 0 .756-.187 1.264-.641 2.627-.288.865-.433 1.298-.668 1.64a2.95 2.95 0 0 1-1.615 1.164c-.399.115-.855.115-1.767.115H9.8c-1.315 0-1.972 0-2.537-.247a3 3 0 0 1-.707-.437c-.473-.394-.767-.982-1.355-2.158-.477-.954-.715-1.43-.727-1.925a2.2 2.2 0 0 1 .085-.66c.136-.476.487-.877 1.19-1.68z"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnManualTask.displayName = 'BpmnManualTask';
