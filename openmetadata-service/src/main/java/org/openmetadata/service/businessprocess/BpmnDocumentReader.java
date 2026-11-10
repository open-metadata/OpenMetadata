package org.openmetadata.service.businessprocess;

import java.nio.charset.Charset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.openmetadata.service.businessprocess.BpmnGraph.Participant;
import org.openmetadata.service.businessprocess.BpmnGraph.Process;
import org.openmetadata.service.businessprocess.BpmnKind.EventDefinition;
import org.openmetadata.service.businessprocess.GraphAssembler.DataBuilder;
import org.openmetadata.service.businessprocess.GraphAssembler.FlowBuilder;
import org.openmetadata.service.businessprocess.GraphAssembler.LaneBuilder;
import org.openmetadata.service.businessprocess.GraphAssembler.NodeBuilder;

/**
 * Reads a BPMN 2.0 document into a {@link BpmnGraph}. A pure function of the bytes: the parser never
 * resolves a DTD, entity or external reference, and each limit is enforced while streaming.
 */
public final class BpmnDocumentReader {
  public static final int VERSION = 3;
  public static final int MAX_BYTES = 5 * 1024 * 1024;
  public static final int MAX_DOCUMENTATION_CHARS = 8_000;

  /** The platform's entity names stop at 256 characters, so a step name or an id does too. */
  public static final int MAX_LABEL_CHARS = 256;

  public static final String DOCUMENT_TOO_LARGE = "document-too-large";
  public static final String DTD_NOT_ALLOWED = "dtd-not-allowed";
  public static final String PROCESSING_INSTRUCTION_NOT_ALLOWED =
      "processing-instruction-not-allowed";
  public static final String WRONG_ROOT = "root-not-bpmn-definitions";
  public static final String LIMIT_EXCEEDED = "limit-exceeded";
  public static final String MALFORMED_XML = "malformed-xml";
  public static final String DUPLICATE_LINKABLE_ID = "duplicate-linkable-id";
  public static final String OM_LINKS_IN_DOCUMENT = "om-links-in-document";

  static final String MODEL_NS = "http://www.omg.org/spec/BPMN/20100524/MODEL";
  static final String DI_NS = "http://www.omg.org/spec/BPMN/20100524/DI";

  private static final String DEFINITIONS = "definitions";
  private static final String PROCESS = "process";
  private static final String ID = "id";
  private static final String NAME = "name";
  private static final String CONDITION_EXPRESSION = "conditionExpression";
  private static final String FLOW_NODE_REF = "flowNodeRef";
  private static final String DATA_STORE_REF = "dataStoreRef";
  private static final String DATA_OBJECT_REF = "dataObjectRef";
  private static final Runnable NO_CLOSE_ACTION = () -> {};
  private static final String EXTENSION_ELEMENTS = "extensionElements";
  private static final String DOCUMENTATION = "documentation";
  private static final String SEQUENCE_FLOW = "sequenceFlow";
  private static final String MESSAGE_FLOW = "messageFlow";
  private static final String SOURCE_REF = "sourceRef";
  private static final String TARGET_REF = "targetRef";
  private static final String DATA_INPUT_ASSOCIATION = "dataInputAssociation";
  private static final String DATA_OUTPUT_ASSOCIATION = "dataOutputAssociation";
  private static final Set<String> TEXT_FORMS =
      Set.of(
          DOCUMENTATION,
          CONDITION_EXPRESSION,
          SOURCE_REF,
          TARGET_REF,
          FLOW_NODE_REF,
          DATA_STORE_REF,
          DATA_OBJECT_REF);
  private static final Set<String> CONTAINERS =
      Set.of(
          PROCESS, "subProcess", "transaction", "adHocSubProcess", "collaboration", "choreography");
  private static final Set<String> STRUCTURE =
      Set.of(
          "laneSet",
          "ioSpecification",
          "property",
          "auditing",
          "monitoring",
          "performer",
          "potentialOwner",
          "humanPerformer",
          "resourceRole",
          "correlationSubscription",
          "supports",
          "standardLoopCharacteristics",
          "multiInstanceLoopCharacteristics");

  public sealed interface Result permits Parsed, Rejected {}

  public record Parsed(BpmnGraph graph, Facts facts, List<String> warnings, int warningCount)
      implements Result {}

  public record Rejected(List<String> errors) implements Result {}

  public record Facts(
      String encoding, String exporter, String exporterVersion, boolean hasDiagram) {}

  private BpmnDocumentReader() {}

  public static Result read(byte[] xml) {
    return xml.length > MAX_BYTES
        ? new Rejected(List.of(DOCUMENT_TOO_LARGE + ": the limit is 5 MiB"))
        : readWithinLimit(xml);
  }

