# Copyright 2026 Collate.
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
# http://www.apache.org/licenses/LICENSE-2.0
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#  Copyright 2026 Collate.
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Writes the business process templates (.bpmn with diagram layout) from the prototype's seeds.

Usage: python3 -I scripts/generate-business-process-templates.py <prototype page script> [output dir]

The prototype script is data to read, never code to run: the seeds in makeTemplate() and the TYPES
table are parsed as JavaScript literals. The output directory defaults to
src/components/governance/businessProcess/BusinessProcessExchange/templates.
Data asset links, domains and owners of the seeds name assets that exist only in the prototype, so
the templates keep the process category and drop the rest.
"""

import re
import sys
from pathlib import Path
from xml.sax.saxutils import escape, quoteattr

OM_NS = "https://open-metadata.org/schema/bpmn"
DEFAULT_OUT = (
    Path(__file__).resolve().parent.parent
    / "src/components/governance/businessProcess/BusinessProcessExchange/templates"
)
FILES = {
    "blank": "blank.bpmn",
    "o2c": "order-to-cash.bpmn",
    "p2p": "procure-to-pay.bpmn",
    "onboard": "employee-onboarding.bpmn",
}


class Calls:
    """A JavaScript call expression such as N('id', 'task', 'Name', 1, 2, {})."""

    def __init__(self, name, args):
        self.name, self.args = name, args


class Reader:
    def __init__(self, text, pos=0):
        self.text, self.pos = text, pos

    def skip(self):
        while self.pos < len(self.text) and self.text[self.pos] in " \t\r\n":
            self.pos += 1

    def peek(self):
        self.skip()
        return self.text[self.pos]

    def take(self, char):
        self.skip()
        if self.text[self.pos] != char:
            raise ValueError(f"expected {char!r} at {self.pos}: {self.text[self.pos:self.pos + 40]!r}")
        self.pos += 1

    def value(self):
        c = self.peek()
        if c == "{":
            return self.obj()
        if c == "[":
            return self.array()
        if c in "'\"":
            return self.string()
        m = re.compile(r"-?\d+(?:\.\d+)?").match(self.text, self.pos)
        if m:
            self.pos = m.end()
            return float(m.group()) if "." in m.group() else int(m.group())
        m = re.compile(r"[A-Za-z_$][\w$]*").match(self.text, self.pos)
        if not m:
            raise ValueError(f"unexpected {self.text[self.pos:self.pos + 40]!r}")
        self.pos = m.end()
        word = m.group()
        if word in ("true", "false"):
            return word == "true"
        if self.peek() == "(":
            return Calls(word, self.args())
        raise ValueError(f"unsupported identifier {word}")

    def string(self):
        quote = self.text[self.pos]
        self.pos += 1
        out = []
        while self.text[self.pos] != quote:
            if self.text[self.pos] == "\\":
                self.pos += 1
            out.append(self.text[self.pos])
            self.pos += 1
        self.pos += 1
        return "".join(out)

    def args(self):
        self.take("(")
        items = []
        while self.peek() != ")":
            items.append(self.value())
            if self.peek() == ",":
                self.take(",")
        self.take(")")
        return items

    def array(self):
        self.take("[")
        items = []
        while self.peek() != "]":
            items.append(self.value())
            if self.peek() == ",":
                self.take(",")
        self.take("]")
        return items

    def obj(self):
        self.take("{")
        out = {}
        while self.peek() != "}":
            self.skip()
            key = re.compile(r"[A-Za-z_$][\w$]*").match(self.text, self.pos)
            self.pos = key.end()
            self.take(":")
            out[key.group()] = self.value()
            if self.peek() == ",":
                self.take(",")
        self.take("}")
        return out


def parse_types(script):
    start = script.index("const TYPES = ") + len("const TYPES = ")
    return Reader(script, start).value()


def seeds(script, types):
    body_start = script.index("function makeTemplate(kind) {")
    body = script[body_start : script.index("function libEntry", body_start)]
    found = {}
    for m in re.finditer(r"return \{", body):
        before = body[: m.start()]
        branch = re.findall(r"kind === '(\w+)'", before[before.rfind("\n") :])
        key = branch[-1] if branch else "o2c"
        literal = Reader(body, m.end() - 1).value()
        found[key] = build(literal, types)
    return found


def node(call, types):
    if call.name == "LN":
        ident, name, y, width = call.args
        return {"id": ident, "type": "lane", "name": name, "x": 0, "y": y, "w": width, "h": 170, "props": {}}
    ident, kind, name, x, y = call.args[:5]
    size = types[kind]
    return {
        "id": ident, "type": kind, "name": name, "x": x, "y": y,
        "w": size["w"], "h": size["h"], "props": call.args[5] if len(call.args) > 5 else {},
    }


def edge(call):
    ident, source, target = call.args[:3]
    rest = call.args[3:] + ["", "", False]
    return {"id": ident, "source": source, "target": target, "name": rest[0], "condition": rest[1], "isDefault": bool(rest[2])}


def build(literal, types):
    return {
        "nodes": [node(c, types) for c in literal["nodes"]],
        "edges": [edge(c) for c in literal["edges"]],
        "meta": literal["meta"],
        "types": types,
    }


def center(n):
    return n["x"] + n["w"] / 2, n["y"] + n["h"] / 2


def is_gateway(n, types):
    return types[n["type"]]["cat"] == "gateway"


def route(a, b, types):
    """Port of the prototype's orthogonal routing."""
    acx, acy = center(a)
    bcx, bcy = center(b)
    dx, dy = bcx - acx, bcy - acy
    if is_gateway(a, types) and abs(dy) > a["h"] / 2 and b["x"] > a["x"] + a["w"] / 2:
        sy = a["y"] + a["h"] if dy > 0 else a["y"]
        return [(acx, sy), (acx, bcy), (b["x"], bcy)]
    if b["x"] >= a["x"] + a["w"] + 20:
        sx, ex = a["x"] + a["w"], b["x"]
        if abs(dy) < 1:
            return [(sx, acy), (ex, acy)]
        if is_gateway(b, types) and abs(dy) > b["h"] / 2:
            ey = b["y"] if dy > 0 else b["y"] + b["h"]
            return [(sx, acy), (bcx, acy), (bcx, ey)]
        mx = round((sx + ex) / 2)
        return [(sx, acy), (mx, acy), (mx, bcy), (ex, bcy)]
    if abs(dy) > (a["h"] + b["h"]) / 2 + 20:
        down = dy > 0
        sy = a["y"] + a["h"] if down else a["y"]
        ey = b["y"] if down else b["y"] + b["h"]
        if abs(dx) < 1:
            return [(acx, sy), (acx, ey)]
        my = round((sy + ey) / 2)
        return [(acx, sy), (acx, my), (bcx, my), (bcx, ey)]
    by = max(a["y"] + a["h"], b["y"] + b["h"]) + 40
    return [(acx, a["y"] + a["h"]), (acx, by), (bcx, by), (bcx, b["y"] + b["h"])]


