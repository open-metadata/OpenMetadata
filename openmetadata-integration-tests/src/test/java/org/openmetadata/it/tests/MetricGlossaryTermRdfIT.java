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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.type.TagLabel;

/** A metric tagged with a glossary term is linked to that term in the knowledge graph. */
@Tag(TestLane.RDF)
@ExtendWith(TestNamespaceExtension.class)
class MetricGlossaryTermRdfIT {

  @Test
  void aMetricTaggedWithAGlossaryTermLinksToItInTheGraph(TestNamespace ns) {
    assumeTrue(
        TestSuiteBootstrap.isFusekiEnabled(),
        "Skipping RDF test: Fuseki not enabled (run with -DenableRdf=true)");
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm term = GlossaryTermTestFactory.createWithName(ns, glossary, "metricConcept");
    Metric metric =
        SdkClients.adminClient()
            .metrics()
            .create(
                new CreateMetric()
                    .withName(ns.prefix("metricGlossary"))
                    .withDescription("Test metric"));

    metric.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)
                .withState(TagLabel.State.CONFIRMED)));
    Metric updated = SdkClients.adminClient().metrics().update(metric.getId().toString(), metric);

    String sparql =
        String.format(
            "PREFIX om: <https://open-metadata.org/ontology/> "
                + "ASK { GRAPH ?g { <%s> om:hasGlossaryTerm <%s> . } }",
            "https://open-metadata.org/entity/metric/" + updated.getId(),
            "https://open-metadata.org/entity/glossaryTerm/" + term.getId());

    Awaitility.await("metric " + updated.getId() + " linked to its glossary term in the graph")
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> assertTrue(RdfTestUtils.executeSparqlAsk(sparql)));
  }
}
