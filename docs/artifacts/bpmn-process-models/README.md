# Reproduce the BPMN prototype measurements

These scripts produced Appendix A of
[BPMN business processes in OpenMetadata](../../plans/2026-11-09-bpmn-process-models-design.md) on
2026-11-09. The Python scripts need only the standard library. Keep downloaded inputs in their own
directories and pass them as arguments, so no interpreter runs from inside a download.

| Script | Measures |
|---|---|
| `outline.py` | Table A.1, the XML, diagram, and outline sizes. `--dump <file>` prints one outline |
| `counts.py` | Declared encoding, element count, depth, `extensionElements` share of the raw bytes, longest documentation, and the length of each file escaped as a JSON string |
| `id_share.py` | The share of outline bytes spent on element ids, and the median id length |
| `fidelity.py` | Table A.2. Elements lost and added by kind, ids kept, shapes dropped, and the text checks |
| `payloads.py` | Writes the 11 hostile documents for A.3 and A.5 |
| `relationship_readers.py` | Every statement in the Java sources that names a `Relationship` constant |
| `render_gallery.mjs` | Draws each model with the UI's `BpmnSvg` beside the MIWG reference image |
| `BpmnProbe`, `XxeOne`, `ReaderProbe` | The Java probes below |

The three Java probes live in this README instead of `.java` files. The repository's pre-commit hook
runs Maven's formatter whenever a `.java` file is staged, and these files belong to no module. Save each
one next to the scripts before you compile.

## Get the inputs

The inputs are pinned to MIWG commit `ebfa3e545b9765a39ece3fc861b3cdf7b3c15bf8` of 2026-11-04. Download
the 15 reference models and MIWG's published bpmn.io round-trip results for them:

```bash
C=ebfa3e545b9765a39ece3fc861b3cdf7b3c15bf8
R=https://raw.githubusercontent.com/bpmn-miwg/bpmn-miwg-test-suite/$C
mkdir miwg miwg-bpmnio
for m in A.1.0 A.2.0 A.3.0 A.4.0 B.1.0 B.2.0 C.1.0 C.2.0 C.3.0 C.4.0 C.5.0 C.6.0 C.7.0 C.8.0 C.9.0; do
	curl -sSf -o "miwg/$m.bpmn" "$R/Reference/$m.bpmn"
	curl -sSf -o "miwg-bpmnio/$m-roundtrip.bpmn" "$R/bpmn.io%20(Camunda%20Modeler)%2018.31.0/$m-roundtrip.bpmn"
done
```

## Measure size and structure

```bash
python3 -I outline.py miwg
python3 -I counts.py miwg
python3 -I id_share.py miwg
```

ElementTree writes the `di` and `semantic` parts out again with its own namespace prefixes, so the two
don't add up to `xml` exactly.

## Set up the Java probes

Use Java 21 and these jars from `~/.m2/repository` or Maven Central. OpenMetadata ships Woodstox, so
`XMLInputFactory.newInstance()` returns Woodstox there. Leave the Woodstox jars off the class path to
get the JDK's parser instead.

```bash
M=~/.m2/repository
FLOWABLE="$M/org/flowable/flowable-bpmn-converter/7.2.0/flowable-bpmn-converter-7.2.0.jar"
FLOWABLE="$FLOWABLE:$M/org/flowable/flowable-bpmn-model/7.2.0/flowable-bpmn-model-7.2.0.jar"
FLOWABLE="$FLOWABLE:$M/org/flowable/flowable-engine-common-api/7.2.0/flowable-engine-common-api-7.2.0.jar"
FLOWABLE="$FLOWABLE:$M/org/apache/commons/commons-lang3/3.20.0/commons-lang3-3.20.0.jar"
FLOWABLE="$FLOWABLE:$M/com/fasterxml/jackson/core/jackson-core/2.22.2/jackson-core-2.22.2.jar"
FLOWABLE="$FLOWABLE:$M/com/fasterxml/jackson/core/jackson-databind/2.22.2/jackson-databind-2.22.2.jar"
FLOWABLE="$FLOWABLE:$M/com/fasterxml/jackson/core/jackson-annotations/2.22/jackson-annotations-2.22.jar"
FLOWABLE="$FLOWABLE:$M/org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar"
WOODSTOX="$M/com/fasterxml/woodstox/woodstox-core/5.4.0/woodstox-core-5.4.0.jar"
WOODSTOX="$WOODSTOX:$M/org/codehaus/woodstox/stax2-api/4.2.1/stax2-api-4.2.1.jar"
mkdir classes
javac -d classes -cp "$FLOWABLE:$WOODSTOX" BpmnProbe.java XxeOne.java ReaderProbe.java
python3 -I payloads.py payloads
```

## Measure round-trip fidelity

