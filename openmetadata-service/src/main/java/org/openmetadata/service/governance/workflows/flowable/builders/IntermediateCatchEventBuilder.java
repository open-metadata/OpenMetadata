package org.openmetadata.service.governance.workflows.flowable.builders;

import org.flowable.bpmn.model.IntermediateCatchEvent;
import org.flowable.bpmn.model.MessageEventDefinition;
import org.flowable.bpmn.model.TimerEventDefinition;
import org.openmetadata.common.utils.CommonUtil;

/** A catch event that waits for a message, or for a timer to fire. */
public class IntermediateCatchEventBuilder
    extends FlowableElementBuilder<IntermediateCatchEventBuilder> {

  private String messageExpression;
  private String timerDuration;

  public IntermediateCatchEventBuilder messageExpression(String messageExpression) {
    this.messageExpression = messageExpression;
    return this;
  }

  /** An ISO-8601 duration, such as {@code PT5S}. */
  public IntermediateCatchEventBuilder timerDuration(String timerDuration) {
    this.timerDuration = timerDuration;
    return this;
  }

  @Override
  public IntermediateCatchEvent build() {
    if (CommonUtil.nullOrEmpty(messageExpression) == CommonUtil.nullOrEmpty(timerDuration)) {
      throw new IllegalStateException(
          "IntermediateCatchEvent requires exactly one of a messageExpression or a timerDuration");
    }
    IntermediateCatchEvent event = new IntermediateCatchEvent();
    event.setId(id);
    event.setName(id);
    event.addEventDefinition(
        CommonUtil.nullOrEmpty(timerDuration) ? messageDefinition() : timerDefinition());
    return event;
  }

  private MessageEventDefinition messageDefinition() {
    MessageEventDefinition messageDefinition = new MessageEventDefinition();
    messageDefinition.setMessageExpression(messageExpression);
    return messageDefinition;
  }

  private TimerEventDefinition timerDefinition() {
    TimerEventDefinition timerDefinition = new TimerEventDefinition();
    timerDefinition.setTimeDuration(timerDuration);
    return timerDefinition;
  }
}