  private static Result readWithinLimit(byte[] xml) {
    try {
      return new Run().parse(xml);
    } catch (Rejection rejection) {
      return new Rejected(List.of(rejection.getMessage()));
    }
  }

  /** The part of a QName reference after the prefix; ids are matched by their local part. */
  private static String localPart(String reference) {
    if (reference == null) {
      return null;
    }
    String trimmed = reference.trim();
    return trimmed.substring(trimmed.lastIndexOf(':') + 1);
  }

  private static final class Rejection extends RuntimeException {
    Rejection(String message) {
      super(message, null, false, false);
    }
  }

  private record Frame(String name, Runnable onClose) {}

  private static final class Run {
    final GraphAssembler assembly = new GraphAssembler();
    final IdRegistry ids = new IdRegistry(assembly);
    final Deque<Frame> frames = new ArrayDeque<>();
    final Deque<NodeBuilder> openNodes = new ArrayDeque<>();
    final Deque<LaneBuilder> openLanes = new ArrayDeque<>();
    final StringBuilder text = new StringBuilder();
    XMLStreamReader reader;
    String encoding;
    String exporter;
    String exporterVersion;
    boolean hasDiagram;
    boolean rootSeen;
    String processId;
    FlowBuilder openFlow;
    DataBuilder openData;
    NodeBuilder extensionOwner;
    int skipDepth;
    Consumer<String> textSink;

    Result parse(byte[] xml) {
      streamDocument(xml);
      return ids.errors().isEmpty()
          ? assembly.build(new Facts(encoding, exporter, exporterVersion, hasDiagram), ids.ids())
          : new Rejected(ids.errors());
    }

    void streamDocument(byte[] xml) {
      try {
        reader = BpmnXmlInput.open(xml);
        encoding = detectEncoding();
        while (reader.hasNext()) {
          dispatch(reader.next());
        }
        reader.close();
      } catch (XMLStreamException e) {
        throw new Rejection(BpmnXmlInput.describe(e));
      }
      if (!rootSeen) {
        throw new Rejection(MALFORMED_XML + ": no root element");
      }
    }

    /**
     * The declared encoding, unless the stream was decoded with a different charset. A declaration
     * of "UTF-16" says nothing of byte order, and a document without a byte order mark is read in
     * the order its first bytes show, so the declared name would decode it the wrong way round.
     */
    String detectEncoding() {
      String declared = reader.getCharacterEncodingScheme();
      String decodedWith = reader.getEncoding();
      return declared == null || (decodedWith != null && !sameCharset(declared, decodedWith))
          ? Objects.requireNonNullElse(decodedWith, "UTF-8")
          : declared;
    }

    boolean sameCharset(String declared, String decodedWith) {
      try {
        return Charset.forName(declared).equals(Charset.forName(decodedWith));
      } catch (IllegalArgumentException unknown) {
        return true;
      }
    }

    void dispatch(int event) {
      switch (event) {
        case XMLStreamConstants.DTD -> throw new Rejection(DTD_NOT_ALLOWED);
        case XMLStreamConstants.PROCESSING_INSTRUCTION -> throw new Rejection(
            PROCESSING_INSTRUCTION_NOT_ALLOWED + ": " + reader.getPITarget());
        case XMLStreamConstants.START_ELEMENT -> start();
        case XMLStreamConstants.END_ELEMENT -> end();
        case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
          if (textSink != null) {
            text.append(reader.getText());
          }
        }
        default -> {}
      }
    }

    /** Inside a skipped or text-capturing element, every nested start only deepens the count. */
    void start() {
      String namespace = reader.getNamespaceURI();
      String name = reader.getLocalName();
      if (OmExtension.NAMESPACE.equals(namespace)) {
        startOmElement(name);
      }
      if (skipDepth > 0) {
        skipDepth++;
      } else {
        startElement(namespace, name);
      }
    }

    /** OpenMetadata's own elements are the one thing read inside a skipped subtree. */
    void startOmElement(String name) {
      if (OmExtension.DATA_ASSET.equals(name)) {
        throw new Rejection(
            OM_LINKS_IN_DOCUMENT + ": om:dataAsset is not allowed, links are saved through /links");
      }
      if (OmExtension.PROPERTY.equals(name) && skipDepth == 1 && extensionOwner != null) {
        OmExtension.addProperty(extensionOwner, attribute(NAME), attribute(OmExtension.VALUE))
            .ifPresent(assembly::warn);
      }
    }

