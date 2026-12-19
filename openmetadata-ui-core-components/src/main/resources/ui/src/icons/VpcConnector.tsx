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

export const VpcConnector: FC<Props> = ({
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
    <g clipPath="url(#vpc-connector_a)">
      <path
        d="M14.531 0H5.47A5.47 5.47 0 0 0 0 5.469v9.062A5.47 5.47 0 0 0 5.469 20h9.062A5.47 5.47 0 0 0 20 14.531V5.47A5.47 5.47 0 0 0 14.531 0"
        fill="#ECFDF3"
      />
      <path
        d="M7.188 5.968a2 2 0 0 1-.263-.018c-1.305 0-2.36 1.11-2.36 2.477s1.055 2.477 2.36 2.477h6.608c1.044 0 1.888-.889 1.888-1.984 0-.927-.607-1.705-1.427-1.92l.003-.006c-.102-2.046-1.765-3.62-3.716-3.512C8.854 3.56 7.61 4.535 7.134 5.95l-.003.012z"
        fill="#fff"
      />
      <path
        d="M13.534 11.385H6.93c-1.565 0-2.84-1.325-2.84-2.955 0-1.589 1.21-2.887 2.717-2.953.61-1.43 1.933-2.387 3.452-2.471a3.9 3.9 0 0 1 2.833 1.011 4.22 4.22 0 0 1 1.362 2.639c.87.377 1.454 1.265 1.454 2.267-.004 1.358-1.065 2.462-2.373 2.462M6.926 6.428c-1.035 0-1.879.898-1.879 1.999s.844 1.998 1.882 1.998h6.608c.778 0 1.41-.673 1.41-1.505 0-.688-.437-1.286-1.063-1.454-.14-.024-.808-.048-1.005-.048v-.957c.006 0 .278.003.574.015a3.23 3.23 0 0 0-1.002-1.75 2.92 2.92 0 0 0-2.139-.766c-1.065.06-2.007.691-2.513 1.655.29.098.566.242.814.43l.027.021-.59.754a1.85 1.85 0 0 0-.918-.38h-.006l-.033-.003h-.006c-.06-.006-.11-.006-.161-.009"
        fill="#027A48"
      />
      <path d="M9.516 10.836h.957v4.625h-.957z" fill="#027A48" />
      <path
        d="M9.994 16.522a1.062 1.062 0 1 0 0-2.124 1.062 1.062 0 0 0 0 2.124"
        fill="#DEF"
      />
      <path
        d="M9.994 17a1.542 1.542 0 0 1 0-3.082 1.541 1.541 0 0 1 0 3.082m0-2.122a.582.582 0 1 0 0 1.167.582.582 0 1 0 0-1.167m-2.501-.5H5.318v-.957h1.7v-2.585h.957v3.063a.483.483 0 0 1-.482.479"
        fill="#027A48"
      />
      <path
        d="M4.54 14.964a1.062 1.062 0 1 0 0-2.124 1.062 1.062 0 0 0 0 2.124"
        fill="#DEF"
      />
      <path
        d="M4.54 15.437a1.542 1.542 0 0 1 0-3.082 1.54 1.54 0 0 1 .001 3.082m0-2.121a.582.582 0 1 0 0 1.166.582.582 0 1 0 0-1.166m10.141 1.064h-2.178a.48.48 0 0 1-.479-.478v-3.066h.958v2.585h1.699z"
        fill="#027A48"
      />
      <path
        d="M15.459 14.964a1.062 1.062 0 1 0 0-2.124 1.062 1.062 0 0 0 0 2.124"
        fill="#DEF"
      />
      <path
        d="M15.459 15.44c-.85 0-1.541-.69-1.541-1.54a1.541 1.541 0 0 1 3.082.002 1.54 1.54 0 0 1-1.54 1.538m0-2.12a.582.582 0 1 0 0 1.166.582.582 0 1 0 0-1.166M9.453 8.867h1.092v.957H9.453zm2.393 0h1.092v.957h-1.092zm-4.786 0h1.093v.957H7.06z"
        fill="#027A48"
      />
    </g>
    <defs>
      <clipPath id="vpc-connector_a">
        <path d="M0 0h20v20H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
VpcConnector.displayName = 'VpcConnector';
