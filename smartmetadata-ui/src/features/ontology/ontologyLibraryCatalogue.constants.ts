/** Official OntologyLibraryCatalogue.constants: pack presentation and industry filters. */

export const INDUSTRY_FINANCE = 'finance';
export const INDUSTRY_HEALTHCARE = 'healthcare';
export const INDUSTRY_HUMAN_RESOURCES = 'human-resources';
export const INDUSTRY_MANUFACTURING = 'manufacturing';
export const INDUSTRY_RETAIL = 'retail';
export const INDUSTRY_SUPPLY_CHAIN = 'supply-chain';

export type OntologyPackIndustry =
  | typeof INDUSTRY_FINANCE
  | typeof INDUSTRY_HEALTHCARE
  | typeof INDUSTRY_HUMAN_RESOURCES
  | typeof INDUSTRY_MANUFACTURING
  | typeof INDUSTRY_RETAIL
  | typeof INDUSTRY_SUPPLY_CHAIN;

type PackPresentation = {
  titleKey: string;
  order: number;
  iconClass: string;
  mark?: string;
};

export const PACK_PRESENTATION: Readonly<Partial<Record<string, PackPresentation>>> = {
  fibo: {
    titleKey: 'label.ontology-library-financial-services',
    order: 0,
    iconClass: 'ontology-pack-icon--fibo',
  },
  fhir: {
    titleKey: 'label.ontology-library-healthcare',
    order: 1,
    iconClass: 'ontology-pack-icon--fhir',
  },
  'isa-95': {
    titleKey: 'label.ontology-library-manufacturing',
    order: 2,
    iconClass: 'ontology-pack-icon--isa-95',
    mark: 'ISA95',
  },
  'hr-open': {
    titleKey: 'label.ontology-library-human-resources',
    order: 3,
    iconClass: 'ontology-pack-icon--hr-open',
    mark: 'HR',
  },
  gs1: {
    titleKey: 'label.ontology-library-retail-and-commerce',
    order: 4,
    iconClass: 'ontology-pack-icon--gs1',
  },
  epcis: {
    titleKey: 'label.ontology-library-supply-chain-title',
    order: 5,
    iconClass: 'ontology-pack-icon--epcis',
  },
};

export const INDUSTRY_ORDER: OntologyPackIndustry[] = [
  INDUSTRY_FINANCE,
  INDUSTRY_HEALTHCARE,
  INDUSTRY_MANUFACTURING,
  INDUSTRY_HUMAN_RESOURCES,
  INDUSTRY_RETAIL,
  INDUSTRY_SUPPLY_CHAIN,
];

export const INDUSTRY_LABEL_KEY: Record<OntologyPackIndustry, string> = {
  [INDUSTRY_FINANCE]: 'label.ontology-library-finance',
  [INDUSTRY_HEALTHCARE]: 'label.ontology-library-healthcare',
  [INDUSTRY_MANUFACTURING]: 'label.ontology-library-manufacturing',
  [INDUSTRY_HUMAN_RESOURCES]: 'label.ontology-library-hr',
  [INDUSTRY_RETAIL]: 'label.ontology-library-retail',
  [INDUSTRY_SUPPLY_CHAIN]: 'label.ontology-library-supply-chain',
};

export const ALL_FILTER_ID = 'all';
