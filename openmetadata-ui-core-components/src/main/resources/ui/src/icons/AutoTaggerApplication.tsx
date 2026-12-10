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

export const AutoTaggerApplication: FC<Props> = ({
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
    <g clipPath="url(#auto-tagger-application_a)">
      <g clipPath="url(#auto-tagger-application_b)">
        <path
          clipRule="evenodd"
          d="M0 17.647c0-.103.13-.186.292-.186h19.186c.161 0 .292.083.292.186 0 .104-.13.187-.292.187H.292c-.161 0-.292-.084-.292-.187"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M.373 3.378c0-.668.54-1.21 1.206-1.21H18.19c.666 0 1.206.542 1.206 1.21V14.76c0 .668-.54 1.21-1.206 1.21H1.58a1.21 1.21 0 0 1-1.206-1.21z"
          fill="#E9E9E9"
        />
        <path
          clipRule="evenodd"
          d="M18.191 2.75H1.58a.626.626 0 0 0-.625.628V14.76c0 .346.28.627.625.627h16.61c.345 0 .625-.28.625-.627V3.378a.626.626 0 0 0-.625-.627M1.58 2.169c-.666 0-1.206.542-1.206 1.21V14.76c0 .668.54 1.21 1.206 1.21h16.61c.666 0 1.206-.542 1.206-1.21V3.378c0-.668-.54-1.21-1.206-1.21z"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          clipRule="evenodd"
          d="m7.769 5.523 4.233 4.152 4.055-3.977.356.349-4.411 4.326-4.233-4.151-4.056 3.976-.356-.349z"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M4.85 9.627a1.12 1.12 0 1 1-2.239 0 1.12 1.12 0 0 1 2.238 0"
          fill="#48CA9E"
        />
        <path
          clipRule="evenodd"
          d="M3.73 10.29a.663.663 0 1 0 0-1.326.663.663 0 0 0 0 1.326m0 .456a1.12 1.12 0 1 0 0-2.238 1.12 1.12 0 0 0 0 2.238"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M8.953 5.896a1.119 1.119 0 1 1-2.238 0 1.119 1.119 0 0 1 2.238 0"
          fill="#FFBF31"
        />
        <path
          clipRule="evenodd"
          d="M7.834 6.56a.663.663 0 1 0 0-1.327.663.663 0 0 0 0 1.327m0 .455a1.119 1.119 0 1 0 0-2.238 1.119 1.119 0 0 0 0 2.238"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M13.057 9.627a1.12 1.12 0 1 1-2.239 0 1.12 1.12 0 0 1 2.239 0"
          fill="#E33F65"
        />
        <path
          clipRule="evenodd"
          d="M11.937 10.29a.663.663 0 1 0 0-1.326.663.663 0 0 0 0 1.326m0 .456a1.12 1.12 0 1 0 0-2.238 1.12 1.12 0 0 0 0 2.238"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M17.158 5.896a1.119 1.119 0 1 1-2.238 0 1.119 1.119 0 0 1 2.238 0"
          fill="#60B7FE"
        />
        <path
          clipRule="evenodd"
          d="M16.039 6.56a.663.663 0 1 0 0-1.327.663.663 0 0 0 0 1.327m0 .455a1.119 1.119 0 1 0 0-2.238 1.119 1.119 0 0 0 0 2.238"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M2.984 13.778c0-.026.02-.048.044-.048h1.778c.024 0 .043.022.043.048v3.635c0 .026-.019.048-.043.048H3.028c-.024 0-.044-.021-.044-.048z"
          fill="#48CA9E"
        />
        <path
          clipRule="evenodd"
          d="M3.141 13.36h1.552c.292 0 .53.267.53.596v3.283c0 .33-.238.597-.53.597H3.14c-.292 0-.53-.268-.53-.597v-3.283c0-.33.238-.597.53-.597m0 .554c-.02 0-.038.019-.038.042v3.283c0 .023.017.042.038.042h1.552c.02 0 .038-.019.038-.042v-3.283c0-.023-.017-.042-.038-.042z"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M6.715 9.676c0-.026.023-.047.052-.047H8.9c.029 0 .052.021.052.047v7.739c0 .026-.023.047-.052.047H6.767c-.029 0-.052-.02-.052-.047z"
          fill="#FFBF31"
        />
        <path
          clipRule="evenodd"
          d="M6.947 9.254H8.72c.335 0 .606.28.606.626v7.328a.616.616 0 0 1-.606.625H6.947a.616.616 0 0 1-.605-.625V9.88c0-.346.27-.626.605-.626m0 .58a.044.044 0 0 0-.043.046v7.328c0 .024.02.044.043.044H8.72c.024 0 .044-.02.044-.044V9.88a.044.044 0 0 0-.044-.045z"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M10.818 12.663a.05.05 0 0 1 .052-.05h2.134a.05.05 0 0 1 .053.05v4.75a.05.05 0 0 1-.053.05H10.87a.05.05 0 0 1-.052-.05z"
          fill="#E33F65"
        />
        <path
          clipRule="evenodd"
          d="M11.05 12.238h1.774a.62.62 0 0 1 .605.632v4.332a.62.62 0 0 1-.605.631H11.05a.62.62 0 0 1-.606-.631V12.87a.62.62 0 0 1 .606-.632m0 .587a.044.044 0 0 0-.043.045v4.332c0 .025.02.045.044.045h1.773c.024 0 .043-.02.043-.045V12.87a.044.044 0 0 0-.043-.045z"
          fill="#000"
          fillRule="evenodd"
        />
        <path
          d="M14.92 8.93c0-.026.027-.047.06-.047h2.49c.034 0 .061.02.061.047v8.485c0 .026-.027.047-.06.047h-2.49c-.034 0-.061-.02-.061-.047z"
          fill="#60B7FE"
        />
        <path
          clipRule="evenodd"
          d="M15.228 8.508h1.995c.376 0 .681.28.681.624v8.077c0 .345-.305.624-.681.624h-1.995c-.376 0-.681-.28-.681-.624V9.132c0-.344.305-.624.681-.624m0 .58c-.027 0-.049.02-.049.044v8.077c0 .024.022.044.049.044h1.995c.027 0 .049-.02.049-.044V9.132c0-.024-.022-.044-.05-.044z"
          fill="#000"
          fillRule="evenodd"
        />
      </g>
    </g>
    <defs>
      <clipPath id="auto-tagger-application_a">
        <path d="M0 0h20v20H0z" fill="#fff" />
      </clipPath>
      <clipPath id="auto-tagger-application_b">
        <path d="M0 2.168h20v15.667H0z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
AutoTaggerApplication.displayName = 'AutoTaggerApplication';
