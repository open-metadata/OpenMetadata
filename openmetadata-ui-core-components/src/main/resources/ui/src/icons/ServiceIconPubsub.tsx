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

export const ServiceIconPubsub: FC<Props> = ({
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
      d="m5.474 16.37-3.281-5.683a1.44 1.44 0 0 1 0-1.437l3.28-5.684a1.44 1.44 0 0 1 1.246-.718h6.562a1.44 1.44 0 0 1 1.245.718l3.281 5.684a1.44 1.44 0 0 1 0 1.437l-3.28 5.684a1.44 1.44 0 0 1-1.246.718H6.72a1.44 1.44 0 0 1-1.245-.718"
      fill="url(#service-icon-pubsub_a)"
    />
    <path
      d="m17.13 11.914-3.979-3.979-.732.152-1.825-1.825-.584 1.092-.317 1.264.536.536-1.03.21-1.412-1.412-.958.922 1.765 1.765-1.871 1.488 5.024 5.024 2.447-.024z"
      fill="#000"
      opacity={0.07}
    />
    <path
      d="M12.689 9.077a.665.665 0 1 0 0-1.33.665.665 0 0 0 0 1.33m-5.379 0a.666.666 0 1 0 0-1.33.666.666 0 0 0 0 1.33M10 13.738a.666.666 0 1 0 0-1.332.666.666 0 0 0 0 1.332m0-2.697a1.075 1.075 0 1 0 0-2.15 1.075 1.075 0 0 0 0 2.15m-2.69 1.324a.845.845 0 1 0 0-1.69.845.845 0 0 0 0 1.69m5.38 0a.845.845 0 1 0 0-1.69.845.845 0 0 0 0 1.69M10 7.705a.845.845 0 1 0 0-1.69.845.845 0 0 0 0 1.69"
      fill="#fff"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-pubsub_a"
        x1={10}
        x2={10}
        y1={2.848}
        y2={17.067}>
        <stop stopColor="#4387FD" />
        <stop offset={1} stopColor="#4683EA" />
      </linearGradient>
    </defs>
  </svg>
);
ServiceIconPubsub.displayName = 'ServiceIconPubsub';