def attr(name, value):
    return f" {name}={quoteattr(str(value))}"


def in_lane(n, lane):
    cx, cy = center(n)
    return lane["x"] < cx < lane["x"] + lane["w"] and lane["y"] < cy < lane["y"] + lane["h"]


PROPERTY_NAMES = {
    "performer": "performer",
    "duration": "targetTime",
    "impl": "implementationType",
    "implValue": "implementation",
    "decisionRef": "decisionRef",
}


def semantic(n, edges, types):
    kind = types[n["type"]]
    tag = "bpmn:" + kind["bpmn"]
    props = n["props"]
    if n["type"] == "textAnnotation":
        return [f"    <bpmn:textAnnotation{attr('id', n['id'])}>", f"      <bpmn:text>{escape(n['name'])}</bpmn:text>", "    </bpmn:textAnnotation>"]
    if kind["cat"] == "artifact":
        if n["type"] == "dataStore":
            return [f"    <bpmn:dataStoreReference{attr('id', n['id'])}{attr('name', n['name'])}{attr('dataStoreRef', n['id'] + '_store')} />"]
        return [
            f"    <bpmn:dataObject{attr('id', n['id'] + '_object')} />",
            f"    <bpmn:dataObjectReference{attr('id', n['id'])}{attr('name', n['name'])}{attr('dataObjectRef', n['id'] + '_object')} />",
        ]
    attrs = attr("id", n["id"]) + (attr("name", n["name"]) if n["name"] else "")
    default = next((e for e in edges if e["source"] == n["id"] and e["isDefault"]), None)
    if default and kind["cat"] == "gateway":
        attrs += attr("default", default["id"])
    body = []
    properties = [(PROPERTY_NAMES[k], props[k]) for k in PROPERTY_NAMES if props.get(k)]
    if properties:
        body.append("      <bpmn:extensionElements>")
        body += [f"        <om:property{attr('name', k)}{attr('value', v)} />" for k, v in properties]
        body.append("      </bpmn:extensionElements>")
    body += [f"      <bpmn:incoming>{e['id']}</bpmn:incoming>" for e in edges if e["target"] == n["id"]]
    body += [f"      <bpmn:outgoing>{e['id']}</bpmn:outgoing>" for e in edges if e["source"] == n["id"]]
    if n["type"] == "intermediateTimer":
        body += [
            "      <bpmn:timerEventDefinition>",
            f"        <bpmn:timeDuration xsi:type=\"bpmn:tFormalExpression\">{props.get('timer') or 'P1D'}</bpmn:timeDuration>",
            "      </bpmn:timerEventDefinition>",
        ]
    if n["type"] == "intermediateMessage":
        body.append("      <bpmn:messageEventDefinition />")
    if not body:
        return [f"    <{tag}{attrs} />"]
    return [f"    <{tag}{attrs}>", *body, f"    </{tag}>"]