    void startElement(String namespace, String name) {
      if (!rootSeen) {
        openRoot(namespace, name);
      } else if (DI_NS.equals(namespace)) {
        startDiagramElement(name);
      } else if (!MODEL_NS.equals(namespace)) {
        skipDepth = 1;
      } else if (EXTENSION_ELEMENTS.equals(name)) {
        extensionOwner = flowNode(frames.peek().name());
        skipDepth = 1;
      } else {
        startModelElement(name);
      }
    }

    void end() {
      if (skipDepth > 0) {
        skipDepth--;
        if (skipDepth == 0) {
          finishText();
          extensionOwner = null;
        }
      } else {
        frames.pop().onClose().run();
      }
    }

    void finishText() {
      if (textSink != null) {
        textSink.accept(text.toString().strip());
        textSink = null;
      }
    }

    void openRoot(String namespace, String name) {
      rootSeen = true;
      if (!MODEL_NS.equals(namespace) || !DEFINITIONS.equals(name)) {
        throw new Rejection(WRONG_ROOT);
      }
      exporter = attribute("exporter");
      exporterVersion = attribute("exporterVersion");
      frames.push(new Frame(name, NO_CLOSE_ACTION));
    }

    String attribute(String name) {
      return reader.getAttributeValue(null, name);
    }

    /** A name the graph carries into link rows, outlines and issues; the document keeps it whole. */
    String label(String name) {
      String value = attribute(name);
      return value == null || value.length() <= MAX_LABEL_CHARS
          ? value
          : value.substring(0, MAX_LABEL_CHARS);
    }

    void registerId(String name) {
      ids.register(attribute(ID), name);
    }

    void startDiagramElement(String name) {
      registerId(name);
      hasDiagram |= "BPMNDiagram".equals(name);
      String element = attribute("bpmnElement");
      if (element != null) {
        assembly.diagramRefs.add(localPart(element));
      }
      frames.push(new Frame(name, NO_CLOSE_ACTION));
    }

    void startModelElement(String name) {
      registerId(name);
      BpmnKind kind = BpmnKind.ofElement(name);
      if (lacksRequiredId(name, kind)) {
        assembly.warn(name + " without an id is ignored");
        skipDepth = 1;
      } else if (TEXT_FORMS.contains(name)) {
        startTextForm(name);
      } else {
        frames.push(new Frame(name, open(name, kind)));
      }
    }

    boolean lacksRequiredId(String name, BpmnKind kind) {
      boolean needsId = kind != null || PROCESS.equals(name) || isFlowElement(name);
      return needsId && attribute(ID) == null;
    }

    static boolean isFlowElement(String name) {
      return SEQUENCE_FLOW.equals(name) || MESSAGE_FLOW.equals(name);
    }

    /** A text form is captured only where its context exists; elsewhere it is skipped whole. */
    void startTextForm(String name) {
      textSink = textSinkFor(name, frames.peek().name());
      text.setLength(0);
      skipDepth = 1;
    }

    Consumer<String> textSinkFor(String name, String parent) {
      return switch (name) {
        case DOCUMENTATION -> documentationSink(parent);
        case CONDITION_EXPRESSION -> conditionSink(parent);
        case SOURCE_REF, TARGET_REF -> referenceSink(name, parent);
        case FLOW_NODE_REF -> laneReferenceSink(parent);
        default -> dataReferenceSink(parent);
      };
    }

    /** The open flow node when {@code parent} is its element; null under any other parent. */
    NodeBuilder flowNode(String parent) {
      BpmnKind owner = BpmnKind.ofElement(parent);
      return owner != null && owner.isFlowNode() ? openNodes.peek() : null;
    }

    Consumer<String> documentationSink(String parent) {
      NodeBuilder node = flowNode(parent);
      return node != null ? node::addDocumentation : null;
    }

    Consumer<String> conditionSink(String parent) {
      FlowBuilder flow = openFlow;
      return flow != null && isFlowElement(parent) ? value -> flow.condition = value : null;
    }

    Consumer<String> referenceSink(String name, String parent) {
      return switch (parent) {
        case SEQUENCE_FLOW, MESSAGE_FLOW -> flowEndpointSink(name);
        case DATA_INPUT_ASSOCIATION -> associationSink(SOURCE_REF.equals(name), true);
        case DATA_OUTPUT_ASSOCIATION -> associationSink(TARGET_REF.equals(name), false);
        default -> null;
      };
    }

    Consumer<String> flowEndpointSink(String name) {
      FlowBuilder flow = openFlow;
      boolean isSource = SOURCE_REF.equals(name);
      return flow == null
          ? null
          : value -> {
            String reference = localPart(value);
            if (isSource) {
              flow.source = reference;
            } else {
              flow.target = reference;
            }
          };
    }

