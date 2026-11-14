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

export const BusinessProcessFlow: FC<Props> = ({
  size = 20,
  color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    stroke={color}
    strokeLinecap="round"
    strokeLinejoin="round"
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M4.167 7.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5m2.5-2.5h2.917M12.5 2.083 15.417 5 12.5 7.917 9.583 5zM15.417 5h1.25a1.667 1.667 0 0 1 1.667 1.667v5m-5.001 2.5h5v4.167h-5zM12.5 5v3.75M10 11.667H4.167A1.667 1.667 0 0 0 2.5 13.334v2.5h9.167"
      stroke="currentColor"
      strokeWidth={1.417}
    />
  </svg>
);
BusinessProcessFlow.displayName = 'BusinessProcessFlow';
