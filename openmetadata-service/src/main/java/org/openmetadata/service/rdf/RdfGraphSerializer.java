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

package org.openmetadata.service.rdf;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.jena.graph.Graph;
import org.apache.jena.graph.Triple;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFFormat;
import org.apache.jena.riot.RDFWriter;
import org.apache.jena.riot.SysRIOT;
import org.apache.jena.shared.JenaException;
import org.apache.jena.shared.WrappedIOException;
import org.apache.jena.util.iterator.ExtendedIterator;

/**
 * Serializes an RDF graph in a requested format, turning a format that cannot carry the graph into a
 * caller-facing error instead of a 500.
 *
 * <p>Turtle, N-Triples, and RDF/XML all carry RDF 1.2 triple terms; JSON-LD does not, and Jena
 * aborts mid-write with a bare {@code JenaException} when it meets one. That case is detected before
 * writing so it reads as "ask for a different format". Any other writer failure is left as it is:
 * it says nothing about triple terms, and relabelling it would both mislead the caller and hide a
 * genuine server-side fault behind a 400.
 */
public final class RdfGraphSerializer {

  private RdfGraphSerializer() {}

  public static String asString(final Model model, final RdfSerializationFormat format) {
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    write(output, model, format);
    return output.toString(StandardCharsets.UTF_8);
  }

  public static void write(
      final OutputStream output, final Model model, final RdfSerializationFormat format) {
    requireExpressible(model, format);
    if (format == RdfSerializationFormat.RDF_XML) {
      final var writer = model.getWriter("RDF/XML-ABBREV");
      writer.setProperty("allowBadURIs", "true");
      writeRdfXml(() -> writer.write(model, output, null));
    } else {
      RDFDataMgr.write(output, model, format.rdfFormat());
    }
  }

  /** Explicit blank node references let OWL readers reconstruct disjoint and restriction lists. */
  static String ontologyRdfXml(final Model model) {
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    final var writer =
        RDFWriter.create()
            .source(model)
            .format(RDFFormat.RDFXML_PLAIN)
            .set(SysRIOT.sysRdfWriterProperties, Map.of("allowBadURIs", "true"));
    writeRdfXml(() -> writer.output(output));
    return output.toString(StandardCharsets.UTF_8);
  }

  /**
   * Jena's RDF/XML writer checks every {@code rdf:about} against RFC 8141 and aborts on an IRI such
   * as a bare {@code urn:orders}, which Turtle, N-Triples and JSON-LD write without complaint and
   * which the ontology API accepts. The IRI is still a valid RDF term, and the importer reads it
   * back, so the check is switched off rather than letting one format refuse what the others
   * carry. A predicate that cannot be split into an XML name has no RDF/XML form and still fails.
   */
  private static void writeRdfXml(final Runnable write) {
    try {
      write.run();
    } catch (WrappedIOException e) {
      // A client that disconnects mid-write is an I/O failure, not a graph the format cannot carry.
      throw e;
    } catch (JenaException e) {
      throw new UnsupportedRdfSerializationException(
          RdfSerializationFormat.RDF_XML, e.getMessage());
    }
  }

  /** True when the format can represent every term in the graph. */
  public static boolean canRepresent(final Model model, final RdfSerializationFormat format) {
    return format != RdfSerializationFormat.JSON_LD || !containsTripleTerm(model.getGraph());
  }

  private static void requireExpressible(final Model model, final RdfSerializationFormat format) {
    if (!canRepresent(model, format)) {
      throw new UnsupportedRdfSerializationException(format);
    }
  }

  private static boolean containsTripleTerm(final Graph graph) {
    boolean found = false;
    final ExtendedIterator<Triple> triples = graph.find();
    try {
      while (!found && triples.hasNext()) {
        found = containsTripleTerm(triples.next());
      }
    } finally {
      triples.close();
    }
    return found;
  }

  private static boolean containsTripleTerm(final Triple triple) {
    return triple.getSubject().isTripleTerm()
        || triple.getPredicate().isTripleTerm()
        || triple.getObject().isTripleTerm();
  }
}
