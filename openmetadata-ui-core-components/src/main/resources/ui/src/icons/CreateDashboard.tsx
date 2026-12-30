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

export const CreateDashboard: FC<Props> = ({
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
      d="M5 2.75h10a3 3 0 0 1 3 3v8.5a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3v-8.5a3 3 0 0 1 3-3Z"
      stroke="#2970FF"
      strokeWidth={1.3}
    />
    <path
      d="M13.408 13.25v-2.676M10.25 13.25V9.426M7.092 13.25v-1.53m3.713-5.195 2.04.741m-3.07-.598-2.21 1.605m6.262-1.208a.56.56 0 0 1 0 .811.606.606 0 0 1-.838 0 .56.56 0 0 1 0-.811.606.606 0 0 1 .838 0ZM7.51 8.212a.56.56 0 0 1 0 .811.606.606 0 0 1-.838 0 .56.56 0 0 1 0-.81.606.606 0 0 1 .838 0Zm3.158-2.294a.56.56 0 0 1 0 .811.606.606 0 0 1-.838 0 .56.56 0 0 1 0-.811.606.606 0 0 1 .838 0Z"
      stroke="#2970FF"
      strokeLinecap="square"
      strokeWidth={1.3}
    />
  </svg>
);
CreateDashboard.displayName = 'CreateDashboard';
