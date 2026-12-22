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

export const StreamingLoader: FC<Props> = ({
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
      className="layer-1"
      d="M2.8 4.4 10 2l7.2 2.4L10 6.8z"
      pathLength={100}
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      className="layer-2"
      d="M2.8 9.2 10 6.8l7.2 2.4-7.2 2.4z"
      pathLength={100}
      stroke="currentColor"
      strokeWidth={1.3}
    />
    <path
      className="layer-3"
      d="m2.8 14.002 7.2-2.4 7.2 2.4-7.2 2.4z"
      pathLength={100}
      stroke="currentColor"
      strokeWidth={1.3}
    />
  </svg>
);
StreamingLoader.displayName = 'StreamingLoader';
