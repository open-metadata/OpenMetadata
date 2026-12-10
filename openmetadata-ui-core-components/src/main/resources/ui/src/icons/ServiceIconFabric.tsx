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

export const ServiceIconFabric: FC<Props> = ({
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
      d="m2.656 13.04-.234.858a9 9 0 0 0-.276 1.036 2.252 2.252 0 0 0 1.855 3.036 3.7 3.7 0 0 0 1.077-.016l1.845-.255a1.17 1.17 0 0 0 .969-.85l1.27-4.665z"
      fill="url(#service-icon-fabric_a)"
      fillRule="evenodd"
    />
    <path
      d="M4.458 13.263c-1.946.3-2.345 1.769-2.345 1.769l1.863-6.844 9.733-1.317-1.327 4.82a.68.68 0 0 1-.556.498l-.054.01-7.37 1.073z"
      fill="url(#service-icon-fabric_b)"
    />
    <path
      d="M4.458 13.263c-1.946.3-2.345 1.769-2.345 1.769l1.863-6.844 9.733-1.317-1.327 4.82a.68.68 0 0 1-.556.498l-.054.01-7.37 1.073z"
      fill="url(#service-icon-fabric_c)"
      fillOpacity={0.8}
    />
    <path
      d="m5.56 8.894 10.775-1.592a.64.64 0 0 0 .529-.468l1.112-4.024a.638.638 0 0 0-.696-.805L7 3.524a2.87 2.87 0 0 0-2.312 2.077l-1.483 5.374c.298-1.087.48-1.742 2.354-2.081"
      fill="url(#service-icon-fabric_d)"
    />
    <path
      d="m5.56 8.894 10.775-1.592a.64.64 0 0 0 .529-.468l1.112-4.024a.638.638 0 0 0-.696-.805L7 3.524a2.87 2.87 0 0 0-2.312 2.077l-1.483 5.374c.298-1.087.48-1.742 2.354-2.081"
      fill="url(#service-icon-fabric_e)"
    />
    <path
      d="m5.56 8.894 10.775-1.592a.64.64 0 0 0 .529-.468l1.112-4.024a.638.638 0 0 0-.696-.805L7 3.524a2.87 2.87 0 0 0-2.312 2.077l-1.483 5.374c.298-1.087.48-1.742 2.354-2.081"
      fill="url(#service-icon-fabric_f)"
      fillOpacity={0.4}
    />
    <path
      d="M5.561 8.896c-1.56.282-1.948.785-2.205 1.573l-1.243 4.563s.397-1.453 2.319-1.764l7.34-1.07.055-.008a.68.68 0 0 0 .555-.497l1.092-3.966z"
      fill="url(#service-icon-fabric_g)"
    />
    <path
      d="M5.561 8.896c-1.56.282-1.948.785-2.205 1.573l-1.243 4.563s.397-1.453 2.319-1.764l7.34-1.07.055-.008a.68.68 0 0 0 .555-.497l1.092-3.966z"
      fill="url(#service-icon-fabric_h)"
      fillOpacity={0.2}
    />
    <path
      clipRule="evenodd"
      d="M4.43 13.267c-1.624.262-2.157 1.338-2.284 1.665a2.252 2.252 0 0 0 1.855 3.036q.476.07 1.077-.015l1.845-.255a1.17 1.17 0 0 0 .969-.851l1.157-4.253z"
      fill="url(#service-icon-fabric_i)"
      fillRule="evenodd"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_a"
        x1={5.581}
        x2={5.581}
        y1={18.001}
        y2={12.184}>
        <stop offset={0.056} stopColor="#2AAC94" />
        <stop offset={0.155} stopColor="#239C87" />
        <stop offset={0.372} stopColor="#177E71" />
        <stop offset={0.588} stopColor="#0E6961" />
        <stop offset={0.799} stopColor="#095D57" />
        <stop offset={1} stopColor="#085954" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_b"
        x1={12.934}
        x2={7.316}
        y1={13.781}
        y2={7.671}>
        <stop offset={0.042} stopColor="#ABE88E" />
        <stop offset={0.549} stopColor="#2AAA92" />
        <stop offset={0.906} stopColor="#117865" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_c"
        x1={-0.871}
        x2={4.475}
        y1={13.484}
        y2={11.661}>
        <stop stopColor="#6AD6F9" />
        <stop offset={1} stopColor="#6AD6F9" stopOpacity={0} />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_d"
        x1={3.205}
        x2={17.435}
        y1={6.488}
        y2={6.488}>
        <stop offset={0.043} stopColor="#25FFD4" />
        <stop offset={0.874} stopColor="#55DDB9" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_e"
        x1={3.205}
        x2={16.024}
        y1={4.499}
        y2={10.451}>
        <stop stopColor="#6AD6F9" />
        <stop offset={0.23} stopColor="#60E9D0" />
        <stop offset={0.651} stopColor="#6DE9BB" />
        <stop offset={0.994} stopColor="#ABE88E" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_f"
        x1={4.391}
        x2={11.361}
        y1={5.612}
        y2={7.154}>
        <stop stopColor="#fff" stopOpacity={0} />
        <stop offset={0.459} stopColor="#fff" />
        <stop offset={1} stopColor="#fff" stopOpacity={0} />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_g"
        x1={6.704}
        x2={6.869}
        y1={11.585}
        y2={6.697}>
        <stop offset={0.205} stopColor="#063D3B" stopOpacity={0} />
        <stop offset={0.586} stopColor="#063D3B" stopOpacity={0.237} />
        <stop offset={0.872} stopColor="#063D3B" stopOpacity={0.75} />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_h"
        x1={1.526}
        x2={7.482}
        y1={11.099}
        y2={12.219}>
        <stop stopColor="#fff" stopOpacity={0} />
        <stop offset={0.459} stopColor="#fff" />
        <stop offset={1} stopColor="#fff" stopOpacity={0} />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="service-icon-fabric_i"
        x1={5.827}
        x2={4.665}
        y1={16.388}
        y2={10.705}>
        <stop offset={0.064} stopColor="#063D3B" stopOpacity={0} />
        <stop offset={0.17} stopColor="#063D3B" stopOpacity={0.135} />
        <stop offset={0.562} stopColor="#063D3B" stopOpacity={0.599} />
        <stop offset={0.85} stopColor="#063D3B" stopOpacity={0.9} />
        <stop offset={1} stopColor="#063D3B" />
      </linearGradient>
    </defs>
  </svg>
);
ServiceIconFabric.displayName = 'ServiceIconFabric';
