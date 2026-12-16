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

export const Notion: FC<Props> = ({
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
      d="m4.515 17.05-1.834-2.286A3.07 3.07 0 0 1 2 12.843V4.568c0-1.042.834-1.907 1.91-1.98l8.507-.582a2.77 2.77 0 0 1 1.74.466l2.99 2.02c.534.362.853.954.853 1.585v9.407c0 1.02-.82 1.865-1.873 1.93l-9.443.581a2.58 2.58 0 0 1-2.169-.946"
      fill="#fff"
      fillRule="evenodd"
    />
    <path
      d="M7.466 8.708V8.6a.53.53 0 0 1 .503-.522l2.065-.137 2.855 4.204v-3.69l-.735-.098v-.051a.53.53 0 0 1 .512-.522l1.879-.096v.27a.264.264 0 0 1-.224.257l-.452.077v5.976l-.567.195a1.1 1.1 0 0 1-1.274-.42L9.256 9.858v3.993l.854.163-.012.08a.534.534 0 0 1-.51.446l-2.122.094a.49.49 0 0 1 .447-.534l.279-.029V8.75z"
      fill="#000"
    />
    <path
      clipRule="evenodd"
      d="m12.494 3.05-8.507.582a.954.954 0 0 0-.905.938v8.274c0 .464.16.915.454 1.282L5.37 16.41c.297.37.764.573 1.246.543l9.443-.581a.9.9 0 0 0 .86-.887V6.08a.88.88 0 0 0-.392-.728L13.538 3.33a1.66 1.66 0 0 0-1.044-.28M4.41 4.7a.155.155 0 0 1 .086-.28l8.056-.579c.257-.018.512.053.72.2l1.616 1.145c.061.043.033.137-.043.141l-8.532.464a1.1 1.1 0 0 1-.718-.214zm1.503 2.546a.53.53 0 0 1 .51-.522l9.02-.491a.48.48 0 0 1 .514.47v8.145a.53.53 0 0 1-.508.522l-8.964.51a.533.533 0 0 1-.572-.522z"
      fill="#000"
      fillRule="evenodd"
    />
  </svg>
);
Notion.displayName = 'Notion';
