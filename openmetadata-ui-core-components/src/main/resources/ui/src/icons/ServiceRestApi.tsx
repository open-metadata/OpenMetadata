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

export const ServiceRestApi: FC<Props> = ({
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
      d="M18 10.773c0 .796-.323 1.518-.845 2.04a2.87 2.87 0 0 1-2.04.845H4.885a2.884 2.884 0 0 1-.543-5.717 2.33 2.33 0 0 1 3.055-2.36 3.846 3.846 0 0 1 7.277 2.307h.441A2.884 2.884 0 0 1 18 10.773"
      fill="#E5E8EF"
    />
    <path
      d="M18 10.772c0 .795-.323 1.518-.846 2.04a2.87 2.87 0 0 1-2.04.845h-1a2.87 2.87 0 0 0 2.04-.845 2.884 2.884 0 0 0-2.04-4.925h-.442q.064-.338.063-.695c0-1.957-1.46-3.57-3.35-3.812a3.843 3.843 0 0 1 4.287 4.507h.443a2.884 2.884 0 0 1 2.884 2.885"
      fill="#CDD4DF"
    />
    <path
      d="M6.913 7.702c-.418.417-.955.557-1.2.315-.243-.245-.103-.783.315-1.2.417-.418.955-.558 1.2-.315.242.245.102.78-.315 1.2"
      fill="#fff"
      opacity={0.28}
    />
    <path d="M14.58 13.578h-1.164v3.753h1.163z" fill="#000" />
    <path
      clipRule="evenodd"
      d="M9.762 13.578h1.929q.631 0 .944.3t.313.854q0 .57-.342.89t-1.045.32h-.636v1.389H9.762zm1.449 1.604h-.286v-.838h.333q.327 0 .446.123a.42.42 0 0 1 .118.3q0 .18-.136.298-.138.117-.475.117m-3.124 1.53H6.774l-.19.619H5.4l1.412-3.753h1.27l1.406 3.753H8.274zm-.655-2.162.41 1.35H7.02z"
      fill="#000"
      fillRule="evenodd"
    />
    <path
      d="M9.657 10.527H7.773v2.276h1.919v-.515H8.48v-.448h1.092v-.464H8.48v-.363h1.177zm.87 1.483-.668.04a.9.9 0 0 0 .254.57q.225.225.805.224.33 0 .548-.095a.75.75 0 0 0 .338-.28.7.7 0 0 0 .121-.403.63.63 0 0 0-.09-.337.7.7 0 0 0-.29-.253q-.2-.101-.662-.201-.185-.04-.234-.084t-.051-.098q0-.075.062-.127t.185-.053q.147 0 .233.07.083.07.11.226l.661-.04q-.044-.356-.271-.518-.23-.163-.666-.163-.355 0-.56.089a.7.7 0 0 0-.306.245.6.6 0 0 0-.102.332q0 .267.198.438.199.172.66.276.284.063.36.133t.077.159a.21.21 0 0 1-.081.164.35.35 0 0 1-.232.07.38.38 0 0 1-.31-.138.5.5 0 0 1-.089-.247m3.641-1.482h-2.14v.563h.718v1.714h.704V11.09h.718z"
      fill="#000"
    />
    <path
      clipRule="evenodd"
      d="M5.4 12.804v-2.277h1.173q.327 0 .499.057a.53.53 0 0 1 .277.207q.106.153.106.37a.64.64 0 0 1-.081.327.6.6 0 0 1-.222.223.8.8 0 0 1-.247.09.7.7 0 0 1 .182.084q.039.03.112.12.072.092.098.143l.342.658h-.795l-.375-.694a.5.5 0 0 0-.127-.176.3.3 0 0 0-.173-.052h-.062v.922H5.4zm1.004-1.352h-.297v-.465h.31q.19 0 .261.06.07.058.07.169.001.075-.043.133a.2.2 0 0 1-.115.071q-.139.031-.186.032"
      fill="#000"
      fillRule="evenodd"
    />
    <path
      d="m17.025 6.268.617-.152V5.34l-.617-.152a2.5 2.5 0 0 0-.334-.805l.329-.544-.55-.55-.543.33a2.5 2.5 0 0 0-.806-.335l-.151-.616h-.777l-.151.616a2.5 2.5 0 0 0-.806.335l-.544-.33-.549.55.33.544a2.5 2.5 0 0 0-.335.805l-.617.152v.776l.617.152a2.5 2.5 0 0 0 .334.805l-.329.544.55.55.543-.33c.243.156.515.27.806.335l.151.616h.777l.151-.616c.291-.064.563-.18.806-.335l.544.33.549-.55-.33-.544a2.5 2.5 0 0 0 .335-.805"
      fill="#27A2DB"
    />
    <path
      d="M14.58 7.427a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 0 0 0 3.4"
      fill="#DAE6FE"
    />
  </svg>
);
ServiceRestApi.displayName = 'ServiceRestApi';
