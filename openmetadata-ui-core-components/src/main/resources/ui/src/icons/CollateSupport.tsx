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

export const CollateSupport: FC<Props> = ({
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
    <path d="M2 16.5h16" stroke="#757575" strokeWidth={0.5} />
    <path
      d="M9.285 14.388v1.021h.817v-1.225c.6-.763.477-1.09 0-1.43l-.068.68h-.75l-.067-.68c-.6.436-.409 1.021.068 1.634"
      fill="#2196F3"
    />
    <path
      d="M10.28 12.677c-.052-.042-.082-.054-.135-.052a.22.22 0 0 0-.18.134 1.4 1.4 0 0 0-.012.255c0 .122-.002.233-.004.246a.16.16 0 0 1-.085.093 2 2 0 0 1-.2.015c-.195.007-.216.002-.257-.052-.023-.028-.024-.037-.03-.277-.005-.269-.008-.278-.066-.332a.3.3 0 0 0-.064-.04.22.22 0 0 0-.164.017.96.96 0 0 0-.233 1.247c.044.073.073.107.18.216.165.167.169.18.169.566 0 .645.002.7.02.723.049.068.141.06.178-.015.01-.02.013-.14.011-.513a11 11 0 0 0-.01-.533.7.7 0 0 0-.07-.202.7.7 0 0 0-.138-.162 1.3 1.3 0 0 1-.144-.162.74.74 0 0 1-.088-.636.7.7 0 0 1 .13-.246c.083-.108.08-.113.082.125.001.185.004.216.022.262.028.07.074.13.129.166.077.05.125.06.31.057.174-.003.228-.007.282-.024a.36.36 0 0 0 .232-.239c.017-.052.02-.087.018-.262l-.003-.202.047.044a.73.73 0 0 1 .188.683c-.037.155-.08.23-.218.38-.054.059-.109.12-.12.137a.64.64 0 0 0-.103.297c-.007.106-.002.97.007.997.022.074.116.094.17.036a.1.1 0 0 0 .026-.042c.003-.01.004-.237.003-.505 0-.307.003-.504.01-.532.022-.09.046-.128.165-.257a.95.95 0 0 0 .183-1.123.9.9 0 0 0-.238-.288"
      fill="#757575"
    />
    <path
      d="M7.516 7.309v.946a2.16 2.16 0 0 0 3.703 1.51l.028-.029c.401-.41.626-.962.626-1.536v-.89m-4.767-.412-.023.015a.867.867 0 0 0 .207 1.545l.224.074"
      stroke="#757575"
      strokeLinecap="round"
      strokeWidth={0.5}
    />
    <path
      d="M8.333 10.102c.068.408.109 1.239-.272 1.293m2.904-1.293c-.069.408-.11 1.239.272 1.293m-6.445 4.083c-.068-.567-.055-1.851.544-2.45m9.259 2.45c.069-.567.055-1.851-.544-2.45"
      stroke="#757575"
      strokeLinecap="round"
      strokeWidth={0.5}
    />
    <path
      d="m5.473 12.005.205 3.54h8.102c.068-1.112.204-3.417.204-3.744s-.318-.454-.477-.477H5.882c-.381 0-.431.454-.409.681Z"
      stroke="#757575"
      strokeLinecap="round"
      strokeWidth={0.5}
    />
    <path
      d="M4.791 15.613h9.805a.409.409 0 0 1 0 .817H4.79a.409.409 0 0 1 0-.817Z"
      stroke="#757575"
      strokeWidth={0.5}
    />
    <path
      d="m12.282 6.898.022.015a.867.867 0 0 1-.207 1.545l-.224.074"
      stroke="#757575"
      strokeLinecap="round"
      strokeWidth={0.5}
    />
    <path
      d="M11.26 8.941h-.681a.34.34 0 0 0 0 .681h.68a.34.34 0 0 0 0-.68Z"
      fill="#2196F3"
      fillOpacity={0.6}
      stroke="#757575"
      strokeWidth={0.5}
    />
    <path
      d="m7.256 7.108.176.068c.25.096.52-.089.52-.357v-.792c0-.248.234-.431.475-.37l1.356.338q.076.02.153.007l1.182-.19a.382.382 0 0 1 .443.378v.604a.374.374 0 1 0 .749 0V5.492a.38.38 0 0 0-.2-.336l-.482-.263a.4.4 0 0 1-.115-.096l-.382-.478a.38.38 0 0 0-.299-.143h-2.68a.4.4 0 0 0-.125.022c-1.095.43-1.139 1.828-1 2.64.021.124.11.225.229.27Zm6.957-.598c-.004.398-.017.979-.006 1.114.001.022.014.016.026-.004l.595-.924.5-.777a.38.38 0 0 1 .321-.176h1.656a.383.383 0 0 0 .382-.383V3.88a.383.383 0 0 0-.382-.383h-3.66a.383.383 0 0 0-.383.383v1.64c0 .137.073.264.192.332l.568.324c.12.069.193.195.191.332Zm-1.66 1.822c0 .564-.458 1.021-1.022 1.021"
      stroke="#757575"
      strokeLinecap="round"
      strokeWidth={0.5}
    />
    <path
      d="M14.24 4.313h.681m.466-.051h1.53m-2.677.765h2.678"
      stroke="#2196F3"
      strokeLinecap="round"
      strokeOpacity={0.4}
      strokeWidth={0.5}
    />
  </svg>
);
CollateSupport.displayName = 'CollateSupport';
