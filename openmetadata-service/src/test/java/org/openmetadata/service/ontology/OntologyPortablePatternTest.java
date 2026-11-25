/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which regular expressions are written for Postgres and how, one pattern for each rule. The
 * integration tests run the written patterns on the engine.
 */
class OntologyPortablePatternTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "^$",
        "^abc 123$",
        "^a\\.b\\-c\\$\\^\\\\$",
        "^[a-z]$",
        "^[A-Z0-9 ]+$",
        "^[^0-9]*$",
        "^[abc]{3}$",
        "^a?b*c+$",
        "^a{2}b{2,}c{2,5}$",
        "^(ab|cd)$",
        "^(a(b|c))+d$",
        "^(a|b)(c|d)$",
        "^[0-9]{4}\\-[0-9]{2}\\-[0-9]{2}$",
        "^O'Brien$",
        "^a:b$",
        "^:name$",
        "^[^@ ]+@[^@ ]+$",
        "^[A-Z]{2}-[0-9]{4}$",
        "^a_b$",
        "^a\\tb$",
        "^a\\nb\\rc$",
        "^[^\\n\\r]*$",
        "^[\\t ]+$",
        "^[a\\-z]+$",
        "^x'\\); DROP TABLE t; --$",
        "^x'\\) OR 1=1 --$",
        "^a\\\\b$",
        "^\\$1$",
        "^[!\"#%&',/:;<=>@_`~]+$"
      })
  void writesAPatternInsideTheCommonCoreAsItIsGiven(final String pattern) {
    assertEquals(Optional.of(pattern), OntologyPortablePattern.forPostgres(pattern));
  }

  @ParameterizedTest
  @CsvSource(
      delimiterString = " => ",
      value = {
        "^a.c$ => ^a[^\\n\\r]c$",
        "^.$ => ^[^\\n\\r]$",
        "^.*$ => ^[^\\n\\r]*$",
        "^a\\.b.$ => ^a\\.b[^\\n\\r]$",
        "^(a|.)+.{2,3}$ => ^(a|[^\\n\\r])+[^\\n\\r]{2,3}$",
        "^[a-z]+.[0-9]$ => ^[a-z]+[^\\n\\r][0-9]$",
        "^O'Brien.$ => ^O'Brien[^\\n\\r]$",
        "^a.\\tb$ => ^a[^\\n\\r]\\tb$"
      })
  void writesAWildcardAsEveryCharacterButALineBreak(final String pattern, final String written) {
    assertEquals(Optional.of(written), OntologyPortablePattern.forPostgres(pattern));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "abc",
        "^abc",
        "abc$",
        "^abc\\$",
        "^a|b$",
        "^a^b$",
        "^a$b$",
        "^\\d+$",
        "^\\w$",
        "^a\\1$",
        "^(?:a)$",
        "^(?=a)a$",
        "^(?i)a$",
        "^a*?$",
        "^a+?$",
        "^a??$",
        "^a*+$",
        "^a{2}?$",
        "^a**$",
        "^*a$",
        "^a{,2}$",
        "^a{3,2}$",
        "^a{256}$",
        "^a{2$",
        "^(a$",
        "^a)$",
        "^()$",
        "^(a|)$",
        "^[]$",
        "^[a$",
        "^[z-a]$",
        "^[a-Z]$",
        "^[a-]$",
        "^[a-é]$",
        "^[0-٣]$",
        "^[\\d]$",
        "^[.]$",
        "^[[:alpha:]]$",
        "^café$",
        "^a\tb$",
        "^a}$",
        "^a]$",
        "^{2}$",
        "^a{$",
        "^[a-]$",
        "^[-a]$",
        "^[a^]$",
        "^[a$]$",
        "^[a|b]$",
        "^[(]$",
        "^[?]$",
        "^[a{]$",
        "^[\\d]$",
        "^\\D$",
        "^\\s$",
        "^\\S$",
        "^\\W$",
        "^\\i$",
        "^\\I$",
        "^\\c$",
        "^\\C$",
        "^\\p{L}$",
        "^\\P{L}$",
        "^O\\'Brien$",
        "^a\\:b$",
        "^\\@$",
        "^\\;$",
        "^\\=$",
        "^\\_$",
        "^\\ $",
        "^\\é$",
        "^a\\é$",
        "^[\\@]$",
        "^x\\'\\)\\; DROP TABLE t\\; \\-\\-$"
      })
  void refusesAPatternOutsideTheCommonCore(final String pattern) {
    assertEquals(Optional.empty(), OntologyPortablePattern.forPostgres(pattern), pattern);
  }

  /** The escapes of XPath's single characters: XPath and XQuery Functions and Operators 3.1, 5.6.1. */
  private static final String XPATH_ESCAPES = "nrt\\|.?*+(){}-[]^$";

  private static final String METACHARACTERS = ".\\?*+{}()[]|^$";

  @ParameterizedTest
  @MethodSource("asciiAfterABackslash")
  void takesABackslashBeforeACharacterOfTheXPathEscapeSetOnly(final char escaped) {
    final boolean read = XPATH_ESCAPES.indexOf(escaped) >= 0;
    assertEquals(
        read,
        OntologyPortablePattern.forPostgres("^\\" + escaped + "$").isPresent(),
        "outside a class, backslash then " + escaped);
    assertEquals(
        read,
        OntologyPortablePattern.forPostgres("^[a\\" + escaped + "]$").isPresent(),
        "inside a class, backslash then " + escaped);
  }

  @ParameterizedTest
  @MethodSource("asciiPunctuationWithoutMetacharacters")
  void takesAnAsciiPunctuationCharacterThatIsNoMetacharacterAsItself(final char punctuation) {
    final String outside = "^a" + punctuation + "b$";
    assertEquals(Optional.of(outside), OntologyPortablePattern.forPostgres(outside));
    final String inside = "^[a" + punctuation + "b]$";
    if (punctuation != '-') {
      assertEquals(Optional.of(inside), OntologyPortablePattern.forPostgres(inside));
    }
  }

  static Stream<Character> asciiAfterABackslash() {
    return IntStream.rangeClosed(' ', '~').mapToObj(code -> (char) code);
  }

  static Stream<Character> asciiPunctuationWithoutMetacharacters() {
    return IntStream.rangeClosed('!', '~')
        .mapToObj(code -> (char) code)
        .filter(character -> !Character.isLetterOrDigit(character))
        .filter(character -> METACHARACTERS.indexOf(character) < 0);
  }
}
