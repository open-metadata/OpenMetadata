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

export const LogoCollate: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    viewBox="0 0 191 40"
    width={size}
    {...props}>
    <g clipPath="url(#logo-collate_a)">
      <mask
        height={40}
        id="logo-collate_b"
        mask-type="luminance"
        maskUnits="userSpaceOnUse"
        width={191}
        x={0}
        y={0}>
        <path d="M190.476 0H0v40h190.476z" fill="#fff" />
      </mask>
      <g clipRule="evenodd" fillRule="evenodd" mask="url(#logo-collate_b)">
        <path
          d="M0 11.04 20.047 0l3.377 1.86-15.992 8.872 12.614 6.947 15.992-8.871 4.055 2.233-20.046 11.04z"
          fill="#00D2FF"
        />
        <path
          d="m0 28.65 5.814-3.146 3.376 1.86-1.758.976 12.614 6.948 15.992-8.872 4.055 2.233L20.047 39.69z"
          fill="#016AFB"
        />
        <path
          d="m0 19.844 5.814-3.145 3.376 1.86-1.758.976 12.614 6.947 15.992-8.871 4.055 2.233-20.046 11.04z"
          fill="#03A0FF"
        />
        <path
          d="M53.856 20.036c0 5.208 4.234 9.35 9.495 9.35 2.342 0 4.605-.808 6.393-2.527.184-.182.21-.521.026-.703l-2.05-2.162c-.159-.182-.501-.182-.685-.026-.947.807-2.289 1.25-3.525 1.25-2.973 0-5.182-2.396-5.182-5.287s2.184-5.366 5.156-5.366a5.4 5.4 0 0 1 3.55 1.33.465.465 0 0 0 .659 0l2.052-2.11a.48.48 0 0 0-.026-.73c-1.788-1.615-3.736-2.422-6.366-2.422-5.261 0-9.496 4.193-9.496 9.402zm22.186 0c0 5.208 4.183 9.35 9.445 9.35s9.47-4.142 9.47-9.35-4.209-9.402-9.47-9.402-9.445 4.193-9.445 9.402m4.209 0c0-2.865 2.368-5.234 5.235-5.234 2.866 0 5.26 2.37 5.26 5.234s-2.367 5.182-5.26 5.182c-2.894 0-5.235-2.344-5.235-5.182m22.45 8.595c0 .26.21.495.5.495h9.891c.289 0 .5-.234.5-.495v-2.84c0-.26-.21-.494-.5-.494h-6.261V11.39a.516.516 0 0 0-.501-.496h-3.131c-.288 0-.5.234-.5.495v17.24zm18.003 0c0 .26.211.495.501.495h9.891a.5.5 0 0 0 .501-.495v-2.84c0-.26-.21-.494-.501-.494h-6.261V11.39a.515.515 0 0 0-.5-.496h-3.131c-.289 0-.5.234-.5.495zm16.952.495h2.894c.527 0 .815-.312.947-.625l.947-2.084h7.155l.948 2.058c.235.495.446.651.92.651h2.92c.395 0 .606-.338.448-.677l-8.233-17.528a.54.54 0 0 0-.448-.286h-.263a.54.54 0 0 0-.447.287l-8.234 17.527c-.157.338.054.677.449.677zm6.366-6.25 1.973-4.297h.026l1.998 4.297zm18.951 5.755c0 .26.237.495.501.495h3.156a.516.516 0 0 0 .501-.495V14.724h3.761c.289 0 .5-.234.5-.495v-2.84c0-.26-.21-.495-.5-.495h-11.68c-.288 0-.5.234-.5.495v2.84c0 .26.21.495.5.495h3.761zm15.611 0c0 .26.21.495.5.495h10.89c.29 0 .501-.234.501-.495v-2.84a.5.5 0 0 0-.501-.494h-7.287V21.78h5.997a.5.5 0 0 0 .501-.495v-2.84a.515.515 0 0 0-.501-.495h-5.997v-3.23h7.287c.29 0 .501-.233.501-.495v-2.84a.5.5 0 0 0-.501-.494h-10.89c-.289 0-.5.234-.5.495V28.63"
          fill="#162044"
        />
      </g>
    </g>
    <defs>
      <clipPath id="logo-collate_a">
        <path d="M0 0h190.714v40H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
LogoCollate.displayName = 'LogoCollate';
