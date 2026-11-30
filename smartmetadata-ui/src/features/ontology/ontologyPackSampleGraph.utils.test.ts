import { describe, expect, it } from 'vitest';
import type { OntologyPackSampleLayoutInput } from './ontologyPackSampleGraph.utils';
import { layoutOntologyPackSample } from './ontologyPackSampleGraph.utils';

const SAMPLE: OntologyPackSampleLayoutInput = {
  concepts: [
    { iri: 'urn:child-b', label: 'Child B' },
    { iri: 'urn:root', label: 'Root' },
    { iri: 'urn:child-a', label: 'Child A' },
  ],
  relations: [
    {
      sourceIri: 'urn:child-b',
      targetIri: 'urn:root',
      propertyIri: 'urn:broader',
      label: 'broader',
    },
    {
      sourceIri: 'urn:child-a',
      targetIri: 'urn:root',
      propertyIri: 'urn:broader',
      label: 'broader',
    },
  ],
};

describe('layoutOntologyPackSample', () => {
  it('places broader concepts above children and draws curved edges', () => {
    const layout = layoutOntologyPackSample(SAMPLE);
    const root = layout.nodes.find((node) => node.iri === 'urn:root');
    const children = layout.nodes.filter((node) => node.iri !== 'urn:root');

    expect(root?.y).toBe(36);
    expect(children.map((node) => node.label)).toEqual(['Child A', 'Child B']);
    expect(children.every((node) => node.y > (root?.y ?? 0))).toBe(true);
    expect(layout.edges).toHaveLength(2);
    expect(layout.edges.every((edge) => edge.path.includes(' C '))).toBe(true);
    expect(layoutOntologyPackSample(SAMPLE)).toEqual(layout);
  });

  it('places a cycle without looping', () => {
    const cycle: OntologyPackSampleLayoutInput = {
      ...SAMPLE,
      concepts: SAMPLE.concepts.slice(0, 2),
      relations: [
        {
          sourceIri: 'urn:child-b',
          targetIri: 'urn:root',
          propertyIri: 'urn:broader',
          label: 'broader',
        },
        {
          sourceIri: 'urn:root',
          targetIri: 'urn:child-b',
          propertyIri: 'urn:broader',
          label: 'broader',
        },
      ],
    };

    expect(layoutOntologyPackSample(cycle).nodes).toHaveLength(2);
  });

  it('keeps shallow sibling nodes apart', () => {
    const shallow: OntologyPackSampleLayoutInput = {
      ...SAMPLE,
      concepts: Array.from({ length: 6 }, (_, index) => ({
        iri: `urn:concept-${index}`,
        label: `Concept ${index}`,
      })),
      relations: [],
    };
    const layout = layoutOntologyPackSample(shallow);

    expect(layout.width).toBeGreaterThan(720);
    expect(layout.nodes.map((node) => node.x)).toEqual(
      [...layout.nodes.map((node) => node.x)].sort((a, b) => a - b),
    );
    expect(
      layout.nodes
        .slice(1)
        .every((node, index) => node.x - layout.nodes[index].x >= layout.nodeWidth + 16),
    ).toBe(true);
  });
});
