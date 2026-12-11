const GLOSSARY_TERM_PATCH_PAYLOAD = [
  {
    op: 'add',
    path: '/synonyms/0',
    value: 'test-synonym',
  },
  {
    op: 'add',
    path: '/references/0',
    value: {
      name: 'reference1',
      endpoint: 'https://example.com',
    },
  },
  {
    op: 'add',
    path: '/tags/0',
    value: {
      labelType: 'Manual',
      state: 'Confirmed',
      source: 'Classification',
      tagFQN: 'PersonalData.SpecialCategory',
    },
  },
  {
    op: 'add',
    path: '/tags/1',
    value: {
      labelType: 'Manual',
      state: 'Confirmed',
      source: 'Classification',
      tagFQN: 'PII.Sensitive',
    },
  },
  {
    op: 'replace',
    path: '/description',
    value: 'Description for newly added glossaryTerm',
  },
];
