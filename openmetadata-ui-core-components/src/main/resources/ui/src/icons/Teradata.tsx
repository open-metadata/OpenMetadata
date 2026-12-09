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

export const Teradata: FC<Props> = ({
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
      id="teradata_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g mask="url(#teradata_a)">
      <path
        d="M10 2c-4.667 0-8 3.767-8 8.053C2 14.553 5.333 18 10 18s8-3.447 8-7.947C18 5.767 14.667 2 10 2M7.647 4.293H9.98v2.174h2.387v1.906H9.98v3.48c0 1.054.513 1.514 1.287 1.514.28 0 .653-.08 1.006-.214.254.667.7 1.267 1.18 1.747a4.67 4.67 0 0 1-2.346.647c-2.08 0-3.46-1.1-3.46-3.52z"
        fill="#F37440"
      />
    </g>
  </svg>
);
Teradata.displayName = 'Teradata';
