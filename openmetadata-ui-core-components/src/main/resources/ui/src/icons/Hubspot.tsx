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

export const Hubspot: FC<Props> = ({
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
    <g clipPath="url(#hubspot_a)">
      <path
        d="M14.087 7.266V5.361a1.47 1.47 0 0 0 .846-1.322v-.044a1.47 1.47 0 0 0-1.47-1.47h-.042a1.47 1.47 0 0 0-1.469 1.47v.044a1.47 1.47 0 0 0 .853 1.322v1.905a4.16 4.16 0 0 0-1.975.87L5.603 4.068q.056-.203.06-.411v-.004a1.653 1.653 0 1 0-1.657 1.654c.287-.003.568-.081.815-.226l5.147 4.003a4.17 4.17 0 0 0 .063 4.696l-1.565 1.565a1.356 1.356 0 1 0 .967 1.3v-.005a1.3 1.3 0 0 0-.063-.391l1.548-1.55a4.176 4.176 0 1 0 3.173-7.436zm-.638 6.265a2.147 2.147 0 0 1-.113-4.283h.113a2.147 2.147 0 0 1 0 4.282z"
        fill="#FF7A59"
      />
    </g>
    <defs>
      <clipPath id="hubspot_a">
        <path d="M2.355 2h15.287v16H2.355z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
Hubspot.displayName = 'Hubspot';