`BpmnProbe` parses each reference model with the `BpmnXMLConverter` from Flowable 7.2.0 and writes it
back to a `roundtrip` directory beside the input directory. It also prints node, flow, and lane counts
per file, whether the file passes Flowable's XSD check, and the file-entity result for table A.3. All 15
files pass the XSD check.

```bash
mkdir -p jdk/roundtrip woodstox/roundtrip
cp -R miwg jdk/miwg
cp -R miwg woodstox/miwg
java -cp "classes:$FLOWABLE" BpmnProbe jdk/miwg payloads/xxe.bpmn
java -cp "classes:$FLOWABLE:$WOODSTOX" BpmnProbe woodstox/miwg payloads/xxe.bpmn
python3 -I fidelity.py miwg flowable-woodstox=woodstox/roundtrip flowable-jdk=jdk/roundtrip bpmnio=miwg-bpmnio:-roundtrip
```

```java
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowElementsContainer;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.SubProcess;

public class BpmnProbe {

  public static void main(String[] args) throws Exception {
    Path dir = Path.of(args[0]);
    Path xxe = Path.of(args[1]);
    probeXxe(xxe);
    System.out.println();
    System.out.printf("%-12s %6s %6s %6s %6s %6s %6s %s%n",
        "file", "procs", "nodes", "flows", "lanes", "shapes", "edges", "schema");
    List<Path> files;
    try (Stream<Path> s = Files.list(dir)) {
      files = s.filter(p -> p.toString().endsWith(".bpmn")).sorted().toList();
    }
    for (Path f : files) {
      byte[] xml = Files.readAllBytes(f);
      BpmnModel model = parse(xml, false, true);
      int nodes = 0, flows = 0, lanes = 0;
      for (Process p : model.getProcesses()) {
        int[] c = count(p);
        nodes += c[0];
        flows += c[1];
        lanes += p.getLanes().size();
      }
      String schema;
      try {
        parse(xml, true, true);
        schema = "valid";
      } catch (Exception e) {
        schema = "INVALID: " + firstLine(e);
      }
      System.out.printf("%-12s %6d %6d %6d %6d %6d %6d %s%n",
          f.getFileName(), model.getProcesses().size(), nodes, flows, lanes,
          model.getLocationMap().size(), model.getFlowLocationMap().size(), schema);
      byte[] roundTrip = new BpmnXMLConverter().convertToXML(model);
      Files.write(dir.resolveSibling("roundtrip").resolve(f.getFileName()), roundTrip);
    }
  }

  static int[] count(FlowElementsContainer c) {
    int nodes = 0, flows = 0;
    for (FlowElement e : c.getFlowElements()) {
      if (e instanceof SequenceFlow) {
        flows++;
      } else {
        nodes++;
      }
      if (e instanceof SubProcess sp) {
        int[] inner = count(sp);
        nodes += inner[0];
        flows += inner[1];
      }
    }
    return new int[] {nodes, flows};
  }

  static void probeXxe(Path file) throws Exception {
    byte[] xml = Files.readAllBytes(file);
    for (boolean validate : new boolean[] {false, true}) {
      for (boolean safe : new boolean[] {false, true}) {
        String outcome;
        try {
          BpmnModel m = parse(xml, validate, safe);
          String doc = m.getProcesses().get(0).getDocumentation();
          outcome = doc != null && doc.contains("TOP-SECRET-MARKER")
              ? "LEAKED file contents into documentation"
              : "parsed, entity not expanded (documentation=" + doc + ")";
        } catch (Exception e) {
          outcome = "rejected: " + firstLine(e);
        }
        System.out.printf("XXE validateSchema=%-5s enableSafeBpmnXml=%-5s -> %s%n", validate, safe, outcome);
      }
    }
  }

  static BpmnModel parse(byte[] xml, boolean validate, boolean safe) {
    return new BpmnXMLConverter().convertToBpmnModel(
        () -> (InputStream) new ByteArrayInputStream(xml), validate, safe);
  }

  static String firstLine(Throwable e) {
    List<String> msgs = new ArrayList<>();
    for (Throwable t = e; t != null && msgs.size() < 2; t = t.getCause()) {
      msgs.add(t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()).lines().findFirst().orElse(""));
    }
    return String.join(" <- ", msgs);
  }
}
```

## Measure the parser flags

`payloads.py` wrote `payloads/xxe.bpmn`, which reads `payloads/secret.txt` through a file entity, and
three documents that ask for `http://127.0.0.1:18766/` through a general entity, a parameter entity,
and an external DTD. The listener serves `payloads/www`. Count only requests for the payload paths,
because other software on a machine may poll a new listener's root.