def render(seed):
    nodes, edges, meta, types = seed["nodes"], seed["edges"], seed["meta"], seed["types"]
    by_id = {n["id"]: n for n in nodes}
    pid = meta["id"]
    lanes = [n for n in nodes if n["type"] == "lane"]
    out = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"'
        ' xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"'
        ' xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"'
        ' xmlns:di="http://www.omg.org/spec/DD/20100524/DI"'
        f' xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:om="{OM_NS}"'
        f' id="Definitions_{pid}" targetNamespace="https://open-metadata.org/business-processes"'
        ' exporter="Collate Business Process Designer" exporterVersion="1.0">',
    ]
    out += [f"  <bpmn:dataStore{attr('id', n['id'] + '_store')}{attr('name', n['name'])} />" for n in nodes if n["type"] == "dataStore"]
    process = f"  <bpmn:process{attr('id', pid)}{attr('name', meta['name'])} isExecutable=\"false\""
    if meta.get("category"):
        process += f" om:category={quoteattr(meta['category'])}"
    out.append(process + ">")
    if meta.get("description"):
        out.append(f"    <bpmn:documentation>{escape(meta['description'])}</bpmn:documentation>")
    if lanes:
        out.append('    <bpmn:laneSet id="LaneSet_1">')
        for lane in lanes:
            out.append(f"      <bpmn:lane{attr('id', lane['id'])}{attr('name', lane['name'])}>")
            for n in nodes:
                if n["type"] != "lane" and types[n["type"]]["cat"] != "artifact" and in_lane(n, lane):
                    out.append(f"        <bpmn:flowNodeRef>{n['id']}</bpmn:flowNodeRef>")
            out.append("      </bpmn:lane>")
        out.append("    </bpmn:laneSet>")
    for n in nodes:
        if n["type"] != "lane":
            out += semantic(n, edges, types)
    for e in edges:
        head = f"    <bpmn:sequenceFlow{attr('id', e['id'])}{attr('name', e['name']) if e['name'] else ''}{attr('sourceRef', e['source'])}{attr('targetRef', e['target'])}"
        if e["condition"] and not e["isDefault"]:
            out += [head + ">", f"      <bpmn:conditionExpression xsi:type=\"bpmn:tFormalExpression\">{escape(e['condition'])}</bpmn:conditionExpression>", "    </bpmn:sequenceFlow>"]
        else:
            out.append(head + " />")
    out += [
        "  </bpmn:process>",
        '  <bpmndi:BPMNDiagram id="BPMNDiagram_1">',
        f"    <bpmndi:BPMNPlane id=\"BPMNPlane_1\" bpmnElement={quoteattr(pid)}>",
    ]
    for n in nodes:
        flags = ""
        if n["type"] == "exclusiveGateway":
            flags = ' isMarkerVisible="true"'
        elif n["type"] == "lane":
            flags = ' isHorizontal="true"'
        out += [
            f"      <bpmndi:BPMNShape id=\"{n['id']}_di\" bpmnElement={quoteattr(n['id'])}{flags}>",
            f"        <dc:Bounds x=\"{round(n['x'])}\" y=\"{round(n['y'])}\" width=\"{n['w']}\" height=\"{n['h']}\" />",
            "      </bpmndi:BPMNShape>",
        ]
    for e in edges:
        out.append(f"      <bpmndi:BPMNEdge id=\"{e['id']}_di\" bpmnElement={quoteattr(e['id'])}>")
        out += [f"        <di:waypoint x=\"{round(x)}\" y=\"{round(y)}\" />" for x, y in route(by_id[e["source"]], by_id[e["target"]], types)]
        out.append("      </bpmndi:BPMNEdge>")
    out += ["    </bpmndi:BPMNPlane>", "  </bpmndi:BPMNDiagram>", "</bpmn:definitions>", ""]
    return "\n".join(out)


def main():
    script = Path(sys.argv[1]).read_text(encoding="utf-8")
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else DEFAULT_OUT
    out_dir.mkdir(parents=True, exist_ok=True)
    found = seeds(script, parse_types(script))
    for key, file in FILES.items():
        (out_dir / file).write_text(render(found[key]), encoding="utf-8")
        print(f"{file}: {len(found[key]['nodes'])} nodes, {len(found[key]['edges'])} flows")


if __name__ == "__main__":
    main()
