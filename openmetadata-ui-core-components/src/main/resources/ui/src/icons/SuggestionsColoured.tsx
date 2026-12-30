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

export const SuggestionsColoured: FC<Props> = ({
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
      clipRule="evenodd"
      d="M12.573 12.092c-2.925 0-5.287-2.49-5.287-5.553 0 3.062-2.371 5.553-5.286 5.553 2.915 0 5.286 2.481 5.286 5.543 0-3.062 2.362-5.543 5.287-5.543"
      fill="#00D2FF"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="M18 14.957c-1.603 0-2.897-1.37-2.897-3.043 0 1.674-1.303 3.043-2.896 3.043 1.593 0 2.896 1.358 2.896 3.042 0-1.684 1.294-3.042 2.897-3.042"
      fill="#016AFB"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="M16.332 5.702c-1.95 0-3.525-1.654-3.525-3.702 0 2.048-1.574 3.702-3.524 3.702 1.95 0 3.524 1.654 3.524 3.702 0-2.048 1.575-3.702 3.525-3.702"
      fill="#03A0FF"
      fillRule="evenodd"
    />
  </svg>
);
SuggestionsColoured.displayName = 'SuggestionsColoured';