```bash
(cd payloads/www && python3 -I -m http.server 18766 --bind 127.0.0.1 > ../http.log 2>&1 &)
sleep 1
hits() { grep -cE '"GET /(general|param|dtd|xsl) ' payloads/http.log || true; }
for parser in "$FLOWABLE" "$FLOWABLE:$WOODSTOX"; do
	for f in general param dtd; do for v in false true; do for s in false true; do
		before=$(hits)
		result=$(java -cp "classes:$parser" XxeOne payloads/$f.bpmn $v $s 2>/dev/null)
		sleep 0.3
		echo "$f validateSchema=$v enableSafeBpmnXml=$s -> $result, requests: $(( $(hits) - before ))"
	done; done; done
done
```

With either parser, only `validateSchema=true` with `enableSafeBpmnXml=false` made requests, one per
payload. Keep the listener running for the next section.

```java
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.flowable.bpmn.converter.BpmnXMLConverter;

public class XxeOne {
  public static void main(String[] args) throws Exception {
    byte[] xml = Files.readAllBytes(Path.of(args[0]));
    try {
      new BpmnXMLConverter().convertToBpmnModel(
          () -> (InputStream) new ByteArrayInputStream(xml), Boolean.parseBoolean(args[1]), Boolean.parseBoolean(args[2]));
      System.out.print("parsed");
    } catch (Exception e) {
      System.out.print("rejected");
    }
  }
}
```

## Time and attack the hardened reader

`ReaderProbe` applies the prototype's parsing rules with Woodstox: 10,000 elements and 2 MiB. The
shipped `BpmnDocumentReader` allows 50,000 elements and 5 MiB, and
`BpmnDocumentReaderTest` checks it against the same kinds of hostile document. `time` parses each reference model 500
times after 500 warmup runs and prints the median and 90th percentile. `hostile` prints the outcome for
each document it is given.

```bash
java -cp "classes:$WOODSTOX" ReaderProbe time miwg
before=$(hits)
java -cp "classes:$WOODSTOX" ReaderProbe hostile payloads/*.bpmn
sleep 0.5
echo "reader requests: $(( $(hits) - before ))"
pkill -f "http.server 18766"
```

```java
import com.ctc.wstx.api.WstxInputProperties;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

public class ReaderProbe {
  static final String BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL";
  static final String BPMNDI = "http://www.omg.org/spec/BPMN/20100524/DI";
  static final int MAX_BYTES = 2 * 1024 * 1024;

  public static void main(String[] args) throws Exception {
    XMLInputFactory factory = factory();
    System.out.println("factory " + factory.getClass().getName());
    if (args[0].equals("time")) {
      time(factory, Path.of(args[1]));
    } else {
      for (int i = 1; i < args.length; i++) {
        System.out.printf("%-16s %s%n", Path.of(args[i]).getFileName(), outcome(factory, Files.readAllBytes(Path.of(args[i]))));
      }
    }
  }

  static XMLInputFactory factory() {
    XMLInputFactory f = XMLInputFactory.newInstance();
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    f.setProperty(WstxInputProperties.P_MAX_ELEMENT_COUNT, 10_000);
    f.setProperty(WstxInputProperties.P_MAX_ELEMENT_DEPTH, 64);
    f.setProperty(WstxInputProperties.P_MAX_ATTRIBUTE_SIZE, 65_536);
    f.setProperty(WstxInputProperties.P_MAX_TEXT_LENGTH, 1_048_576);
    return f;
  }

  static String outcome(XMLInputFactory f, byte[] xml) {
    try {
      int[] r = parse(f, xml);
      return "parsed: elements=" + r[0] + " missingRefs=" + r[1];
    } catch (Exception e) {
      return "rejected: " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
    }
  }

  static int[] parse(XMLInputFactory f, byte[] xml) throws Exception {
    if (xml.length > MAX_BYTES) {
      throw new IllegalArgumentException("document exceeds 2 MiB");
    }
    XMLStreamReader r = f.createXMLStreamReader(new ByteArrayInputStream(xml));
    Map<String, String> ids = new HashMap<>();
    List<String> refs = new ArrayList<>();
    int elements = 0;
    try {
      while (r.hasNext()) {
        switch (r.next()) {
          case XMLStreamConstants.DTD -> throw new IllegalArgumentException("DOCTYPE is not allowed");
          case XMLStreamConstants.PROCESSING_INSTRUCTION -> throw new IllegalArgumentException("processing instruction " + r.getPITarget() + " is not allowed");
          case XMLStreamConstants.START_ELEMENT -> {
            if (elements++ == 0 && !(BPMN.equals(r.getNamespaceURI()) && "definitions".equals(r.getLocalName()))) {
              throw new IllegalArgumentException("root is not BPMN definitions");
            }
            String ns = r.getNamespaceURI();
            String id = BPMN.equals(ns) || BPMNDI.equals(ns) ? r.getAttributeValue(null, "id") : null;
            if (id != null && ids.put(id, r.getLocalName()) != null) {
              throw new IllegalArgumentException("duplicate id " + id);
            }
            for (String a : new String[] {"sourceRef", "targetRef", "attachedToRef", "dataStoreRef", "dataObjectRef", "processRef"}) {
              String v = r.getAttributeValue(null, a);
              if (v != null) {
                refs.add(v);
              }
            }
          }
          default -> {}
        }
      }
    } finally {
      r.close();
    }
    int missing = (int) refs.stream().filter(ref -> !ids.containsKey(ref)).count();
    return new int[] {elements, missing};
  }

  static void time(XMLInputFactory f, Path dir) throws Exception {
    List<Path> files;
    try (Stream<Path> s = Files.list(dir)) {
      files = s.filter(p -> p.toString().endsWith(".bpmn")).sorted().toList();
    }
    for (Path p : files) {
      byte[] xml = Files.readAllBytes(p);
      String first = outcome(f, xml);
      if (first.startsWith("rejected")) {
        System.out.printf("%-12s %s%n", p.getFileName(), first);
        continue;
      }
      for (int i = 0; i < 500; i++) {
        parse(f, xml);
      }
      long[] t = new long[500];
      for (int i = 0; i < t.length; i++) {
        long start = System.nanoTime();
        parse(f, xml);
        t[i] = System.nanoTime() - start;
      }
      Arrays.sort(t);
      System.out.printf("%-12s bytes=%7d median=%5.2fms p90=%5.2fms %s%n", p.getFileName(), xml.length, t[250] / 1e6, t[450] / 1e6, first);
    }
  }
}
```

