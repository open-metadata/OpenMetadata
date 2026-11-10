"""Measure BPMN XML size against a compact agent-facing outline.

Usage: python3 -I outline.py <dir-with-.bpmn-files> [--dump <file.bpmn>]
"""

import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL"
DI = "http://www.omg.org/spec/BPMN/20100524/DI"

FLOW_NODE_TAGS = {
    "startEvent", "endEvent", "intermediateCatchEvent", "intermediateThrowEvent",
    "boundaryEvent", "task", "userTask", "serviceTask", "sendTask", "receiveTask",
    "manualTask", "businessRuleTask", "scriptTask", "callActivity", "subProcess",
    "transaction", "adHocSubProcess", "exclusiveGateway", "inclusiveGateway",
    "parallelGateway", "eventBasedGateway", "complexGateway",
}
DATA_TAGS = {"dataObject", "dataObjectReference", "dataStoreReference", "dataStore"}


def local(tag):
    return tag.split("}", 1)[1] if "}" in tag else tag


def ns(tag):
    return tag[1:].split("}", 1)[0] if tag.startswith("{") else ""


def text_of(el, name):
    child = el.find(f"{{{BPMN}}}{name}")
    return child.text.strip() if child is not None and child.text else None


def event_kind(el):
    for child in el:
        if local(child.tag).endswith("EventDefinition"):
            return local(child.tag).removesuffix("EventDefinition")
    return None


def outline_process(proc, names):
    lanes = {}
    for lane in proc.iter(f"{{{BPMN}}}lane"):
        for ref in lane.findall(f"{{{BPMN}}}flowNodeRef"):
            lanes[ref.text.strip()] = lane.get("name") or lane.get("id")

    steps, flows, data = [], [], []
    for el in proc.iter():
        kind = local(el.tag)
        if ns(el.tag) != BPMN:
            continue
        if kind in FLOW_NODE_TAGS:
            step = {"id": el.get("id"), "type": kind, "name": el.get("name")}
            if lanes.get(el.get("id")):
                step["lane"] = lanes[el.get("id")]
            if event_kind(el):
                step["trigger"] = event_kind(el)
            if el.get("attachedToRef"):
                step["attachedTo"] = el.get("attachedToRef")
            reads = [
                a.findtext(f"{{{BPMN}}}sourceRef", "").strip()
                for a in el.findall(f"{{{BPMN}}}dataInputAssociation")
            ]
            writes = [
                a.findtext(f"{{{BPMN}}}targetRef", "").strip()
                for a in el.findall(f"{{{BPMN}}}dataOutputAssociation")
            ]
            if any(reads):
                step["reads"] = [r for r in reads if r]
            if any(writes):
                step["writes"] = [w for w in writes if w]
            doc = text_of(el, "documentation")
            if doc:
                step["doc"] = doc
            steps.append({k: v for k, v in step.items() if v})
        elif kind == "sequenceFlow":
            flow = {"from": el.get("sourceRef"), "to": el.get("targetRef")}
            if el.get("name"):
                flow["label"] = el.get("name")
            cond = el.find(f"{{{BPMN}}}conditionExpression")
            if cond is not None and cond.text and cond.text.strip():
                flow["condition"] = cond.text.strip()
            flows.append(flow)
        elif kind in DATA_TAGS:
            data.append({"id": el.get("id"), "type": kind, "name": el.get("name")})
    return {
        "id": proc.get("id"),
        "name": proc.get("name") or names.get(proc.get("id")),
        "steps": steps,
        "flows": flows,
        "data": [d for d in data if d.get("name")],
    }


def outline(root):
    participants = {
        p.get("processRef"): p.get("name")
        for p in root.iter(f"{{{BPMN}}}participant")
        if p.get("processRef")
    }
    processes = [
        outline_process(p, participants) for p in root.findall(f"{{{BPMN}}}process")
    ]
    messages = [
        {"from": m.get("sourceRef"), "to": m.get("targetRef"), "label": m.get("name")}
        for m in root.iter(f"{{{BPMN}}}messageFlow")
    ]
    return {"processes": processes, "messageFlows": messages}


def measure(path):
    raw = path.read_bytes()
    root = ET.fromstring(raw)
    di_bytes = sum(
        len(ET.tostring(d)) for d in root.findall(f"{{{DI}}}BPMNDiagram")
    )
    for d in root.findall(f"{{{DI}}}BPMNDiagram"):
        root.remove(d)
    semantic_bytes = len(ET.tostring(root))
    out = outline(ET.fromstring(raw))
    outline_bytes = len(json.dumps(out, separators=(",", ":")).encode())
    nodes = sum(len(p["steps"]) for p in out["processes"])
    flows = sum(len(p["flows"]) for p in out["processes"])
    return {
        "file": path.name,
        "xml": len(raw),
        "di": di_bytes,
        "semanticOnly": semantic_bytes,
        "outline": outline_bytes,
        "nodes": nodes,
        "flows": flows,
        "processes": len(out["processes"]),
    }


def main():
    target = Path(sys.argv[1])
    if "--dump" in sys.argv:
        f = target / sys.argv[sys.argv.index("--dump") + 1]
        print(json.dumps(outline(ET.fromstring(f.read_bytes())), indent=1)[:4000])
        return
    rows = [measure(p) for p in sorted(target.glob("*.bpmn"))]
    print(f"{'file':<12}{'xml':>8}{'di':>8}{'sem':>8}{'outline':>9}{'xml/out':>9}{'nodes':>7}{'flows':>7}{'procs':>7}")
    for r in rows:
        print(
            f"{r['file']:<12}{r['xml']:>8}{r['di']:>8}{r['semanticOnly']:>8}{r['outline']:>9}"
            f"{r['xml'] / r['outline']:>9.1f}{r['nodes']:>7}{r['flows']:>7}{r['processes']:>7}"
        )
    tx = sum(r["xml"] for r in rows)
    to = sum(r["outline"] for r in rows)
    td = sum(r["di"] for r in rows)
    print(f"TOTAL xml={tx} di={td} ({td / tx:.0%} of xml) outline={to} ratio={tx / to:.1f}x")


if __name__ == "__main__":
    main()
