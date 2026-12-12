/*
 *  Copyright 2024 Collate.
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

// Mock i18n for tests
jest.mock('./i18next/LocalUtil', () => ({
  __esModule: true,
  default: {
    t: jest.fn((key: string) => {
      const translations: Record<string, string> = {
        'label.ordinal-suffix-st': 'st',
        'label.ordinal-suffix-nd': 'nd',
        'label.ordinal-suffix-rd': 'rd',
        'label.ordinal-suffix-th': 'th',
      };

      return translations[key] || key;
    }),
  },
}));

import { AxiosError } from 'axios';
import {
  decodeHtmlEntities,
  stringToHTML,
  stripMarkdown,
} from './RichTextStringUtils';
import {
  escapeESReservedCharacters,
  formatJsonString,
  getBase64EncodedString,
  getDecodedFqn,
  getEncodedFqn,
  getErrorText,
  getPermissionErrorText,
  getQueryWithSlash,
  getSafeEmbedUrl,
  getSafeHttpUrl,
  jsonToCSV,
  ordinalize,
  removeAttachmentsWithoutUrl,
  replaceCallback,
  slugify,
} from './StringUtils';

describe('StringUtils', () => {
  it('getEncodedFqn should return encoded Fqn', () => {
    const fqn = 'sample_data.db_sample.schema_sample.dim/client.';
    const encodedFqn = 'sample_data.db_sample.schema_sample.dim%2Fclient.';

    expect(getEncodedFqn(fqn)).toEqual(encodedFqn);
  });

  it('getEncodedFqn should return encoded Fqn with space as plus', () => {
    const fqn = 'sample_data.db_sample.schema_sample.dim client.';
    const encodedFqn = 'sample_data.db_sample.schema_sample.dim+client.';

    expect(getEncodedFqn(fqn, true)).toEqual(encodedFqn);
  });

  it('getDecodedFqn should return decoded Fqn', () => {
    const fqn = 'sample_data.db_sample.schema_sample.dim%2Fclient.';
    const decodedFqn = 'sample_data.db_sample.schema_sample.dim/client.';

    expect(getDecodedFqn(fqn)).toEqual(decodedFqn);
  });

  it('getDecodedFqn should return decoded Fqn with plus as space', () => {
    const fqn = 'sample_data.db_sample.schema_sample.dim+client.';
    const decodedFqn = 'sample_data.db_sample.schema_sample.dim client.';

    expect(getDecodedFqn(fqn, true)).toEqual(decodedFqn);
  });

  describe('replaceCallback', () => {
    it('should return a hexadecimal string', () => {
      const result = replaceCallback('x');

      expect(typeof result).toBe('string');
      expect(/^[0-9a-f]$/.test(result)).toBeTruthy();
    });

    it('should return a hexadecimal string between 0 and f when character is x', () => {
      const result = replaceCallback('x');

      expect(Number.parseInt(result, 16)).toBeGreaterThanOrEqual(0);
      expect(Number.parseInt(result, 16)).toBeLessThanOrEqual(15);
    });

    it('should return a hexadecimal string between 8 and b when character is not x', () => {
      const result = replaceCallback('y');

      expect(Number.parseInt(result, 16)).toBeGreaterThanOrEqual(8);
      expect(Number.parseInt(result, 16)).toBeLessThanOrEqual(11);
    });
  });

  describe('formatJsonString', () => {
    it('should format a simple JSON string', () => {
      const jsonString = JSON.stringify({ key1: 'value1', key2: 'value2' });
      const expectedOutput = '[key1]: value1\n[key2]: value2\n';

      expect(formatJsonString(jsonString)).toStrictEqual(expectedOutput);
    });

    it('should format a deeply nested JSON string', () => {
      const jsonString = JSON.stringify({
        key1: 'value1',
        key2: {
          subKey1: 'subValue1',
          subKey2: {
            subSubKey1: 'subSubValue1',
            subSubKey2: 'subSubValue2',
          },
        },
      });
      const expectedOutput =
        '[key1]: value1\n[key2]:\n  [subKey1]: subValue1\n  [subKey2]:\n    [subSubKey1]: subSubValue1\n    [subSubKey2]: subSubValue2\n';

      expect(formatJsonString(jsonString)).toStrictEqual(expectedOutput);
    });

    it('should return the original string if it is not valid JSON', () => {
      const jsonString = 'not valid JSON';

      expect(formatJsonString(jsonString)).toStrictEqual(jsonString);
    });
  });

  it('jsonToCSV should return expected csv', () => {
    const jsonData = [
      { name: 'John', age: 30, city: 'New York' },
      { name: 'Jane', age: 25, city: 'San Francisco' },
      { name: 'Bob', age: 35, city: 'Chicago' },
    ];

    const headers = [
      { field: 'name', title: 'Name' },
      { field: 'age', title: 'Age' },
      { field: 'city', title: 'City' },
    ];

    const expectedCSV = `Name,Age,City\n"John","30","New York"\n"Jane","25","San Francisco"\n"Bob","35","Chicago"`;

    expect(jsonToCSV(jsonData, headers)).toEqual(expectedCSV);
    expect(jsonToCSV(jsonData, [])).toEqual('');
    expect(jsonToCSV([], headers)).toEqual('');
  });

  describe('ordinalize', () => {
    it('should return "1st" for 1', () => {
      expect(ordinalize(1)).toBe('1st');
    });

    it('should return "2nd" for 2', () => {
      expect(ordinalize(2)).toBe('2nd');
    });

    it('should return "3rd" for 3', () => {
      expect(ordinalize(3)).toBe('3rd');
    });

    it('should return "4th" for 4', () => {
      expect(ordinalize(4)).toBe('4th');
    });

    it('should return "11th" for 11', () => {
      expect(ordinalize(11)).toBe('11th');
    });

    it('should return "12th" for 12', () => {
      expect(ordinalize(12)).toBe('12th');
    });

    it('should return "13th" for 13', () => {
      expect(ordinalize(13)).toBe('13th');
    });

    it('should return "21st" for 21', () => {
      expect(ordinalize(21)).toBe('21st');
    });

    it('should return "22nd" for 22', () => {
      expect(ordinalize(22)).toBe('22nd');
    });

    it('should return "23rd" for 23', () => {
      expect(ordinalize(23)).toBe('23rd');
    });

    it('should return "100th" for 100', () => {
      expect(ordinalize(100)).toBe('100th');
    });

    it('should return "101st" for 101', () => {
      expect(ordinalize(101)).toBe('101st');
    });
  });

  describe('slugify', () => {
    it('should convert string to lowercase', () => {
      expect(slugify('HELLO')).toBe('hello');
      expect(slugify('Hello World')).toBe('hello-world');
    });

    it('should replace spaces with hyphens', () => {
      expect(slugify('hello world')).toBe('hello-world');
      expect(slugify('foo bar baz')).toBe('foo-bar-baz');
    });

    it('should replace multiple spaces with single hyphen', () => {
      expect(slugify('hello    world')).toBe('hello-world');
      expect(slugify('foo  bar   baz')).toBe('foo-bar-baz');
    });

    it('should replace special characters with hyphens', () => {
      expect(slugify('hello@world')).toBe('hello-world');
      expect(slugify('foo#bar$baz')).toBe('foo-bar-baz');
      expect(slugify('test!@#$%^&*()value')).toBe('test-value');
    });

    it('should remove leading and trailing hyphens', () => {
      expect(slugify('-hello-')).toBe('hello');
      expect(slugify('--foo--')).toBe('foo');
      expect(slugify('---bar---')).toBe('bar');
      expect(slugify('@hello@')).toBe('hello');
    });

    it('should remove multiple consecutive hyphens', () => {
      expect(slugify('hello---world')).toBe('hello-world');
      expect(slugify('foo@@bar')).toBe('foo-bar');
    });

    it('should preserve alphanumeric characters', () => {
      expect(slugify('hello123world')).toBe('hello123world');
      expect(slugify('test1-2-3')).toBe('test1-2-3');
      expect(slugify('abc123xyz')).toBe('abc123xyz');
    });

    it('should handle long strings without truncation', () => {
      const longString =
        'this-is-a-very-long-string-that-exceeds-the-maximum-length-limit';
      const result = slugify(longString);

      expect(result).toBe(
        'this-is-a-very-long-string-that-exceeds-the-maximum-length-limit'
      );
      expect(result.length).toBeGreaterThan(48);
    });

    it('should handle empty string', () => {
      expect(slugify('')).toBe('');
    });

    it('should handle string with only special characters', () => {
      expect(slugify('@#$%^&*()')).toBe('');
      expect(slugify('!!!')).toBe('');
    });

    it('should handle string with mixed case and special characters', () => {
      expect(slugify('Hello@World#123')).toBe('hello-world-123');
      expect(slugify('Foo$Bar%Baz!')).toBe('foo-bar-baz');
    });

    it('should handle underscores as special characters', () => {
      expect(slugify('hello_world')).toBe('hello-world');
      expect(slugify('foo_bar_baz')).toBe('foo-bar-baz');
    });

    it('should handle dots and commas', () => {
      expect(slugify('hello.world')).toBe('hello-world');
      expect(slugify('foo,bar,baz')).toBe('foo-bar-baz');
    });

    it('should handle URLs and paths', () => {
      expect(slugify('https://example.com/path')).toBe(
        'https-example-com-path'
      );
      expect(slugify('/api/v1/users')).toBe('api-v1-users');
    });

    it('should handle complex real-world examples', () => {
      expect(slugify('User Profile Settings')).toBe('user-profile-settings');
      expect(slugify('2024-01-15 Report')).toBe('2024-01-15-report');
      expect(slugify('Q1 Financial Report (2024)')).toBe(
        'q1-financial-report-2024'
      );
    });

    it('should handle unicode characters by removing them', () => {
      expect(slugify('hello\u00A0world')).toBe('hello-world');
      expect(slugify('café')).toBe('caf');
      expect(slugify('naïve')).toBe('na-ve');
    });
  });

  describe('removeAttachmentsWithoutUrl', () => {
    it('should remove attachment divs without data-url attribute', () => {
      const htmlString =
        '<p>Hello</p><div data-type="file-attachment">No URL</div><p>World</p>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe('<p>Hello</p><p>World</p>');
    });

    it('should keep attachment divs with data-url attribute', () => {
      const htmlString =
        '<p>Hello</p><div data-type="file-attachment" data-url="https://example.com/file.pdf">With URL</div><p>World</p>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe(
        '<p>Hello</p><div data-type="file-attachment" data-url="https://example.com/file.pdf">With URL</div><p>World</p>'
      );
    });

    it('should remove only attachments without url when mixed', () => {
      const htmlString =
        '<div data-type="file-attachment" data-url="https://example.com/file1.pdf">Keep</div>' +
        '<div data-type="file-attachment">Remove</div>' +
        '<div data-type="file-attachment" data-url="https://example.com/file2.pdf">Keep</div>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe(
        '<div data-type="file-attachment" data-url="https://example.com/file1.pdf">Keep</div>' +
          '<div data-type="file-attachment" data-url="https://example.com/file2.pdf">Keep</div>'
      );
    });

    it('should return the same html when no attachments are present', () => {
      const htmlString = '<p>Hello World</p><span>No attachments here</span>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe('<p>Hello World</p><span>No attachments here</span>');
    });

    it('should handle empty string', () => {
      const result = removeAttachmentsWithoutUrl('');

      expect(result).toBe('');
    });

    it('should remove attachment with empty data-url attribute', () => {
      const htmlString =
        '<div data-type="file-attachment" data-url="">Empty URL</div>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe('');
    });

    it('should not affect other divs without file-attachment type', () => {
      const htmlString =
        '<div class="regular">Keep this</div><div data-type="file-attachment">Remove</div>';
      const result = removeAttachmentsWithoutUrl(htmlString);

      expect(result).toBe('<div class="regular">Keep this</div>');
    });
  });

  describe('decodeHtmlEntities', () => {
    it('should decode numeric HTML entities', () => {
      expect(decodeHtmlEntities('This is &#98;old text')).toBe(
        'This is bold text'
      );
    });

    it('should decode named HTML entities', () => {
      expect(decodeHtmlEntities('Tom &amp; Jerry')).toBe('Tom & Jerry');
    });

    it('should leave plain text unaffected', () => {
      expect(decodeHtmlEntities('plain text')).toBe('plain text');
    });
  });

  describe('stripMarkdown', () => {
    it('should strip markdown syntax', () => {
      expect(stripMarkdown('**bold** and `code`')).toBe('bold and code');
    });

    it('should decode HTML entities left over from markdown stripping', () => {
      expect(stripMarkdown('This is &#98;old and &amp; italic')).toBe(
        'This is bold and & italic'
      );
    });

    it('should trim surrounding whitespace', () => {
      expect(stripMarkdown('  **hello world**  ')).toBe('hello world');
    });

    it('should keep words apart across HTML block boundaries', () => {
      expect(stripMarkdown('<p>First.</p><p>Second.</p>')).toBe(
        'First. Second.'
      );
      expect(stripMarkdown('<ul><li>a</li><li>b</li></ul>')).toBe('a b');
    });

    it('should not pad inline HTML formatting', () => {
      expect(stripMarkdown('<p><strong>Bold</strong> then more</p>')).toBe(
        'Bold then more'
      );
    });
  });

  describe('getErrorText', () => {
    it('should return the server message from the response body', () => {
      const error = {
        response: { status: 400, data: { message: 'bad request' } },
      } as AxiosError;

      expect(getErrorText(error, 'fallback')).toBe('bad request');
    });

    it('should return a plain-text response body', () => {
      const error = {
        response: { status: 500, data: 'Internal error' },
      } as AxiosError;

      expect(getErrorText(error, 'fallback')).toBe('Internal error');
    });

    it('should return the fallback text when a proxy answers with an HTML page', () => {
      const error = {
        response: {
          status: 504,
          data: '\n<html>\r\n<head><title>504 Gateway Time-out</title></head>\r\n<body></body>\r\n</html>\r\n',
        },
      } as AxiosError;

      expect(getErrorText(error, 'fallback')).toBe('fallback');
    });

    it('should return the fallback text for an HTML body with a doctype', () => {
      const error = {
        response: {
          status: 502,
          data: '<!DOCTYPE html><html lang="en"><body>Bad Gateway</body></html>',
        },
      } as AxiosError;

      expect(getErrorText(error, 'fallback')).toBe('fallback');
    });

    it('should return the fallback text for an HTML body after leading text', () => {
      const error = {
        response: {
          status: 503,
          data: 'Service Unavailable <html><body>retry later</body></html>',
        },
      } as AxiosError;

      expect(getErrorText(error, 'fallback')).toBe('fallback');
    });

    it('should return a plain string error unchanged', () => {
      expect(getErrorText('plain error', 'fallback')).toBe('plain error');
    });
  });

  describe('getPermissionErrorText', () => {
    it('should return the friendly permission message for a 403 error', () => {
      const error = {
        response: { status: 403, data: { message: 'operations not allowed' } },
      } as AxiosError;

      expect(getPermissionErrorText(error, 'fallback')).toBe(
        'message.operation-forbidden-please-contact-admin'
      );
    });

    it('should return the backend message for a non-403 error', () => {
      const error = {
        response: { status: 500, data: { message: 'boom' } },
      } as AxiosError;

      expect(getPermissionErrorText(error, 'fallback')).toBe('boom');
    });

    it('should return the fallback text when a non-403 error has no message', () => {
      const error = { response: { status: 500, data: {} } } as AxiosError;

      expect(getPermissionErrorText(error, 'fallback')).toBe('fallback');
    });

    it('should return a plain string error unchanged', () => {
      expect(getPermissionErrorText('plain error', 'fallback')).toBe(
        'plain error'
      );
    });
  });

  describe('stringToHTML (XSS sanitization — GHSA-59gm-6h39-397f)', () => {
    // Helper: stringify the parse() output to a comparable HTML string.
    // parse() returns a React node for real HTML input, or the raw string
    // when the sanitized output has no tags — both need normalizing.
    const toHtml = (result: string | JSX.Element | JSX.Element[]): string => {
      if (typeof result === 'string') {
        return result;
      }
      const nodes = Array.isArray(result) ? result : [result];

      return nodes
        .map((node) => {
          if (typeof node === 'string') {
            return node;
          }
          const { type, props } = node;
          const tag =
            typeof type === 'string' ? type : (type as { name?: string }).name;
          const attrs = Object.entries(props ?? {})
            .filter(([k]) => k !== 'children')
            .map(([k, v]) => `${k}="${String(v)}"`)
            .join(' ');
          const children = (props as { children?: unknown })?.children ?? '';

          return `<${tag}${attrs ? ' ' + attrs : ''}>${
            typeof children === 'string' ? children : ''
          }</${tag}>`;
        })
        .join('');
    };

    it('returns falsy input untouched', () => {
      expect(stringToHTML('')).toBe('');
    });

    it('strips <iframe> (GHSA-59gm-6h39-397f PoC)', () => {
      const payload =
        '<iframe src="javascript:alert(document.domain)"></iframe>';
      const html = toHtml(stringToHTML(payload));

      expect(html).not.toContain('<iframe');
      expect(html).not.toContain('javascript:');
    });

    it('strips <script> tags', () => {
      const payload = '<script>alert(1)</script>hello';
      const html = toHtml(stringToHTML(payload));

      expect(html).not.toContain('<script');
      expect(html).toContain('hello');
    });

    it('strips inline event-handler attributes (onerror, onclick)', () => {
      const payload = '<img src=x onerror="alert(1)">';
      const html = toHtml(stringToHTML(payload));

      expect(html).not.toMatch(/onerror=/i);
    });

    it('strips <form><button formaction=javascript:...> (GHSA-h5rm-p8r9-gpv3 PoC)', () => {
      const payload =
        '<form><button formaction="javascript:alert(document.cookie)">team_test</button></form>';
      const html = toHtml(stringToHTML(payload));

      expect(html).not.toMatch(/formaction=["']?javascript:/i);
    });

    it('preserves the highlightSearchText <span> wrapper', () => {
      const highlighted =
        '<span data-highlight="true" class="text-highlighter">foo</span>';
      const html = toHtml(stringToHTML(highlighted));

      expect(html).toContain('foo');
      expect(html).toContain('text-highlighter');
    });

    it('preserves benign diff/highlight tags (<mark>, <ins>, <del>, <em>)', () => {
      const payload = '<mark>m</mark><ins>i</ins><del>d</del><em>e</em>';
      const html = toHtml(stringToHTML(payload));

      expect(html).toContain('m');
      expect(html).toContain('i');
      expect(html).toContain('d');
      expect(html).toContain('e');
    });
  });

  describe('escapeESReservedCharacters', () => {
    it('should return an empty string for undefined and empty input', () => {
      expect(escapeESReservedCharacters()).toBe('');
      expect(escapeESReservedCharacters('')).toBe('');
    });

    it('should leave text without reserved characters untouched', () => {
      expect(escapeESReservedCharacters('sample_data orders')).toBe(
        'sample_data orders'
      );
    });

    it('should escape every reserved character of a pasted URL', () => {
      expect(escapeESReservedCharacters('https://example.com/path?x=1')).toBe(
        String.raw`https\:\/\/example.com\/path\?x\=1`
      );
    });

    it.each([
      ['+', String.raw`\+`],
      ['-', String.raw`\-`],
      ['=', String.raw`\=`],
      ['&', String.raw`\&`],
      ['|', String.raw`\|`],
      ['>', String.raw`\>`],
      ['<', String.raw`\<`],
      ['!', String.raw`\!`],
      ['(', String.raw`\(`],
      [')', String.raw`\)`],
      ['{', String.raw`\{`],
      ['}', String.raw`\}`],
      ['[', String.raw`\[`],
      [']', String.raw`\]`],
      ['^', String.raw`\^`],
      ['"', String.raw`\"`],
      ['~', String.raw`\~`],
      ['*', String.raw`\*`],
      ['?', String.raw`\?`],
      [':', String.raw`\:`],
      ['\\', '\\\\'],
      ['/', String.raw`\/`],
    ])('should escape the reserved character %s', (input, expected) => {
      expect(escapeESReservedCharacters(input)).toBe(expected);
    });

    it('should escape a Lucene field query so it is searched as literal text', () => {
      expect(escapeESReservedCharacters('name:value')).toBe(
        String.raw`name\:value`
      );
    });
  });

  describe('getQueryWithSlash', () => {
    it.each([['&'], ['\\'], ['&&'], ['\\\\'], ['\\&'], ['  &  ']])(
      'should return an empty string for a query made only of %j',
      (query) => {
        expect(getQueryWithSlash(query)).toBe('');
      }
    );

    // The last two cases cover backslash parity: two raw backslashes resolve
    // to one literal backslash (quote is NOT already escaped), while three
    // resolve to one literal backslash plus one escaping backslash (quote
    // IS already escaped) -- so they land on opposite sides of the check.
    it.each<[string, string, string]>([
      ['escapes a single quote', "it's", String.raw`it\'s`],
      [
        'leaves a plain query untouched',
        'sample_data orders',
        'sample_data orders',
      ],
      [
        'escapes a raw double quote from a caller that skips escapeESReservedCharacters (e.g. TagsUtils#fetchGlossaryList)',
        '*"customer"*',
        String.raw`*\"customer\"*`,
      ],
      [
        'escapes a leading raw double quote but leaves a trailing already-escaped one alone',
        String.raw`"customer\"`,
        String.raw`\"customer\"`,
      ],
      [
        'escapes both single and double quotes in the same query',
        String.raw`o'brien "test"`,
        String.raw`o\'brien \"test\"`,
      ],
      [
        'does not re-escape a double quote already escaped by escapeESReservedCharacters',
        String.raw`\"customer`,
        String.raw`\"customer`,
      ],
      [
        'escapes a quote preceded by an even (already-literal) run of backslashes',
        String.raw`\\"customer`,
        String.raw`\\\"customer`,
      ],
      [
        'leaves a quote preceded by an odd run of backslashes alone',
        String.raw`\\\"customer`,
        String.raw`\\\"customer`,
      ],
    ])('should %s', (_description, input, expected) => {
      expect(getQueryWithSlash(input)).toBe(expected);
    });
  });

  describe('getBase64EncodedString', () => {
    // Regression: `btoa` treats each character as a Latin-1 byte, so non-ASCII
    // passwords reached the server corrupted and login failed — issue #28694.
    it.each([
      ['plainAscii123', 'cGxhaW5Bc2NpaTEyMw=='],
      ['Test\u00a7123\u00a3', 'VGVzdMKnMTIzwqM='],
      ['P\u00e4ssw\u00f6rd1!', 'UMOkc3N3w7ZyZDEh'],
      ['\u5bc6\u78012024', '5a+G56CBMjAyNA=='],
      ['pw\ud83d\udd12key', 'cHfwn5SSa2V5'],
      ['', ''],
    ])('should base64 encode the UTF-8 bytes of %j', (input, expected) => {
      expect(getBase64EncodedString(input)).toBe(expected);
    });

    it('should round-trip through a UTF-8 base64 decode', () => {
      const password = 'Test\u00a7123\u00a3 \u5bc6\u7801 \ud83d\udd12';

      expect(
        new TextDecoder().decode(
          Uint8Array.from(atob(getBase64EncodedString(password)), (char) =>
            char.charCodeAt(0)
          )
        )
      ).toBe(password);
    });

    it('should not emit the Latin-1 encoding btoa would produce', () => {
      expect(getBase64EncodedString('Test\u00a7123\u00a3')).not.toBe(
        btoa('Test\u00a7123\u00a3')
      );
    });
  });

  describe('getSafeHttpUrl', () => {
    it.each(['https://example.com/a?b=c', 'http://example.com'])(
      'should return http(s) URL %s unchanged',
      (url) => {
        expect(getSafeHttpUrl(url)).toBe(url);
      }
    );

    it.each([
      undefined,
      '',
      'javascript:alert(1)',
      ' JavaScript:alert(1)',
      'data:text/html,<script>alert(1)</script>',
      'ftp://example.com',
      's3://bucket/model',
      'not a url',
    ])('should return undefined for unsafe or invalid URL %s', (url) => {
      expect(getSafeHttpUrl(url)).toBeUndefined();
    });
  });

  describe('getSafeEmbedUrl', () => {
    it('should return an http(s) URL on another origin unchanged', () => {
      expect(getSafeEmbedUrl('https://www.youtube.com/embed/abc')).toBe(
        'https://www.youtube.com/embed/abc'
      );
    });

    it.each([
      undefined,
      'javascript:alert(1)',
      'not a url',
      `${window.location.origin}/settings`,
      window.location.origin.toUpperCase(),
    ])('should return undefined for a non-web or same-origin URL %s', (url) => {
      expect(getSafeEmbedUrl(url)).toBeUndefined();
    });
  });
});
