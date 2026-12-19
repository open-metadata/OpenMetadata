/*
 *  Copyright 2022 Collate.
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

import Fqn from './Fqn';

describe('Test FQN', () => {
  it('should build and split', () => {
    class FQNTest {
      constructor(parts, fqn) {
        this.parts = parts;
        this.fqn = fqn;
      }
      validate(actualParts, actualFQN) {
        expect(this.fqn).toStrictEqual(actualFQN);
        expect(this.parts).toHaveLength(actualParts.length);

        for (let i = 0; i < this.parts.length; i++) {
          if (this.parts[i].includes('.')) {
            expect(Fqn.quoteName(this.parts[i])).toStrictEqual(actualParts[i]);
          } else {
            expect(this.parts[i]).toStrictEqual(actualParts[i]);
          }
        }
      }
    }

    const xs = [
      new FQNTest(['a', 'b', 'c', 'd'], 'a.b.c.d'),
      new FQNTest(['a.1', 'b', 'c', 'd'], '"a.1".b.c.d'),
      new FQNTest(['a', 'b.2', 'c', 'd'], 'a."b.2".c.d'),
      new FQNTest(['a', 'b', 'c.3', 'd'], 'a.b."c.3".d'),
      new FQNTest(['a', 'b', 'c', 'd.4'], 'a.b.c."d.4"'),
      new FQNTest(['a.1', 'b.2', 'c', 'd'], '"a.1"."b.2".c.d'),
      new FQNTest(['a.1', 'b.2', 'c.3', 'd'], '"a.1"."b.2"."c.3".d'),
      new FQNTest(['a.1', 'b.2', 'c.3', 'd.4'], '"a.1"."b.2"."c.3"."d.4"'),
    ];
    for (const x of xs) {
      const actualParts = Fqn.split(x.fqn);
      const actualFqn = Fqn.build(...x.parts);
      x.validate(actualParts, actualFqn);
    }
  });

  it('should split an empty FQN into no parts without a parse error', () => {
    const consoleError = jest
      .spyOn(console, 'error')
      .mockImplementation(() => undefined);

    try {
      expect(Fqn.split('')).toStrictEqual([]);
      expect(consoleError).not.toHaveBeenCalled();
    } finally {
      consoleError.mockRestore();
    }
  });

  it('should quote names', () => {
    expect('a').toStrictEqual(Fqn.quoteName('a')); // Unquoted name remains unquoted
    expect('"a.b"').toStrictEqual(Fqn.quoteName('a.b')); // Add quotes when "." exists in the name
    expect('"a.b"').toStrictEqual(Fqn.quoteName('"a.b"')); // Leave existing valid quotes
    expect('a').toStrictEqual(Fqn.quoteName('"a"')); // Remove quotes when not needed
  });

  it('should encode names containing double quotes by doubling them', () => {
    expect(Fqn.quoteName('a"b')).toStrictEqual('"a""b"');
    expect(Fqn.quoteName('"a')).toStrictEqual('"""a"');
    expect(Fqn.quoteName('a"')).toStrictEqual('"a"""');
    expect(Fqn.quoteName('"a""b"')).toStrictEqual('"a""b"');
  });

  it('should unquote names', () => {
    expect(Fqn.unquoteName('a')).toStrictEqual('a');
    expect(Fqn.unquoteName('"a.b"')).toStrictEqual('a.b');
    expect(Fqn.unquoteName('"a""b"')).toStrictEqual('a"b');
  });

  it('should split and round-trip an FQN whose segment contains an escaped quote', () => {
    const taskName = 'si_l\'agent_existe_dans_la_base_"agents"_alors';
    const fqn = Fqn.build('svc', 'pipeline', taskName);

    expect(fqn).toStrictEqual(
      'svc.pipeline."si_l\'agent_existe_dans_la_base_""agents""_alors"'
    );

    const parts = Fqn.split(fqn);

    expect(parts).toHaveLength(3);
    expect(Fqn.unquoteName(parts[2])).toStrictEqual(taskName);
  });

  it('should round-trip a column name containing quote characters', () => {
    const columnName = '12345\'"\\\'\\"';
    const fqn = Fqn.build(
      'egdp_prod',
      '112945290135',
      'marketing',
      'tagging_bex_omgpixel_error_v1',
      columnName
    );

    const parts = Fqn.split(fqn);

    expect(parts).toHaveLength(5);
    expect(Fqn.unquoteName(parts[4])).toStrictEqual(columnName);
  });
});
