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

export const CollateIconLogo: FC<Props> = ({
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
      id="collate-icon-logo_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g mask="url(#collate-icon-logo_a)">
      <path
        clipRule="evenodd"
        d="m2.8 7.607 7.19-3.959 1.21.667-5.734 3.182 4.523 2.49 5.734-3.18 1.454.8-7.188 3.96z"
        fill="#00D2FF"
        fillRule="evenodd"
      />
      <path
        clipRule="evenodd"
        d="m2.8 13.92 2.085-1.127 1.211.667-.63.35 4.523 2.491 5.734-3.18 1.454.8L9.99 17.88z"
        fill="#016AFB"
        fillRule="evenodd"
      />
      <path
        clipRule="evenodd"
        d="m2.8 10.764 2.085-1.127 1.211.666-.63.35 4.523 2.492 5.734-3.181 1.454.8-7.188 3.96z"
        fill="#03A0FF"
        fillRule="evenodd"
      />
      <mask
        height={5}
        id="collate-icon-logo_c"
        mask-type="alpha"
        maskUnits="userSpaceOnUse"
        width={6}
        x={11}
        y={2}>
        <path
          d="M13.726 2.295c.028-.102.198-.102.227 0l.182.642a1.76 1.76 0 0 0 1.214 1.213l.642.185h-.003a.12.12 0 0 1 .086.115.12.12 0 0 1-.086.115l-.642.185a1.76 1.76 0 0 0-1.214 1.213l-.182.642a.12.12 0 0 1-.112.086.12.12 0 0 1-.112-.086l-.182-.642A1.76 1.76 0 0 0 12.33 4.75l-.643-.185a.12.12 0 0 1-.085-.115c0-.054.035-.102.085-.115l.643-.185a1.76 1.76 0 0 0 1.214-1.213zm1.817-.267c.01-.037.072-.037.083 0l.066.234a.64.64 0 0 0 .445.444l.235.068h-.002a.044.044 0 0 1 .032.042c0 .02-.013.038-.032.042l-.235.068a.64.64 0 0 0-.444.444l-.066.235a.04.04 0 0 1-.041.03.04.04 0 0 1-.041-.03l-.066-.235a.64.64 0 0 0-.445-.444l-.235-.068a.044.044 0 0 1-.031-.042c0-.02.012-.037.03-.042l.236-.068a.64.64 0 0 0 .445-.444z"
          fill="#D9D9D9"
        />
      </mask>
      <g filter="url(#collate-icon-logo_b)" mask="url(#collate-icon-logo_c)">
        <path
          d="M16.207 5.498c1.267-1.307 1.253-3.376-.032-4.622s-3.353-1.197-4.62.11c-1.268 1.306-1.253 3.375.031 4.621 1.285 1.246 3.354 1.197 4.62-.11"
          fill="url(#collate-icon-logo_d)"
        />
        <path
          d="M16.207 5.498c1.267-1.307 1.253-3.376-.032-4.622s-3.353-1.197-4.62.11c-1.268 1.306-1.253 3.375.031 4.621 1.285 1.246 3.354 1.197 4.62-.11"
          fill="url(#collate-icon-logo_e)"
        />
        <path
          d="M16.207 5.498c1.267-1.307 1.253-3.376-.032-4.622s-3.353-1.197-4.62.11c-1.268 1.306-1.253 3.375.031 4.621 1.285 1.246 3.354 1.197 4.62-.11"
          fill="url(#collate-icon-logo_f)"
          opacity={0.85}
        />
        <path
          d="M16.207 5.498c1.267-1.307 1.253-3.376-.032-4.622s-3.353-1.197-4.62.11c-1.268 1.306-1.253 3.375.031 4.621 1.285 1.246 3.354 1.197 4.62-.11"
          fill="url(#collate-icon-logo_g)"
        />
      </g>
    </g>
    <defs>
      <radialGradient
        cx={0}
        cy={0}
        gradientTransform="matrix(2.06494 -2.12906 2.0936 2.0305 12.027 2.546)"
        gradientUnits="userSpaceOnUse"
        id="collate-icon-logo_e"
        r={1}>
        <stop stopColor="#AFF" stopOpacity={0.9} />
        <stop offset={1} stopColor="#AFF" stopOpacity={0} />
      </radialGradient>
      <radialGradient
        cx={0}
        cy={0}
        gradientTransform="matrix(2.06494 -2.12906 2.0936 2.0305 12.027 2.546)"
        gradientUnits="userSpaceOnUse"
        id="collate-icon-logo_g"
        r={1}>
        <stop stopColor="#AFF" stopOpacity={0.9} />
        <stop offset={1} stopColor="#AFF" stopOpacity={0} />
      </radialGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="collate-icon-logo_d"
        x1={10.181}
        x2={17.566}
        y1={2.867}
        y2={3.737}>
        <stop stopColor="#0EF" />
        <stop offset={0.3} stopColor="#0AF" />
        <stop offset={0.6} stopColor="#42F" />
        <stop offset={1} stopColor="#C4F" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="collate-icon-logo_f"
        x1={10.181}
        x2={17.566}
        y1={2.867}
        y2={3.737}>
        <stop stopColor="#0EF" />
        <stop offset={0.3} stopColor="#0AF" />
        <stop offset={0.6} stopColor="#42F" />
        <stop offset={1} stopColor="#C4F" />
      </linearGradient>
      <filter
        colorInterpolationFilters="sRGB"
        filterUnits="userSpaceOnUse"
        height={10.539}
        id="collate-icon-logo_b"
        width={10.535}
        x={8.613}
        y={-2.027}>
        <feFlood floodOpacity={0} result="BackgroundImageFix" />
        <feBlend in="SourceGraphic" in2="BackgroundImageFix" result="shape" />
        <feGaussianBlur
          result="effect1_foregroundBlur_23601_30553"
          stdDeviation={1}
        />
      </filter>
    </defs>
  </svg>
);
CollateIconLogo.displayName = 'CollateIconLogo';
