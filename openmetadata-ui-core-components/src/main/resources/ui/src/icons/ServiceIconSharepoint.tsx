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

export const ServiceIconSharepoint: FC<Props> = ({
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
      d="M10.186 11.117a4.464 4.464 0 0 0 4.465-4.463c0-2.465-2-4.463-4.465-4.463A4.464 4.464 0 0 0 5.72 6.654a4.464 4.464 0 0 0 4.465 4.463"
      fill="#036C70"
    />
    <path
      d="M13.908 14.834a4.092 4.092 0 1 0 0-8.182 4.092 4.092 0 1 0 0 8.182"
      fill="#1A9BA1"
    />
    <path
      d="M10.745 17.81a3.162 3.162 0 1 0-3.163-3.16 3.16 3.16 0 0 0 3.163 3.16"
      fill="#37C6D0"
    />
    <path
      d="M10.93 6.22v7.936a.684.684 0 0 1-.68.68H7.586q-.005-.093-.004-.186a2 2 0 0 1 .007-.186 3.15 3.15 0 0 1 1.894-2.71v-.692a4.46 4.46 0 0 1-3.62-5.523h4.387c.375.001.68.305.68.68"
      fill="#000"
      opacity={0.1}
    />
    <path
      d="M9.878 5.91H5.785a4.46 4.46 0 0 0 3.87 5.175c-1.154.547-1.995 2.1-2.066 3.378a3 3 0 0 0-.004.372q.01.188.049.372h2.243a.685.685 0 0 0 .681-.68V6.59a.683.683 0 0 0-.68-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M9.878 5.91H5.785a4.46 4.46 0 0 0 3.798 5.166c-1.116.586-1.924 2.135-1.994 3.387h2.289a.686.686 0 0 0 .68-.68V6.59a.683.683 0 0 0-.68-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M9.505 5.91h-3.72a4.46 4.46 0 0 0 3.3 5.07 6.14 6.14 0 0 0-1.496 3.483h1.916a.683.683 0 0 0 .681-.68V6.59a.68.68 0 0 0-.68-.68"
      fill="#000"
      opacity={0.2}
    />
    <path
      d="M2.682 5.91h6.822c.377 0 .682.305.682.682v6.818a.68.68 0 0 1-.682.681H2.682A.68.68 0 0 1 2 13.41V6.592c0-.377.305-.682.682-.682"
      fill="url(#service-icon-sharepoint_a)"
    />
    <path
      d="M5.046 9.919a1.26 1.26 0 0 1-.39-.413 1.1 1.1 0 0 1-.136-.564 1.1 1.1 0 0 1 .253-.73c.18-.205.412-.357.672-.439a2.8 2.8 0 0 1 .918-.142c.41-.015.819.043 1.209.17v.855a1.9 1.9 0 0 0-.547-.223 2.7 2.7 0 0 0-.64-.077 1.4 1.4 0 0 0-.657.14.43.43 0 0 0-.26.394.4.4 0 0 0 .111.28q.129.133.298.212a9 9 0 0 0 .637.279q.368.143.704.347c.17.104.313.248.416.418.107.194.158.412.15.633a1.18 1.18 0 0 1-.237.76c-.165.201-.385.35-.633.426a2.9 2.9 0 0 1-.902.13 5 5 0 0 1-.818-.066 2.8 2.8 0 0 1-.664-.195v-.902c.203.145.43.253.67.32q.361.112.739.118c.232.015.464-.034.67-.142a.45.45 0 0 0 .228-.401.43.43 0 0 0-.126-.307q-.154-.15-.35-.243a12 12 0 0 0-.657-.294 3.7 3.7 0 0 1-.658-.344"
      fill="#fff"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-sharepoint_a"
        x1={3.422}
        x2={8.759}
        y1={5.378}
        y2={14.627}>
        <stop stopColor="#058F92" />
        <stop offset={0.5} stopColor="#038489" />
        <stop offset={1} stopColor="#026D71" />
      </linearGradient>
    </defs>
  </svg>
);
ServiceIconSharepoint.displayName = 'ServiceIconSharepoint';
