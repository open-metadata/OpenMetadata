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

export const ServiceIconSftp: FC<Props> = ({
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
      d="M16.667 2.89H3.333C2.597 2.89 2 3.489 2 4.225V15.78c0 .736.597 1.333 1.333 1.333h13.334c.736 0 1.333-.597 1.333-1.333V4.224c0-.736-.597-1.333-1.333-1.333"
      fill="#4A5568"
    />
    <path
      d="M15.777 4.668H4.222a.444.444 0 0 0-.445.444v9.778c0 .246.2.445.445.445h11.555a.444.444 0 0 0 .445-.445V5.112a.444.444 0 0 0-.445-.444"
      fill="#718096"
    />
    <path
      d="M10 11.779a2.667 2.667 0 1 0 0-5.334 2.667 2.667 0 0 0 0 5.334"
      fill="#48BB78"
    />
    <path
      d="M10.445 10h-.89a.444.444 0 0 0-.444.444v1.778c0 .246.2.445.445.445h.889a.444.444 0 0 0 .444-.445v-1.778a.444.444 0 0 0-.444-.444"
      fill="#48BB78"
    />
    <path
      d="M10 6.892v-.889Zm0 6.222v.89Zm-2.666-4h-.889Zm6.222 0h.89ZM8.116 7.23l-.626-.627Zm4.396 4.396.627.626Zm-4.396-.627-.626.627Zm4.396-4.396.627-.626Z"
      fill="#000"
    />
    <path
      d="M10 6.892v-.889m0 7.111v.89m-2.666-4.89h-.889m7.111 0h.89M8.115 7.23l-.626-.627m5.022 5.023.627.626M8.116 11l-.626.627m5.022-5.023.627-.626"
      stroke="#2D3748"
      strokeLinecap="round"
      strokeWidth={1.5}
    />
    <path
      d="M11.334 8.223H8.667a.444.444 0 0 0-.444.444v1.778c0 .245.199.444.444.444h2.667a.444.444 0 0 0 .444-.444V8.667a.444.444 0 0 0-.444-.444"
      fill="#2D3748"
    />
    <path
      d="M10 9.779a.667.667 0 1 0 0-1.334.667.667 0 0 0 0 1.334"
      fill="#48BB78"
    />
    <path d="M10.444 9.559h-.89v.889h.89z" fill="#48BB78" />
  </svg>
);
ServiceIconSftp.displayName = 'ServiceIconSftp';
