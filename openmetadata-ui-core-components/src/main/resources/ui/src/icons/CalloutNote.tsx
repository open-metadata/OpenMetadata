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

export const CalloutNote: FC<Props> = ({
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
      id="callout-note_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M17.193 2H2.807v16h14.386z" fill="#fff" />
    </mask>
    <g mask="url(#callout-note_a)">
      <path
        d="M3.507 18h10.924a.7.7 0 0 0 .701-.7V5.603l-1.119-1.802L10.845 2H3.507c-.388 0-.7.312-.7.7v14.605c0 .383.312.7.7.7z"
        fill="#E8EDED"
      />
      <path
        d="M12.693 7.855h-7.45a.33.33 0 1 1 0-.66h7.45a.33.33 0 1 1 0 .66m0 2.325h-7.45a.33.33 0 1 1 0-.66h7.45a.33.33 0 1 1 0 .66m0 2.327h-7.45a.33.33 0 1 1 0-.66h7.45a.33.33 0 1 1 0 .66m-3.639 2.324H5.238a.33.33 0 1 1 0-.66h3.816a.33.33 0 1 1 0 .66"
        fill="#B3B9BA"
      />
      <path
        d="M15.125 5.604h-3.71a.42.42 0 0 1-.424-.424V3.366C10.991 2.612 10.38 2 9.625 2h1.896a3.604 3.604 0 0 1 3.604 3.604"
        fill="#D2D8D8"
      />
      <path
        d="m8.73 13.637-.966 2.65a.396.396 0 0 0 .507.506l2.65-.966-.619-1.572z"
        fill="#FCE3C0"
      />
      <path
        d="m13.324 9.05-3.657 3.658-.707.706-.224.224c.183.183.006.36.189.542.182.183.359.006.542.188.182.183.005.36.188.542s.36.006.542.189c.182.182.006.359.188.541.183.183.36.006.542.189l.224-.224.706-.707 3.657-3.657z"
        fill="#FFCA28"
      />
      <path
        d="m13.324 9.049-3.657 3.657-.707.707-.224.223c.183.183.006.36.189.542.182.183.359.006.542.188l4.593-4.593-.73-.73z"
        fill="#FFD95F"
      />
      <path
        d="M10.197 15.103c.183.183.006.36.189.542.182.182.359.006.542.188l.223-.223.707-.707 3.657-3.657-.73-.73-4.594 4.593z"
        fill="#FFB229"
      />
      <path
        d="M16.623 10.195 14.37 7.942a.19.19 0 0 0-.267 0l-.808.808a.19.19 0 0 0 0 .266l2.253 2.253a.19.19 0 0 0 .267 0l.807-.808a.19.19 0 0 0 0-.266"
        fill="#E5EAEA"
      />
      <path
        d="m15.629 7.541 1.403 1.403a.563.563 0 0 1 0 .792l-.437.437-2.19-2.19.437-.438a.563.563 0 0 1 .79 0z"
        fill="#FF5E5A"
      />
      <path d="m16.814 9.936-2.19-2.19-.226.225 2.19 2.19z" fill="#E23B3B" />
      <path
        d="m8.017 15.602-.247.683a.396.396 0 0 0 .506.506l.684-.247z"
        fill="#434849"
      />
    </g>
  </svg>
);
CalloutNote.displayName = 'CalloutNote';