    Consumer<String> associationSink(boolean carriesDataElement, boolean isInput) {
      NodeBuilder node = openNodes.peek();
      return node != null && carriesDataElement
          ? value -> (isInput ? node.inputs : node.outputs).add(localPart(value))
          : null;
    }

    Consumer<String> laneReferenceSink(String parent) {
      LaneBuilder lane = openLanes.peek();
      return lane != null && BpmnKind.LANE == BpmnKind.ofElement(parent)
          ? value -> lane.nodeRefs.add(localPart(value))
          : null;
    }

    Consumer<String> dataReferenceSink(String parent) {
      DataBuilder element = openData;
      BpmnKind owner = BpmnKind.ofElement(parent);
      return element != null && owner != null && owner.isData()
          ? value -> element.refId = localPart(value)
          : null;
    }

    Runnable open(String name, BpmnKind kind) {
      return kind == null
          ? openStructure(name)
          : switch (kind.group()) {
            case DATA -> enterData(kind);
            case PARTICIPANT -> kind == BpmnKind.PARTICIPANT ? enterParticipant() : enterLane();
            default -> enterNode(kind);
          };
    }

    Runnable openStructure(String name) {
      return switch (name) {
        case PROCESS -> enterProcess();
        case SEQUENCE_FLOW, MESSAGE_FLOW -> enterFlow(name);
        default -> {
          noteOtherElement(name);
          yield NO_CLOSE_ACTION;
        }
      };
    }

    void noteOtherElement(String name) {
      String parent = frames.peek().name();
      BpmnKind parentKind = BpmnKind.ofElement(parent);
      EventDefinition definition = EventDefinition.ofElement(name);
      if (definition != null && parentKind != null && parentKind.group() == BpmnKind.Group.EVENT) {
        openNodes.peek().addEventDefinition(definition);
      } else if (CONTAINERS.contains(parent) && !STRUCTURE.contains(name)) {
        assembly.skipped.merge(name, 1, Integer::sum);
      }
    }

    Runnable enterProcess() {
      processId = attribute(ID);
      assembly.processes.add(new Process(processId, label(NAME)));
      return () -> processId = null;
    }

    Runnable enterNode(BpmnKind kind) {
      NodeBuilder node = new NodeBuilder();
      node.kind = kind;
      node.id = attribute(ID);
      node.name = label(NAME);
      node.processId = processId;
      node.parentId = openNodes.isEmpty() ? null : openNodes.peek().id;
      node.attachedTo = localPart(attribute("attachedToRef"));
      node.calledElement = localPart(attribute("calledElement"));
      node.triggeredByEvent = Boolean.parseBoolean(attribute("triggeredByEvent"));
      node.isForCompensation = Boolean.parseBoolean(attribute("isForCompensation"));
      if (attribute("default") != null) {
        assembly.defaultFlowIds.add(localPart(attribute("default")));
      }
      assembly.nodes.add(node);
      openNodes.push(node);
      return openNodes::pop;
    }

    Runnable enterData(BpmnKind kind) {
      DataBuilder element = new DataBuilder();
      element.kind = kind;
      element.id = attribute(ID);
      element.name = label(NAME);
      element.isCollection = Boolean.parseBoolean(attribute("isCollection"));
      element.refId =
          localPart(
              attribute(kind == BpmnKind.DATA_STORE_REFERENCE ? DATA_STORE_REF : DATA_OBJECT_REF));
      assembly.data.add(element);
      openData = element;
      return () -> openData = null;
    }

    Runnable enterParticipant() {
      assembly.participants.add(
          new Participant(attribute(ID), label(NAME), localPart(attribute("processRef"))));
      return NO_CLOSE_ACTION;
    }

    Runnable enterLane() {
      LaneBuilder lane = new LaneBuilder();
      lane.id = attribute(ID);
      lane.name = label(NAME);
      lane.processId = processId;
      lane.parentId = openLanes.isEmpty() ? null : openLanes.peek().id;
      lane.depth = openLanes.size();
      assembly.lanes.add(lane);
      openLanes.push(lane);
      return openLanes::pop;
    }

    Runnable enterFlow(String name) {
      FlowBuilder flow = new FlowBuilder();
      flow.message = MESSAGE_FLOW.equals(name);
      flow.id = attribute(ID);
      flow.name = label(NAME);
      flow.source = localPart(attribute(SOURCE_REF));
      flow.target = localPart(attribute(TARGET_REF));
      assembly.flows.add(flow);
      openFlow = flow;
      return () -> openFlow = null;
    }
  }
}
