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

export const CustomModel: FC<Props> = ({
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
      id="custom-model_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g fill="#7147E8" mask="url(#custom-model_a)">
      <path
        d="M10.033 2.427a7.6 7.6 0 0 1 3.85 1.045L12.07 4.816l-1.621 1.205V4.528h-.427a5.52 5.52 0 0 0-3.37 1.216 5.44 5.44 0 0 0-2.017 3.68 5.4 5.4 0 0 0 .918 3.659l-1.76 1.29a7.64 7.64 0 0 1-1.366-4.245A7.55 7.55 0 0 1 4.582 4.72a7.6 7.6 0 0 1 5.344-2.293zm0-.427h-.118c-4.426.064-7.968 3.701-7.914 8.139a8 8 0 0 0 1.706 4.842L6.15 13.19c-1.75-2.176-1.408-5.354.768-7.093a5.08 5.08 0 0 1 3.115-1.12v1.91l2.304-1.718 2.304-1.717A7.97 7.97 0 0 0 10.043 2z"
        opacity={0.5}
      />
      <path d="M16.21 5.617a7.57 7.57 0 0 1 0 8.704 7.6 7.6 0 0 1-6.24 3.243 7.6 7.6 0 0 1-3.851-1.046l3.424-2.55v1.494h.426a5.52 5.52 0 0 0 3.37-1.216 5.4 5.4 0 0 0 2.006-3.68 5.4 5.4 0 0 0-.917-3.658l1.76-1.291m.085-.597-2.442 1.792a5.04 5.04 0 0 1-.768 7.093 5.1 5.1 0 0 1-3.115 1.12v-1.91L5.34 16.54a8 8 0 0 0 4.597 1.45 8.05 8.05 0 0 0 6.592-3.424 8.02 8.02 0 0 0-.256-9.546" />
    </g>
  </svg>
);
CustomModel.displayName = 'CustomModel';
