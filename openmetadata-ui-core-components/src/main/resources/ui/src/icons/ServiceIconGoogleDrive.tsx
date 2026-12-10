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

export const ServiceIconGoogleDrive: FC<Props> = ({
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
      d="m3.21 15.105.705 1.219c.147.256.358.458.605.604l2.52-4.362H2c0 .284.073.569.22.825z"
      fill="#0066DA"
    />
    <path
      d="M10 7.432 7.48 3.07a1.66 1.66 0 0 0-.605.605L2.22 11.74a1.66 1.66 0 0 0-.22.825h5.04z"
      fill="#00AC47"
    />
    <path
      d="M15.48 16.928c.247-.146.458-.348.604-.604l.294-.504 1.402-2.429c.146-.256.22-.54.22-.825h-5.041l1.072 2.108z"
      fill="#EA4335"
    />
    <path
      d="m10 7.434 2.52-4.362a1.6 1.6 0 0 0-.824-.22h-3.39c-.294 0-.578.082-.826.22z"
      fill="#00832D"
    />
    <path
      d="M12.96 12.566H7.04l-2.52 4.362c.247.147.531.22.824.22h9.31c.294 0 .578-.082.826-.22z"
      fill="#2684FC"
    />
    <path
      d="m15.453 7.707-2.328-4.032a1.66 1.66 0 0 0-.605-.605L10 7.432l2.96 5.132h5.03a1.66 1.66 0 0 0-.219-.825z"
      fill="#FFBA00"
    />
  </svg>
);
ServiceIconGoogleDrive.displayName = 'ServiceIconGoogleDrive';