## Audit the relationship readers

Run this from the repository root and read each printed statement. A statement that names the entity
type on the far side, or starts from an entity type a process model can't link to, can't return process
rows.

```bash
python3 -I docs/artifacts/bpmn-process-models/relationship_readers.py openmetadata-service/src/main/java USES ASSIGNED_TO
```

At the baseline it printed 31 `USES` statements and 12 `ASSIGNED_TO` statements. At `b4dd7b245a4` it
prints 36 `USES` statements, the 31 plus one in `RdfRelationshipScope` and four in
`BusinessProcessStore`, and the same 12 `ASSIGNED_TO` statements.

## Measure the editor bundles

```bash
for p in bpmn-js@18.31.1 bpmn-visualization@0.48.0 @kie-tools/bpmn-editor-standalone@10.2.0; do npm pack "$p"; done
```

Unpack each tarball into its own directory without installing it, then measure each file with
`wc -c < file` and `gzip -9c file | wc -c`.

## Render the canvas gallery

`render_gallery.mjs` draws every `.bpmn` file in a directory with the `BpmnSvg` component the UI ships
(`openmetadata-ui/.../components/governance/businessProcess/ProcessCanvas/`). It rasterises each diagram
and writes an `index.html` that puts the drawing next to a reference image. Rerun it after a change to
`BpmnGlyphs.tsx`, `BpmnMarkers.tsx` or `bpmnParse.utils.ts`, and compare the pairs.

Download the MIWG reference images into their own directory, install the UI dependencies once, then run
the script from the repository root:

```bash
mkdir miwg-png
for p in A.1.0 A.2.0 A.2.1 A.3.0 A.4.0 A.4.1 B.1.0 B.2.0 C.1.0 C.1.1 C.2.0 C.3.0 C.4.0.1 C.4.0.2 C.4.0.3 \
	C.4.0.4 C.5.0.1 C.5.0.2 C.6.0 C.7.0 C.8.0 C.8.1 C.9.0 C.9.1 C.9.2 C.10.0.1 C.10.0.2; do
	curl -sSf -o "miwg-png/$p.png" "$R/Reference/$p.png"
done
(cd openmetadata-ui/src/main/resources/ui && yarn install --frozen-lockfile)
node docs/artifacts/bpmn-process-models/render_gallery.mjs --input miwg --ref miwg-png --out gallery
```

- The script parses the input files with `DOMParser` (jsdom) and never runs them.
- It bundles `render_gallery.entry.tsx` with the UI's own esbuild, so the drawing comes from the code the
  app ships.
- PNGs come from Playwright's Chromium when it is installed, and from macOS `qlmanage -t -s 1600`
  otherwise.
- A reference for model `X.0` is looked up as `X.0.png`, then `X.<n>.png` for further diagrams, then
  `X.0.<n+1>.png`. `--ref` is optional.

On 2026-11-09 every model drew with the reference's structure. Two things were missing: the envelope on
a message flow whose message is visible, and a group's category label. Long task labels can overlap the
task-type icon.
