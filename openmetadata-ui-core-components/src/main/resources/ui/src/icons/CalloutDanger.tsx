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

export const CalloutDanger: FC<Props> = ({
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
    <mask
      height={16}
      id="callout-danger_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M17.246 2H2.754v16h14.492z" fill="#fff" />
    </mask>
    <g mask="url(#callout-danger_a)">
      <path
        d="M10.002 2h-.918a.374.374 0 0 0-.336.536L9.79 4.674a.24.24 0 0 0 .43 0l1.042-2.138A.373.373 0 0 0 10.927 2zM4.928 3.5l-.719.577a.372.372 0 0 0 .077.625L6.44 5.709a.241.241 0 0 0 .336-.271L6.24 3.123a.373.373 0 0 0-.595-.206l-.718.577zm10.152 0 .718.577a.373.373 0 0 1-.077.625l-2.155 1.007a.241.241 0 0 1-.336-.271l.536-2.315a.373.373 0 0 1 .595-.206l.718.577z"
        fill="#F75E5E"
      />
      <path
        d="M16.015 16.48H3.985l.447-7.215A2.843 2.843 0 0 1 7.27 6.598h5.465a2.843 2.843 0 0 1 2.839 2.667l.447 7.214z"
        fill="#EA322D"
      />
      <path
        d="M16.516 15.41H3.484a.73.73 0 0 0-.73.73v1.131c0 .403.327.73.73.73h13.032a.73.73 0 0 0 .73-.73v-1.13a.73.73 0 0 0-.73-.73"
        fill="#2F3846"
      />
      <path
        d="M13.526 11.135a3.524 3.524 0 0 0-3.522-3.522 3.524 3.524 0 0 0-3.522 3.522 3.524 3.524 0 0 0 3.522 3.521 3.524 3.524 0 0 0 3.521-3.521"
        fill="#F75E5E"
      />
    </g>
  </svg>
);
CalloutDanger.displayName = 'CalloutDanger';
