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

export const BpmnGatewayInclusiveAlt: FC<Props> = ({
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
      d="M7.308 14.307a4.308 4.308 0 1 0 0-8.616 4.308 4.308 0 0 0 0 8.616"
      fill="currentColor"
      fillOpacity={0.35}
    />
    <path
      d="M12.693 14.307a4.308 4.308 0 1 0 0-8.616 4.308 4.308 0 0 0 0 8.616"
      fill="currentColor"
      fillOpacity={0.35}
    />
    <path
      d="M11.615 10A4.308 4.308 0 1 1 3 10a4.308 4.308 0 0 1 8.615 0"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M17 10a4.308 4.308 0 1 1-8.615 0A4.308 4.308 0 0 1 17 10"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
BpmnGatewayInclusiveAlt.displayName = 'BpmnGatewayInclusiveAlt';
