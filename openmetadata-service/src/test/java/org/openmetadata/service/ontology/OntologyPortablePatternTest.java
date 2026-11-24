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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
        "^[0-9]{4}\\-[0-9]{2}\\-[0-9]{2}$"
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
        "^[a-z]+.[0-9]$ => ^[a-z]+[^\\n\\r][0-9]$"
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
        "^[a\\-z]$",
        "^[.]$",
        "^[[:alpha:]]$",
        "^a_b$",
        "^café$",
        "^a\tb$"
      })
  void refusesAPatternOutsideTheCommonCore(final String pattern) {
    assertEquals(Optional.empty(), OntologyPortablePattern.forPostgres(pattern), pattern);
  }
}
