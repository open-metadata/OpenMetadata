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

export const BpmnGatewayInclusive: FC<Props> = ({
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
      d="M8.444 3.778q1.555-1.556 3.111 0l4.667 4.666q1.555 1.555 0 3.111l-4.667 4.667q-1.556 1.555-3.11 0l-4.667-4.667q-1.556-1.556 0-3.11z"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M12.778 10a2.778 2.778 0 1 1-5.555 0 2.778 2.778 0 0 1 5.555 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnGatewayInclusive.displayName = 'BpmnGatewayInclusive';
