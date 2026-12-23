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

export const DbtModel: FC<Props> = ({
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
      d="M17.13 2.301a1.7 1.7 0 0 0-.597-.257 1.9 1.9 0 0 0-.666-.026 2.1 2.1 0 0 0-.667.213l-.973.537-.976.536-.976.536-.975.541a2.86 2.86 0 0 1-1.375.39 2.6 2.6 0 0 1-.703-.088 2.8 2.8 0 0 1-.677-.278L7.6 3.891l-.945-.515-.946-.512-.948-.514a1.73 1.73 0 0 0-1.18-.255 1.86 1.86 0 0 0-1.009.502 1.85 1.85 0 0 0-.542.985 1.72 1.72 0 0 0 .21 1.188l.332.607.73 1.334.73 1.334.333.607a2.67 2.67 0 0 1 .286 2.07q-.09.364-.27.69l-.519.97-.52.965-.52.965-.52.966a2.2 2.2 0 0 0-.2.502 1.68 1.68 0 0 0 .284 1.458 1.9 1.9 0 0 0 2.401.548l1.012-.555 1.012-.554 1.011-.556 1.011-.555a5.5 5.5 0 0 1-.839-.742 7.6 7.6 0 0 1-.698-.884 11 11 0 0 1-.586-.97q-.239-.444-.455-.891c.255.476.802.982 1.514 1.49a25 25 0 0 0 2.7 1.618c.98.522 1.988 1.015 2.858 1.452.87.436 1.606.814 2.043 1.102.353.21.773.275 1.173.185.37-.092.704-.298.952-.588.26-.295.43-.659.487-1.048.06-.41-.025-.83-.24-1.186l-.598-1.08-1.31-2.382-1.31-2.381-.59-1.07a7 7 0 0 0-.413-.62 6 6 0 0 0-.476-.556 5 5 0 0 0-.541-.488 5 5 0 0 0-.615-.415c.334.153.674.31 1.007.482q.504.255.98.56.473.304.894.68.426.382.757.847l.54-.985.537-.985.54-.987.538-.985c.177-.297.266-.64.257-.986a1.8 1.8 0 0 0-.095-.508 1.7 1.7 0 0 0-.249-.467 1.7 1.7 0 0 0-.465-.477M4.647 16.096a.705.705 0 0 1-.74.752.746.746 0 1 1-.01-1.49.705.705 0 0 1 .75.738M3.175 3.936a.705.705 0 0 1 .74-.754.705.705 0 0 1 .752.74.705.705 0 0 1-.74.752.705.705 0 0 1-.752-.739m13.646 12.137a.748.748 0 1 1-.753-.739.704.704 0 0 1 .753.74m-5.05-6.34c-.22-.36-.582-.5-1.018-.496a1.49 1.49 0 0 0-1 2.548 1.777 1.777 0 0 1-1.537-2.012c.14-.944 1.079-1.677 2.022-1.544.798.135 1.454.707 1.532 1.504m5.101-5.86a.747.747 0 0 1-1.492.012.747.747 0 0 1 1.492-.013"
      fill="#FF694B"
    />
  </svg>
);
DbtModel.displayName = 'DbtModel';
