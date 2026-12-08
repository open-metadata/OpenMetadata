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

export const ServiceIconAccess: FC<Props> = ({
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
    <path
      d="M5.72 12.223v3.705c0 1.024 2.75 1.853 6.14 1.853 3.391 0 6.14-.83 6.14-1.852v-3.706z"
      fill="#881421"
    />
    <path
      d="M5.72 8.148v4.077c0 1.023 2.75 1.853 6.14 1.853 3.391 0 6.14-.83 6.14-1.853V8.148z"
      fill="#AF2031"
    />
    <path
      d="M5.72 4.07v4.077C5.72 9.17 8.47 10 11.86 10 15.251 10 18 9.17 18 8.147V4.07z"
      fill="#C94F60"
    />
    <path
      d="M11.86 5.925c3.39 0 6.14-.83 6.14-1.853s-2.75-1.853-6.14-1.853-6.14.83-6.14 1.853 2.75 1.853 6.14 1.853"
      fill="#E08095"
    />
    <path
      d="M10.248 5.555H5.72v9.264h4.527a.683.683 0 0 0 .682-.679V6.234a.683.683 0 0 0-.682-.68"
      fill="#000"
      opacity={0.1}
    />
    <path
      d="M9.876 5.926H5.72v9.264h4.155a.683.683 0 0 0 .682-.679V6.605a.683.683 0 0 0-.682-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M9.876 5.926H5.72v8.523h4.155a.683.683 0 0 0 .682-.68V6.606a.683.683 0 0 0-.682-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M9.504 5.926H5.72v8.523h3.783a.683.683 0 0 0 .682-.68V6.606a.683.683 0 0 0-.682-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M2.682 5.926h6.822a.68.68 0 0 1 .682.68v6.793a.68.68 0 0 1-.682.68H2.682a.68.68 0 0 1-.682-.68V6.605a.68.68 0 0 1 .682-.68"
      fill="url(#service-icon-access_a)"
    />
    <path
      d="M5.604 7.793h1.004l1.614 4.416h-.949l-.355-1.053h-1.66l-.35 1.053h-.943zm1.1 2.683-.516-1.599a2 2 0 0 1-.094-.36h-.019q-.03.19-.093.37l-.52 1.59z"
      fill="#fff"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-access_a"
        x1={3.422}
        x2={8.731}
        y1={5.395}
        y2={14.628}>
        <stop stopColor="#B72C3F" />
        <stop offset={0.5} stopColor="#B12334" />
        <stop offset={1} stopColor="#9D1623" />
      </linearGradient>
    </defs>
  </svg>
);
ServiceIconAccess.displayName = 'ServiceIconAccess';
