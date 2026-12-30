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

export const Star: FC<Props> = ({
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
      d="M14.444 2H5.556A3.556 3.556 0 0 0 2 5.556v8.888A3.556 3.556 0 0 0 5.556 18h8.888A3.556 3.556 0 0 0 18 14.444V5.556A3.556 3.556 0 0 0 14.444 2"
      fill="#2C6FFF"
    />
    <path
      d="m10.512 6.145.846 1.69a.57.57 0 0 0 .428.308l1.893.273a.56.56 0 0 1 .315.959l-1.368 1.315a.56.56 0 0 0-.164.497l.323 1.857c.08.46-.41.81-.828.592l-1.691-.877a.58.58 0 0 0-.53 0l-1.692.877c-.418.218-.907-.133-.827-.592l.322-1.857a.56.56 0 0 0-.163-.497L6.007 9.375a.56.56 0 0 1 .315-.96l1.893-.272a.57.57 0 0 0 .429-.307l.845-1.69a.574.574 0 0 1 1.023 0"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
  </svg>
);
Star.displayName = 'Star';
