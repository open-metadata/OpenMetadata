package org.openmetadata.service.businessprocess;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.service.Entity;

/**
 * The BPMN element vocabulary the reader models, with the entity types each kind may link to. A kind
 * with link targets is "linkable": its ids key the stored links, so a duplicate id is an error.
 */
public enum BpmnKind {
  START_EVENT("startEvent", Group.EVENT),
  END_EVENT("endEvent", Group.EVENT),
  INTERMEDIATE_CATCH_EVENT("intermediateCatchEvent", Group.EVENT),
  INTERMEDIATE_THROW_EVENT("intermediateThrowEvent", Group.EVENT),
  BOUNDARY_EVENT("boundaryEvent", Group.EVENT),
  TASK("task", Group.TASK, Targets.TASK),
  USER_TASK("userTask", Group.TASK, Targets.TASK),
  SERVICE_TASK("serviceTask", Group.TASK, Targets.TASK),
  SEND_TASK("sendTask", Group.TASK, Targets.TASK),
  RECEIVE_TASK("receiveTask", Group.TASK, Targets.TASK),
  MANUAL_TASK("manualTask", Group.TASK, Targets.TASK),
  BUSINESS_RULE_TASK("businessRuleTask", Group.TASK, Targets.TASK),
  SCRIPT_TASK("scriptTask", Group.TASK, Targets.TASK),
  CALL_ACTIVITY("callActivity", Group.CALL, Set.of(Entity.BUSINESS_PROCESS)),
  SUB_PROCESS("subProcess", Group.SUB_PROCESS),
  TRANSACTION("transaction", Group.SUB_PROCESS),
  AD_HOC_SUB_PROCESS("adHocSubProcess", Group.SUB_PROCESS),
  EXCLUSIVE_GATEWAY("exclusiveGateway", Group.GATEWAY),
  INCLUSIVE_GATEWAY("inclusiveGateway", Group.GATEWAY),
  PARALLEL_GATEWAY("parallelGateway", Group.GATEWAY),
  EVENT_BASED_GATEWAY("eventBasedGateway", Group.GATEWAY),
  COMPLEX_GATEWAY("complexGateway", Group.GATEWAY),
  DATA_STORE("dataStore", Group.DATA, Targets.DATA),
  DATA_OBJECT("dataObject", Group.DATA, Targets.DATA),
  DATA_STORE_REFERENCE("dataStoreReference", Group.DATA, Targets.DATA),
  DATA_OBJECT_REFERENCE("dataObjectReference", Group.DATA, Targets.DATA),
  DATA_INPUT("dataInput", Group.DATA),
  DATA_OUTPUT("dataOutput", Group.DATA),
  LANE("lane", Group.PARTICIPANT, Targets.PEOPLE),
  PARTICIPANT("participant", Group.PARTICIPANT, Targets.PEOPLE);

  public enum Group {
    EVENT,
    TASK,
    CALL,
    SUB_PROCESS,
    GATEWAY,
    DATA,
    PARTICIPANT
  }

  public enum EventDefinition {
    MESSAGE,
    TIMER,
    ERROR,
    ESCALATION,
    CANCEL,
    COMPENSATE,
    CONDITIONAL,
    LINK,
    SIGNAL,
    TERMINATE,
    MULTIPLE;

    private static final Map<String, EventDefinition> BY_XML_NAME =
        Arrays.stream(values())
            .filter(d -> d != MULTIPLE)
            .collect(
                Collectors.toMap(
                    d -> d.name().toLowerCase(Locale.ROOT) + "EventDefinition",
                    Function.identity()));

    /** Maps an XML element name such as {@code timerEventDefinition}; null for any other name. */
    static EventDefinition ofElement(String xmlName) {
      return BY_XML_NAME.get(xmlName);
    }

    public String value() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  private static final class Targets {
    static final Set<String> DATA =
        Set.of(
            Entity.TABLE,
            Entity.TOPIC,
            Entity.CONTAINER,
            Entity.SEARCH_INDEX,
            Entity.DASHBOARD,
            Entity.DASHBOARD_DATA_MODEL,
            Entity.API_ENDPOINT,
            Entity.MLMODEL,
            Entity.STORED_PROCEDURE,
            Entity.FILE,
            Entity.SPREADSHEET,
            Entity.WORKSHEET);
    static final Set<String> TASK =
        Set.of(Entity.PIPELINE, Entity.API_ENDPOINT, Entity.STORED_PROCEDURE, Entity.MLMODEL);
    static final Set<String> PEOPLE = Set.of(Entity.TEAM, Entity.USER);
  }

  private static final Map<String, BpmnKind> BY_XML_NAME =
      Arrays.stream(values()).collect(Collectors.toMap(k -> k.xmlName, Function.identity()));

  private final String xmlName;
  private final Group group;
  private final Set<String> linkTargets;

  BpmnKind(String xmlName, Group group) {
    this(xmlName, group, Set.of());
  }

  BpmnKind(String xmlName, Group group, Set<String> linkTargets) {
    this.xmlName = xmlName;
    this.group = group;
    this.linkTargets = linkTargets;
  }

  /** The kind for a BPMN local element name, or null when the reader does not model it. */
  public static BpmnKind ofElement(String xmlName) {
    return BY_XML_NAME.get(xmlName);
  }

  public String xmlName() {
    return xmlName;
  }

  public Group group() {
    return group;
  }

  /** Entity types an element of this kind may link to; empty when the kind is not linkable. */
  public Set<String> linkTargets() {
    return linkTargets;
  }

  public boolean isLinkable() {
    return !linkTargets.isEmpty();
  }

  public boolean isFlowNode() {
    return group != Group.DATA && group != Group.PARTICIPANT;
  }

  public boolean isData() {
    return group == Group.DATA;
  }
}
