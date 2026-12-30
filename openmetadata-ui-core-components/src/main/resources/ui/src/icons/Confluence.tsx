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

export const Confluence: FC<Props> = ({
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
      d="M2.582 14.035q-.26.408-.508.822a.51.51 0 0 0 .17.701l3.31 2.032a.51.51 0 0 0 .7-.17q.234-.415.484-.822c1.305-2.151 2.634-1.91 5.001-.773l3.287 1.547c.265.12.556 0 .676-.242l1.571-3.554c.12-.242 0-.556-.242-.677-.7-.314-2.077-.967-3.286-1.572-4.47-2.152-8.264-2.007-11.163 2.708"
      fill="url(#confluence_a)"
    />
    <path
      d="M17.418 5.961q.258-.408.508-.822a.51.51 0 0 0-.17-.701l-3.31-2.032a.51.51 0 0 0-.7.17q-.234.416-.484.822c-1.305 2.152-2.634 1.91-5.002.773L4.974 2.625a.514.514 0 0 0-.677.241L2.727 6.42c-.12.242 0 .557.242.677.7.315 2.078.968 3.285 1.572 4.471 2.128 8.265 2.007 11.164-2.708"
      fill="url(#confluence_b)"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="confluence_a"
        x1={17.194}
        x2={7.195}
        y1={18.642}
        y2={12.901}>
        <stop stopColor="#0052CC" />
        <stop offset={0.918} stopColor="#2380FB" />
        <stop offset={1} stopColor="#2684FF" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="confluence_b"
        x1={2.806}
        x2={12.805}
        y1={1.348}
        y2={7.089}>
        <stop stopColor="#0052CC" />
        <stop offset={0.918} stopColor="#2380FB" />
        <stop offset={1} stopColor="#2684FF" />
      </linearGradient>
    </defs>
  </svg>
);
Confluence.displayName = 'Confluence';
