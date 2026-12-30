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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ValueReadsTest {
  private static final Set<String> HIDDEN = Set.of("email");

  @Test
  void aSortOnAHiddenFieldRevealsIt() {
    SearchSortFilter sort = new SearchSortFilter("email.keyword", "asc", null, null);

    assertTrue(ValueReads.ofSort(sort).reveals(HIDDEN));
  }

  @Test
  void theSecondarySortFieldIsChecked() {
    SearchSortFilter sort = new SearchSortFilter("name.keyword", "asc", null, null).thenBy("email");

    assertTrue(ValueReads.ofSort(sort).reveals(HIDDEN));
  }

  @Test
  void aSortOnAnotherFieldOrNoSortRevealsNothing() {
    assertFalse(
        ValueReads.ofSort(new SearchSortFilter("name.keyword", "asc", null, null)).reveals(HIDDEN));
    assertFalse(ValueReads.ofSort(null).reveals(HIDDEN));
  }

  @Test
  void aFieldMatchesThroughItsRootWhateverTheSubField() {
    assertTrue(ValueReads.ofFields("email").reveals(HIDDEN));
    assertTrue(ValueReads.ofFields("email.keyword").reveals(HIDDEN));
    assertTrue(ValueReads.ofFields(" email.text ").reveals(HIDDEN));
    assertFalse(ValueReads.ofFields("emailDomain.keyword").reveals(HIDDEN));
  }

  @Test
  void hiddenFieldNamesAreMatchedCaseSensitively() {
    Set<String> boundAssets = Set.of("boundAssets");

    assertTrue(ValueReads.ofFields("boundAssets.name").reveals(boundAssets));
    assertFalse(ValueReads.ofFields("boundassets").reveals(boundAssets));
    assertFalse(ValueReads.ofFields("BoundAssets").reveals(boundAssets));
  }

  @Test
  void nothingIsRevealedWhenNothingIsHidden() {
    assertFalse(ValueReads.ofFields("email").reveals(Set.of()));
    assertFalse(new ValueReads(List.of(), true).reveals(Set.of()));
  }

  @Test
  void anAggregationOnAHiddenFieldRevealsItAtAnyDepth() {
    SearchAggregationNode root = SearchAggregation.terms("byName", "name.keyword");
    root.addChild(SearchAggregation.terms("byEmail", "email.keyword"));

    assertTrue(ValueReads.ofAggregation(SearchAggregation.fromTree(root)).reveals(HIDDEN));
  }

  @Test
  void aSortFieldParameterOfAnAggregationIsChecked() {
    SearchAggregationNode topHits = SearchAggregation.topHits("sample", 1, "email", "asc");

    assertTrue(ValueReads.ofAggregation(SearchAggregation.fromTree(topHits)).reveals(HIDDEN));
  }

  @Test
  void anAggregationOverOtherFieldsRevealsNothing() {
    SearchAggregationNode root = SearchAggregation.terms("byName", "name.keyword");
    root.addChild(SearchAggregation.topHits("sample", 1, "name.keyword", "asc"));

    assertFalse(ValueReads.ofAggregation(SearchAggregation.fromTree(root)).reveals(HIDDEN));
    assertFalse(ValueReads.ofAggregation(null).reveals(HIDDEN));
  }

  @Test
  void aScriptCouldReadAnyHiddenFieldSoItRevealsOne() {
    SearchAggregationNode scripted =
        new SearchAggregationNode("terms", "byScript", Map.of("script", "doc['email.keyword']"));

    ValueReads reads = ValueReads.ofAggregation(SearchAggregation.fromTree(scripted));

    assertTrue(reads.runsScript());
    assertTrue(reads.reveals(HIDDEN));
  }
}
