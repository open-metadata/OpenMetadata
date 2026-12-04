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

export const KeyboardCommand: FC<Props> = ({
  size = 20,
  color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    color={color}
    fill="none"
    height={size}
    strokeLinecap="round"
    strokeLinejoin="round"
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M12.333 7.668v4.667H7.666V7.668zm.001 4.664h2.333a2.333 2.333 0 1 1-2.333 2.333z"
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      d="M7.667 12.332H5.333a2.333 2.333 0 1 0 2.334 2.333zm4.667-4.665V5.333a2.333 2.333 0 1 1 2.333 2.334zm-4.667 0V5.333a2.333 2.333 0 1 0-2.334 2.334z"
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
KeyboardCommand.displayName = 'KeyboardCommand';
