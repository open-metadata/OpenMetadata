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

export const BpmnTask: FC<Props> = ({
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
      d="M15.6 12.8V7.2c0-1.98 0-2.97-.615-3.585S13.38 3 11.4 3H8.6c-1.98 0-2.97 0-3.585.615S4.4 5.22 4.4 7.2v5.6c0 1.98 0 2.97.615 3.585C5.631 17 6.62 17 8.6 17h2.8c1.98 0 2.97 0 3.585-.615s.615-1.605.615-3.585"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M12.45 3h-4.9c0 .99 0 1.485.308 1.792.308.308.803.308 1.793.308h.7c.99 0 1.485 0 1.792-.308.308-.307.308-.802.308-1.792M6.848 9.3l.7.7 1.4-1.75m2.101 5.25h2.1m-2.1-4.2h2.1m-5.513 4.2h-.088m.175 0a.175.175 0 1 1-.35 0 .175.175 0 0 1 .35 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnTask.displayName = 'BpmnTask';
