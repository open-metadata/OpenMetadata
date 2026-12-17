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
package org.openmetadata.service.rdf.storage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.sparql.graph.GraphFactory;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A team whose last member left, or a user who left every team, no longer emits {@code
 * om:hasMember} or {@code om:memberOf}; its next write must still delete the old values.
 */
class RdfEntityScopeMembershipTest {
  private static final String OM = "https://open-metadata.org/ontology/";
  private static final String TEAM = "https://open-metadata.org/entity/team/1";

  @ParameterizedTest
  @ValueSource(strings = {"hasMember", "memberOf"})
  void aWriteWithoutMembersStillReplacesTheMembershipPredicate(String localName) {
    Graph emptied = GraphFactory.createDefaultGraph();
    emptied.add(NodeFactory.createURI(TEAM), RDF.type.asNode(), NodeFactory.createURI(OM + "Team"));

    Set<String> replaced = RdfEntityScope.translatorPredicates(TEAM, emptied);

    assertTrue(replaced.contains(OM + localName), replaced.toString());
  }
}
