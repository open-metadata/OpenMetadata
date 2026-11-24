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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/** Which regular expressions every engine reads alike, one pattern for each rule. */
class OntologyPortablePatternTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "^$",
        "^abc 123$",
        "^a.c$",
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
        "^[0-9]{4}\\-[0-9]{2}\\-[0-9]{2}$"
      })
  void acceptsAPatternInsideTheCommonCore(final String pattern) {
    assertEquals(true, OntologyPortablePattern.isPortable(pattern), pattern);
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
        "^[\\d]$",
        "^[a\\-z]$",
        "^[[:alpha:]]$",
        "^a_b$",
        "^café$",
        "^a\tb$"
      })
  void refusesAPatternThatEnginesReadDifferently(final String pattern) {
    assertEquals(false, OntologyPortablePattern.isPortable(pattern), pattern);
  }

  @ParameterizedTest
  @ValueSource(strings = {"^[a-z]+$", "^A1$", "^x$"})
  void refusesALetterOnlyForTheMysqlFamily(final String pattern) {
    assertEquals(false, OntologyPortablePattern.reads(pattern, SqlEngineFamily.MYSQL), pattern);
    assertEquals(true, OntologyPortablePattern.reads(pattern, SqlEngineFamily.POSTGRES), pattern);
  }

  @ParameterizedTest
  @ValueSource(strings = {"^[0-9]{3}\\-[0-9]{4}$", "^1 2$"})
  void acceptsAPatternWithoutLettersForTheMysqlFamily(final String pattern) {
    assertEquals(true, OntologyPortablePattern.reads(pattern, SqlEngineFamily.MYSQL), pattern);
  }
}
