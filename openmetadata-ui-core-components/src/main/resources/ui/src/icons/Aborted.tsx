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

export const Aborted: FC<Props> = ({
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
    <path d="M18 10a8 8 0 1 0-16 0 8 8 0 0 0 16 0" fill="#FFFAEB" />
    <path
      d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16Z"
      stroke="#FEDF89"
      strokeWidth={1.3}
    />
    <path
      d="M12.58 12.58 7.635 7.635M13.871 10a3.871 3.871 0 1 1-7.742 0 3.871 3.871 0 0 1 7.742 0Z"
      opacity={0.9}
      stroke="#B54708"
      strokeLinecap="round"
      strokeWidth={1.3}
    />
  </svg>
);
Aborted.displayName = 'Aborted';
