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

export const CollateAiTwoStars: FC<Props> = ({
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
      d="M6.362 2.57c.3-.76 1.376-.76 1.676 0l.929 2.356a.9.9 0 0 0 .507.507l2.356.93c.76.3.76 1.375 0 1.675l-2.356.929a.9.9 0 0 0-.507.507l-.93 2.356c-.3.76-1.375.76-1.675 0l-.929-2.356a.9.9 0 0 0-.507-.507l-2.356-.93c-.76-.3-.76-1.375 0-1.675l2.356-.929a.9.9 0 0 0 .507-.507z"
      fill="#006FEE"
    />
    <path
      d="M13.94 11.114a.495.495 0 0 1 .921 0l.72 1.827a.5.5 0 0 0 .28.279l1.826.72a.495.495 0 0 1 0 .921l-1.827.72a.5.5 0 0 0-.278.28l-.72 1.826a.495.495 0 0 1-.922 0l-.72-1.827a.5.5 0 0 0-.279-.278l-1.827-.72a.495.495 0 0 1 0-.922l1.827-.72a.5.5 0 0 0 .279-.279z"
      fill="#006FEE"
      opacity={0.5}
    />
  </svg>
);
CollateAiTwoStars.displayName = 'CollateAiTwoStars';
