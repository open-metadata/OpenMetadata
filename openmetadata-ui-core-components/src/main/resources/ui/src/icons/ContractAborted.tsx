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

export const ContractAborted: FC<Props> = ({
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
      d="M10 4.277a5.723 5.723 0 1 1 .001 11.447 5.723 5.723 0 0 1 0-11.447Z"
      opacity={0.3}
      stroke="#B93815"
      strokeWidth={1.3}
    />
    <path
      d="M10 2a8 8 0 1 1 0 16 8 8 0 0 1 0-16Z"
      opacity={0.1}
      stroke="#B93815"
      strokeWidth={1.3}
    />
    <mask
      height={10}
      id="contract-aborted_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={10}
      x={5}
      y={5}>
      <path d="M14.553 5.445H5.447v9.106h9.106z" fill="#fff" />
    </mask>
    <g mask="url(#contract-aborted_a)">
      <path
        d="m7.319 7.315 5.365 5.365M6.207 8.678v2.638c0 .093 0 .14.01.183q.015.06.046.11a1 1 0 0 0 .122.137l1.868 1.867a.8.8 0 0 0 .136.122.4.4 0 0 0 .11.046c.044.01.09.01.183.01h2.638c.093 0 .14 0 .183-.01a.4.4 0 0 0 .11-.046 1 1 0 0 0 .137-.121l1.867-1.868a.8.8 0 0 0 .122-.137.4.4 0 0 0 .046-.11c.01-.043.01-.09.01-.183V8.679c0-.093 0-.14-.01-.183a.4.4 0 0 0-.046-.11c-.023-.038-.056-.07-.122-.136L11.75 6.38a1 1 0 0 0-.137-.122.4.4 0 0 0-.11-.045c-.043-.01-.09-.01-.183-.01H8.682c-.093 0-.14 0-.183.01a.4.4 0 0 0-.11.045 1 1 0 0 0-.136.122L6.385 8.249a.8.8 0 0 0-.122.136.4.4 0 0 0-.045.11c-.011.044-.011.09-.011.183"
        stroke="#B93815"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={1.3}
      />
    </g>
  </svg>
);
ContractAborted.displayName = 'ContractAborted';
