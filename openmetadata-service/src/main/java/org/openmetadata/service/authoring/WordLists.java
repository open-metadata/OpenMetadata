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
package org.openmetadata.service.authoring;

import java.util.ArrayDeque;
import java.util.Deque;
import org.jsoup.nodes.Element;

/**
 * Builds nested lists from the paragraphs of a Word document, which only say how deep each one is.
 */
final class WordLists {
  private final Element content;

  /** The open lists, the innermost first. */
  private final Deque<Element> open = new ArrayDeque<>();

  WordLists(Element content) {
    this.content = content;
  }

  void end() {
    open.clear();
  }

  void add(int depth, boolean isOrdered, Element text) {
    String name = isOrdered ? "ol" : "ul";
    while (open.size() > depth + 1) {
      open.pop();
    }
    if (open.size() == depth + 1 && !open.peek().nameIs(name)) {
      open.pop();
    }
    while (open.size() <= depth) {
      open.push(parentOfNext().appendElement(name));
    }
    open.peek().appendElement("li").appendChild(text);
  }

  private Element parentOfNext() {
    Element list = open.peek();
    Element parent = content;
    if (list != null) {
      parent = list.lastElementChild() == null ? list.appendElement("li") : list.lastElementChild();
    }
    return parent;
  }
}
