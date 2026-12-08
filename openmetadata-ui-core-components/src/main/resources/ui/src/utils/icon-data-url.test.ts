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
import { describe, expect, it } from 'vitest';
import { AppCollateAiChatColored } from '../icons/AppCollateAiChatColored';
import { AppModeAi } from '../icons/AppModeAi';
import { BookOutline } from '../icons/BookOutline';
import { getIconDataUrl } from './icon-data-url';

const decode = (url: string) =>
  decodeURIComponent(url.replace('data:image/svg+xml,', ''));

describe('getIconDataUrl', () => {
  it('returns an SVG data URL', () => {
    expect(getIconDataUrl(BookOutline, '#6B7280')).toMatch(
      /^data:image\/svg\+xml,%3Csvg/
    );
  });

  it('renders standalone SVG markup with the colour and size baked in', () => {
    const markup = decode(getIconDataUrl(BookOutline, '#6B7280', 16));

    expect(markup).toContain('xmlns="http://www.w3.org/2000/svg"');
    expect(markup).toContain('color="#6B7280"');
    expect(markup).toContain('width="16"');
    expect(markup).toContain('height="16"');
    expect(markup).toMatch(/<path [^>]*d="M/);
    expect(markup.endsWith('</svg>')).toBe(true);
  });

  it('keeps case-sensitive SVG attributes and kebab-cases the rest', () => {
    const markup = decode(getIconDataUrl(BookOutline, '#000'));

    expect(markup).toContain('viewBox="0 0 20 21"');
    expect(markup).toContain('stroke-width="1.3"');
    expect(markup).toContain('stroke-linecap="round"');
    expect(markup).not.toContain('strokeWidth');
  });

  it('serializes nested children and escapes attribute values', () => {
    const Icon = ({ color }: { color?: string }) => ({
      type: 'svg',
      props: {
        color,
        children: [
          {
            type: 'g',
            props: { children: { type: 'path', props: { d: 'M0 0' } } },
          },
          false,
        ],
      },
    });
    const markup = decode(
      getIconDataUrl(
        Icon as unknown as Parameters<typeof getIconDataUrl>[0],
        '"<&'
      )
    );

    expect(markup).toBe(
      '<svg xmlns="http://www.w3.org/2000/svg" color="&quot;&lt;&amp;"><g><path d="M0 0"></path></g></svg>'
    );
  });

  it('uses explicit dimensions for a non-square mark', () => {
    const markup = decode(
      getIconDataUrl(BookOutline, '#000', 40, { width: 99, height: 40 })
    );

    expect(markup).toContain('width="99"');
    expect(markup).toContain('height="40"');
  });

  it('keeps camelCase filter attributes and namespaced xlink attributes valid', () => {
    const filtered = decode(getIconDataUrl(AppModeAi, '#000'));
    const linked = decode(getIconDataUrl(AppCollateAiChatColored, '#000'));

    expect(filtered).toContain('stdDeviation=');
    expect(filtered).toContain('filterUnits=');
    expect(filtered).not.toMatch(/std-deviation|filter-units/);
    expect(linked).toContain('xlink:href=');
    expect(linked).not.toContain('xlink-href');
  });
});
