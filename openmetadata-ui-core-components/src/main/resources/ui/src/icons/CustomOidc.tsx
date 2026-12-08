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

export const CustomOidc: FC<Props> = ({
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
      d="m11.696 16.285-2.428 1.142C5.16 17.06 2 14.874 2 12.22c0-2.553 2.946-4.678 6.846-5.153v1.535c-2.553.447-4.428 1.893-4.428 3.618 0 1.822 2.09 3.332 4.846 3.679V3.756l2.429-1.186v13.715zM18 11.249l-4.69-1.018 1.315-.74c-.696-.41-1.554-.714-2.5-.885V7.07c1.65.197 3.132.697 4.296 1.404l1.25-.707z"
      fill="#016AFB"
    />
  </svg>
);
CustomOidc.displayName = 'CustomOidc';
