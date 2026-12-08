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

export const BotProfile: FC<Props> = ({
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
    <g clipPath="url(#bot-profile_a)">
      <path
        d="M17.778 0H2.222A2.22 2.22 0 0 0 0 2.222v15.556C0 19.005.995 20 2.222 20h15.556A2.22 2.22 0 0 0 20 17.778V2.222A2.22 2.22 0 0 0 17.778 0"
        fill="#E4ADA8"
      />
      <path
        d="M11.247 11.613H9.394l-.307.887h-.98l1.674-4.66h1.086l1.674 4.66h-.987zm-.253-.746-.673-1.947-.674 1.947z"
        fill="#37352F"
      />
      <mask
        height={20}
        id="bot-profile_b"
        mask-type="alpha"
        maskUnits="userSpaceOnUse"
        width={20}
        x={0}
        y={0}>
        <path
          d="M17.778 0H2.222A2.22 2.22 0 0 0 0 2.222v15.556C0 19.005.995 20 2.222 20h15.556A2.22 2.22 0 0 0 20 17.778V2.222A2.22 2.22 0 0 0 17.778 0"
          fill="#1B2853"
        />
      </mask>
      <g mask="url(#bot-profile_b)">
        <path
          d="M17.778 0H2.222A2.22 2.22 0 0 0 0 2.222v15.556C0 19.005.995 20 2.222 20h15.556A2.22 2.22 0 0 0 20 17.778V2.222A2.22 2.22 0 0 0 17.778 0"
          fill="#1B2853"
        />
        <path
          d="M14.093 7.85a.205.205 0 0 1-.103-.381l8.037-4.64a.34.34 0 0 0 .17-.295.34.34 0 0 0-.17-.295L20.15 1.155a.74.74 0 0 1-.375-.65c0-.271.14-.514.375-.65l5.474-3.16a.204.204 0 0 1 .264.302.2.2 0 0 1-.06.052L20.355.21a.34.34 0 0 0-.17.295c0 .123.063.233.17.295l1.877 1.084a.74.74 0 0 1 .375.65c0 .27-.14.514-.375.65l-8.036 4.64a.2.2 0 0 1-.102.027"
          fill="#E1E5EE"
        />
        <g filter="url(#bot-profile_c)">
          <path
            d="M6.911 16.584a1.7 1.7 0 0 1-.8-.197l-2.34-1.428 1.784-1.072 4.167 2.5c.104.06.707.246.833.278zm-3.574-1.876L.84 13.173c-.456-.264-.459-.69-.007-.953l2.572-1.11v1.668c0 .174.254.144.484.276l1.389.555z"
            fill="#000"
            fillOpacity={0.36}
          />
        </g>
        <path
          d="M3.334 12.558V9.44l6.658 3.995a.56.56 0 0 0 .572 0l6.659-3.995v2.84a.56.56 0 0 1-.26.47l-6.114 3.833a1.11 1.11 0 0 1-1.152.017l-6.089-3.564a.56.56 0 0 1-.274-.48Z"
          fill="url(#bot-profile_d)"
          stroke="#000"
          strokeWidth={0.01}
        />
        <path
          d="M7.582 9.126a.2.2 0 0 1-.109-.03L-10.447-1.25a.217.217 0 0 1 .218-.376L7.69 8.72a.217.217 0 0 1-.11.406"
          fill="#E1E5EE"
        />
        <path
          d="M10.012 12.663v-.022h-.18v-.022h-.069v-.023h-.067v-.023h-.068v-.022h-.045v-.023h-.045v-.023h-.046v-.022H9.47v-.023h-.045v-.022H9.38v-.023h-.044v-.022h-.023v-.023h-.045v-.022h-.045v-.023h-.046v-.023h-.022v-.022h-.046v-.023h-.044v-.023H9.04v-.022h-.045v-.023H8.95v-.022h-.045v-.023h-.023v-.022h-.045v-.023h-.046v-.022h-.045v-.023h-.022v-.022H8.68v-.023h-.046v-.023H8.59v-.022h-.022v-.023H8.52v-.023h-.044v-.022h-.024v-.023H8.41v-.022h-.046v-.023h-.045v-.022h-.022v-.023H8.25v-.022h-.046v-.023H8.16v-.023h-.022v-.022h-.046v-.023h-.045v-.022h-.022v-.024h-.046v-.022h-.045v-.022h-.045v-.023h-.022v-.023H7.82v-.022h-.045v-.023H7.73v-.022h-.023v-.023h-.045v-.023h-.045v-.022h-.045v-.022H7.55v-.023h-.044v-.023H7.46v-.022h-.022v-.023h-.046v-.023h-.045v-.022h-.045v-.023H7.28v-.023h-.046v-.022h-.045v-.023h-.045v-.022h-.022v-.023h-.045v-.022H7.03v-.023h-.044v-.023h-.024v-.022h-.044v-.022h-.046v-.023H6.85v-.023h-.045v-.022H6.76v-.023h-.046v-.023h-.022v-.022h-.046v-.023h-.045v-.022h-.044v-.023h-.022v-.022h-.046v-.023h-.046v-.022H6.4v-.023h-.023v-.023h-.045v-.022h-.045v-.023h-.023v-.023h-.045v-.022h-.045v-.023h-.046v-.022h-.022v-.023H6.06v-.023h-.045v-.022H5.97v-.023h-.022v-.022h-.045v-.023h-.046v-.022h-.022v-.023h-.046v-.022h-.044v-.023h-.046v-.023h-.022v-.022h-.045v-.023h-.045v-.023H5.54v-.022h-.022v-.023h-.046v-.022h-.044v-.023h-.046v-.023H5.36v-.023h-.046v-.022H5.27v-.023h-.022v-.022H5.2v-.023h-.045v-.023H5.11v-.022h-.023V9.93h-.045v-.022h-.045v-.023h-.046v-.023H4.93V9.84h-.045v-.022h-.023v-.023h-.045v-.023h-.022V9.75h-.023v-.023H4.75v-.023h-.022V9.66h-.022v-.045h-.023V9.57H4.66v-.113h-.022v-.022h.022V9.32h.022v-.045h.023V9.23h.022v-.022h.023v-.023h.023v-.022h.022V9.14h.023v-.023h.022v-.022h.045v-.023h.023V9.05h.045v-.022h.046v-.023h.022v-.022h.046V8.96h.044v-.022h.023v-.023h.045v-.022h.045V8.87h.046v-.022h.022v-.024h.045v-.022h.046V8.78h.045v-.024h.022v-.022h.046v-.022h.045v-.023h.022v-.023h.045v-.022h.046V8.62h.044v-.022h.024v-.023h.044v-.022h.046V8.53h.022v-.022h.045v-.023h.045v-.022h.046v-.024h.022v-.022h.046v-.022h.045v-.023h.045v-.023h.022v-.022h.045v-.023h.046v-.022h.022v-.023h.045v-.023h.046v-.022h.045v-.022h.022v-.023h.046v-.023h.045v-.022h.022V8.1h.045v-.023h.046v-.022h.045v-.023h.022V8.01h.046v-.022h.045v-.023h.022v-.022h.045V7.92h.046v-.022h.045v-.023h.022v-.023h.046V7.83h.045v-.022h.045v-.023h.023v-.023h.045V7.74h.045v-.023h.022v-.023h.046v-.022h.044V7.65h.046v-.022h.022v-.023h.046v-.022h.045V7.56h.022v-.022h.046v-.023h.045V7.49h.045v-.022h.022v-.023h.046v-.023h.045V7.4h.045v-.023h.023v-.022h.045v-.023h.045V7.31h.023v-.022h.044v-.023h.046v-.023h.045V7.22h.023v-.023h.045v-.023h.045v-.022h.022V7.13h.046v-.022h.045v-.023h.045v-.022h.022V7.04h.046v-.022h.045v-.023h.023v-.023h.045V6.95h.045v-.023h.045v-.023h.022v-.022h.046V6.86h.045v-.022h.046v-.023h.022v-.022h.045V6.77h.045v-.023h.023v-.022h.045v-.022h.045v-.024h.045v-.022h.023v-.022h.045V6.61h.045v-.022h.023v-.022h.045v-.023h.045V6.52h.045v-.022h.023v-.023h.045v-.022h.046V6.43h.022v-.022h.045v-.023h.045v-.022h.045V6.34h.068v-.022h.068v-.024h.068v-.022h.158V6.25h.203v-.023h.067v.022h.204v.023h.158v.022h.068v.023h.068v.022h.068v.023h.045v.023h.045v.022h.022v.023h.045v.023h.046v.022h.044v.023h.024v.022h.044v.023h.046v.022h.045v.023h.022v.022h.045v.023h.046v.022h.045v.023h.022v.023h.046v.022h.045v.023h.022v.023h.046v.022h.045v.023h.044v.023h.023v.022h.046v.023h.045v.022h.045v.023h.023v.022h.045v.023h.045v.022h.045v.023h.022v.022H12v.024h.045v.022h.022v.022h.046v.023h.045v.023h.045v.022h.023v.023h.045v.022h.045v.023h.045v.022h.023v.023h.045v.022h.045v.023h.023v.023h.045v.022h.045v.023h.045v.023h.022v.022h.046v.023h.046v.023h.044v.022h.023v.023h.045v.022h.045v.023h.045v.022h.023v.023h.045v.023h.046v.022h.022v.022h.045v.024h.045v.022h.045v.022h.023v.023h.045v.023h.045v.022h.046v.023h.022v.022h.046v.023h.044v.022h.045v.023h.023v.022h.045v.023h.046v.023h.022v.022h.046v.023h.044v.023h.046V8.1h.022v.023h.045v.022h.045v.023h.046v.023h.022v.022h.046v.023h.045v.022h.045v.023h.023v.022h.045v.023h.045v.022h.022v.023h.046v.023h.044v.022h.046v.023h.022v.023h.046v.022h.045v.023h.045v.022h.022v.023h.046v.022h.045v.023h.022v.022h.046v.023h.045v.022h.045v.024h.023v.022h.044v.022h.046v.023h.045v.023h.022V8.8h.046v.023h.045v.023h.045v.022h.023v.023h.045v.022h.045v.023h.022v.022h.046v.023h.045v.022h.045v.023h.023v.023h.045v.022h.045v.023h.022v.023h.023v.022h.022v.023h.023v.022h.023v.023h.022v.022h.023v.023h.023v.045h.022v.068h.023v.18h-.022v.068h-.023v.046h-.022v.022h-.023v.022h-.022v.024h-.024v.022h-.022v.022h-.022v.023h-.024v.023h-.022v.022h-.045v.023h-.045v.022h-.023v.023h-.045v.022h-.045v.023h-.045v.022h-.023v.023h-.045v.023h-.045v.022h-.023v.023h-.045v.023h-.045v.022h-.045v.023h-.022v.023h-.046v.022h-.045v.023h-.044v.022h-.023v.023h-.046v.022h-.045v.023h-.022v.023h-.046v.022h-.044v.022h-.046v.024h-.022v.022h-.046v.022h-.044v.024h-.023v.022h-.046v.022h-.045v.023h-.045v.022h-.022v.023h-.045v.022h-.046v.023h-.022v.022h-.046v.023h-.045v.023h-.045v.022h-.022v.023h-.046v.023h-.045v.022h-.045v.023h-.023v.022h-.044v.023h-.046v.023h-.022v.022h-.046v.023h-.045v.022h-.045v.023h-.022v.022h-.046v.023h-.044v.022h-.024v.023h-.044v.023h-.046v.022h-.045v.023h-.023v.023h-.044v.022h-.046v.023h-.045v.022h-.022v.023h-.046v.023h-.045v.022h-.023v.023h-.045v.022h-.045v.023h-.045v.023h-.023v.022h-.044v.022h-.046v.023h-.022v.023h-.046v.022h-.045v.023h-.045v.023h-.022v.022h-.046v.023h-.045v.022h-.022v.023h-.046v.022h-.045v.023h-.045v.022h-.023v.023h-.045v.023h-.045v.022h-.045v.023h-.022v.023h-.046v.022h-.045v.023h-.023v.022h-.045v.023h-.045v.023h-.045v.022h-.023v.023h-.045v.022h-.045v.023h-.022v.022h-.046v.023h-.045v.022h-.045v.023h-.023v.023h-.045v.022h-.045v.023h-.045v.023h-.023v.022h-.045v.023h-.046v.022h-.022v.023h-.045v.022h-.045v.023h-.045v.022h-.022v.023h-.046v.022h-.045v.024h-.023v.022h-.045v.022h-.045v.024h-.045v.022h-.023v.022h-.045v.023h-.045v.022h-.046v.023h-.067v.022h-.068v.023H10.6v.022h-.18v.023"
          fill="url(#bot-profile_e)"
        />
        <path
          d="M14.768 12.745c0 .436-.354.995-.79 1.246-.437.252-.79.103-.79-.334 0-.436.353-.994.79-1.246.436-.251.79-.102.79.334"
          fill="#AFB4BE"
        />
        <path
          d="M5.662 12.687c0 .436.353.994.79 1.245.436.252.79.103.79-.333 0-.437-.354-.995-.79-1.246-.437-.252-.79-.102-.79.333"
          fill="#959FB3"
        />
        <path
          d="M10 5.324a.39.39 0 0 1 .391-.003l6.63 3.783a.39.39 0 0 1 .003.675l-6.635 3.845a.39.39 0 0 1-.39 0L3.527 9.866a.39.39 0 0 1-.004-.67z"
          fill="#FDFAF5"
        />
        <path
          d="M10.205 5.964a.39.39 0 0 1 .386.003l5.334 3.104a.39.39 0 0 1 0 .672l-5.452 3.194a.39.39 0 0 1-.392.001L4.618 9.782a.389.389 0 0 1 .004-.676z"
          fill="url(#bot-profile_f)"
        />
        <path
          d="M4.445 0h11.667v9.407a.39.39 0 0 1-.192.336l-5.446 3.198a.39.39 0 0 1-.392.001L4.64 9.792a.39.39 0 0 1-.194-.338z"
          fill="url(#bot-profile_g)"
          opacity={0.72}
        />
        <g filter="url(#bot-profile_h)" opacity={0.5}>
          <path
            d="M10.278 11.11c1.534 0 2.778-.745 2.778-1.666s-1.244-1.667-2.778-1.667S7.5 8.524 7.5 9.444s1.244 1.667 2.778 1.667"
            fill="#000"
          />
        </g>
        <path
          d="M7.39 4.758v4.05c.013.795 1.304 1.437 2.894 1.437s2.881-.642 2.894-1.436V4.758c-.013.794-1.304 1.435-2.894 1.435s-2.881-.641-2.893-1.435"
          fill="url(#bot-profile_i)"
        />
        <path
          clipRule="evenodd"
          d="M10.284 6.19c1.598 0 2.894-.647 2.894-1.446 0-.8-1.296-1.447-2.894-1.447s-2.893.648-2.893 1.447S8.686 6.19 10.284 6.19m.012-.705c.799 0 1.446-.324 1.446-.724s-.648-.724-1.446-.724c-.8 0-1.447.324-1.447.724s.648.724 1.447.724"
          fill="#8D6AF1"
          fillRule="evenodd"
        />
        <g filter="url(#bot-profile_j)" opacity={0.1}>
          <path
            d="M4.445 0h11.667v9.407a.39.39 0 0 1-.192.336l-5.446 3.198a.39.39 0 0 1-.392.001L4.64 9.792a.39.39 0 0 1-.194-.338z"
            fill="url(#bot-profile_k)"
          />
        </g>
        <path
          d="M10.27 5.492c.843 0 1.525-.326 1.525-.729s-.682-.728-1.524-.728-1.525.326-1.525.728c0 .403.683.729 1.524.729m-.911 2.672V9.29a.056.056 0 0 1-.083.048l-.861-.492a.06.06 0 0 1-.028-.048V6.475a.056.056 0 0 1 .084-.048l1.774 1.078a.06.06 0 0 0 .057 0l1.82-1.08a.056.056 0 0 1 .077.02.1.1 0 0 1 .007.029v2.369a.06.06 0 0 1-.03.049l-.86.45a.06.06 0 0 1-.055-.001.06.06 0 0 1-.026-.047V8.16a.056.056 0 0 0-.084-.048l-.85.48a.06.06 0 0 1-.055 0l-.803-.477a.056.056 0 0 0-.083.048z"
          fill="#fff"
        />
        <path
          d="M15.901 33.333a.2.2 0 0 1-.109-.029L6.12 27.72a1.8 1.8 0 0 1-.908-1.572 1.8 1.8 0 0 1 .908-1.574l3.242-1.871a.75.75 0 0 0 .378-.654.75.75 0 0 0-.378-.652l-6.424-3.71a1.57 1.57 0 0 1-.793-1.373c0-.573.296-1.087.793-1.373l3.331-1.924a.218.218 0 0 1 .324.16.22.22 0 0 1-.107.216l-3.33 1.924a1.14 1.14 0 0 0-.576.998c0 .416.215.788.576.997L9.58 21.02c.372.215.595.6.595 1.03s-.223.813-.595 1.028l-3.242 1.873a1.37 1.37 0 0 0-.69 1.196c0 .5.258.947.69 1.196l9.672 5.585a.217.217 0 0 1-.108.406m20.042-14.039a.2.2 0 0 1-.108-.03l-9.714-5.607a2.23 2.23 0 0 0-2.226 0L20.532 15.6a2.85 2.85 0 0 1-2.84 0l-3.822-2.207a.217.217 0 1 1 .217-.377l3.823 2.207a2.42 2.42 0 0 0 2.405 0l3.363-1.942a2.67 2.67 0 0 1 2.662 0l9.713 5.608a.217.217 0 0 1-.109.406"
          fill="#E1E5EE"
        />
      </g>
    </g>
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_d"
        x1={11.112}
        x2={3.334}
        y1={16.386}
        y2={11.941}>
        <stop stopColor="#CACBCD" />
        <stop offset={0.203} stopColor="#BFC6CE" />
        <stop offset={1} stopColor="#A1A8AF" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_e"
        x1={10.198}
        x2={10.198}
        y1={6.247}
        y2={12.663}>
        <stop stopColor="#415DB4" />
        <stop offset={1} stopColor="#61C9F4" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_f"
        x1={15.844}
        x2={6.623}
        y1={9.441}
        y2={8.059}>
        <stop stopColor="#37187A" />
        <stop offset={1} stopColor="#190541" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_g"
        x1={10.271}
        x2={10.271}
        y1={-4.444}
        y2={9.614}>
        <stop offset={0.026} stopColor="#fff" stopOpacity={0} />
        <stop offset={1} stopColor="#AA88F3" stopOpacity={0.49} />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_i"
        x1={10.284}
        x2={10.284}
        y1={5.383}
        y2={10.245}>
        <stop stopColor="#35198E" />
        <stop offset={1} stopColor="#8D6AF1" />
      </linearGradient>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="bot-profile_k"
        x1={10.271}
        x2={10.271}
        y1={-4.444}
        y2={9.614}>
        <stop offset={0.026} stopColor="#fff" stopOpacity={0} />
        <stop offset={1} stopColor="#AA88F3" stopOpacity={0.49} />
      </linearGradient>
      <filter
        colorInterpolationFilters="sRGB"
        filterUnits="userSpaceOnUse"
        height={6.555}
        id="bot-profile_c"
        width={11.059}
        x={-0.004}
        y={10.609}>
        <feFlood floodOpacity={0} result="BackgroundImageFix" />
        <feBlend in="SourceGraphic" in2="BackgroundImageFix" result="shape" />
        <feGaussianBlur
          result="effect1_foregroundBlur_23601_30705"
          stdDeviation={0.25}
        />
      </filter>
      <filter
        colorInterpolationFilters="sRGB"
        filterUnits="userSpaceOnUse"
        height={6.332}
        id="bot-profile_h"
        width={8.555}
        x={6}
        y={6.277}>
        <feFlood floodOpacity={0} result="BackgroundImageFix" />
        <feBlend in="SourceGraphic" in2="BackgroundImageFix" result="shape" />
        <feGaussianBlur
          result="effect1_foregroundBlur_23601_30705"
          stdDeviation={0.75}
        />
      </filter>
      <filter
        colorInterpolationFilters="sRGB"
        filterUnits="userSpaceOnUse"
        height={12.996}
        id="bot-profile_j"
        width={11.666}
        x={4.445}
        y={0}>
        <feFlood floodOpacity={0} result="BackgroundImageFix" />
        <feBlend in="SourceGraphic" in2="BackgroundImageFix" result="shape" />
        <feColorMatrix
          in="SourceAlpha"
          result="hardAlpha"
          values="0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 127 0"
        />
        <feOffset />
        <feGaussianBlur stdDeviation={2} />
        <feComposite in2="hardAlpha" k2={-1} k3={1} operator="arithmetic" />
        <feColorMatrix values="0 0 0 0 1 0 0 0 0 1 0 0 0 0 1 0 0 0 1 0" />
        <feBlend in2="shape" result="effect1_innerShadow_23601_30705" />
      </filter>
      <clipPath id="bot-profile_a">
        <path d="M0 0h20v20H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
BotProfile.displayName = 'BotProfile';
