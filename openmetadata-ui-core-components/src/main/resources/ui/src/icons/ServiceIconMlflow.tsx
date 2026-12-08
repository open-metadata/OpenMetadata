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

export const ServiceIconMlflow: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <mask
      height={16}
      id="service-icon-mlflow_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M2 2.004h16V18H2z" fill="#fff" />
    </mask>
    <g mask="url(#service-icon-mlflow_a)">
      <path
        d="M9.92 2.005a8.028 8.028 0 0 0-6.216 12.973l2.445-1.796a5.048 5.048 0 0 1 3.878-8.212v1.91l2.303-1.712 2.302-1.714a8 8 0 0 0-4.711-1.45"
        fill="#6CC6E9"
      />
      <path
        d="m16.297 5.027-2.445 1.797a5.048 5.048 0 0 1-3.878 8.213v-1.911l-4.605 3.426A8.03 8.03 0 0 0 16.297 5.027"
        fill="#4192DC"
      />
    </g>
  </svg>
);
ServiceIconMlflow.displayName = 'ServiceIconMlflow';
