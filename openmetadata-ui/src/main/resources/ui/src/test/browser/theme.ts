/*
 *  Copyright 2026 Collate.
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
export const isDark = () =>
  document.documentElement.classList.contains('dark-mode');

/**
 * Luminance of the first opaque background behind `element`: the surface the
 * content is painted on. A 1x1 canvas normalises any CSS colour to sRGB.
 */
export const surfaceLuminance = (element: Element) => {
  const context = document
    .createElement('canvas')
    .getContext('2d', { willReadFrequently: true });
  let node: Element | null = element;
  while (node && context) {
    context.clearRect(0, 0, 1, 1);
    context.fillStyle = getComputedStyle(node).backgroundColor;
    context.fillRect(0, 0, 1, 1);
    const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data;
    if (a === 255) {
      return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
    }
    node = node.parentElement;
  }

  return null;
};
