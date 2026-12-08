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

export const CustomStorage: FC<Props> = ({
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
      d="M4.615 10.261V2h8.89l1.777 1.778v6.483z"
      fill="#fff"
      stroke="#0968DA"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="M17.895 9.844H2V18h15.895z"
      fill="#fff"
      stroke="#0968DA"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="M13.295 2.418v1.778h1.987"
      fill="#fff"
      stroke="#0968DA"
      strokeLinecap="square"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="M6.393 2v7.843M8.064 2v7.843"
      stroke="#0968DA"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="M9.006 3.883h2.928M9.006 6.078h4.287m-4.287.942h4.287"
      stroke="#0968DA"
      strokeLinecap="round"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="M12.04 14.55H7.751a.715.715 0 0 1-.732-.732c0-.418.313-.732.732-.732h4.287c.418 0 .732.314.732.732a.715.715 0 0 1-.732.732Z"
      fill="#fff"
      stroke="#0968DA"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
    <path
      d="m2 9.738 2.614-3.66M18 9.738l-2.719-3.66"
      stroke="#0968DA"
      strokeLinejoin="bevel"
      strokeMiterlimit={10}
      strokeWidth={0.75}
    />
  </svg>
);
CustomStorage.displayName = 'CustomStorage';
