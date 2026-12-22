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

export const GoogleAnalytics: FC<Props> = ({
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
      d="M12.832 4.418v11c0 1.23.85 1.917 1.75 1.917.833 0 1.75-.584 1.75-1.917V4.501c0-1.128-.833-1.833-1.75-1.833s-1.75.777-1.75 1.75"
      fill="#F9AB00"
    />
    <path
      d="M8.25 10v5.417c0 1.23.85 1.916 1.75 1.916.833 0 1.75-.583 1.75-1.916v-5.334c0-1.128-.833-1.833-1.75-1.833S8.25 9.027 8.25 10m-2.834 7.336a1.75 1.75 0 1 0 0-3.5 1.75 1.75 0 0 0 0 3.5"
      fill="#E37400"
    />
  </svg>
);
GoogleAnalytics.displayName = 'GoogleAnalytics';
