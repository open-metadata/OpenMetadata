import type { StorybookConfig } from '@storybook/react-vite';
import remarkGfm from 'remark-gfm';

const config: StorybookConfig = {
  stories: ['../src/**/*.mdx', '../src/**/*.stories.@(js|jsx|mjs|ts|tsx)'],
  addons: [
    '@storybook/addon-links',
    {
      name: '@storybook/addon-docs',
      options: {
        mdxPluginOptions: { mdxCompileOptions: { remarkPlugins: [remarkGfm] } },
      },
    },
    '@storybook/addon-mcp',
  ],
  framework: {
    name: '@storybook/react-vite',
    options: {},
  },
  docs: {},
  viteFinal: async (viteConfig) => {
    // vite.config.ts externalizes deps for the library build so consumers don't
    // bundle them twice.  Storybook's static output must be fully self-contained,
    // so we clear those externals here.
    if (viteConfig.build?.rollupOptions) {
      viteConfig.build.rollupOptions.external = [];
    }
    return viteConfig;
  },
  storySorts: [
    {
      order: [
        'Guides',
        ['Start here', 'AI mode page patterns'],
        'Foundations',
        ['Typography rules'],
        'Patterns',
      ],
    },
  ],
};
export default config;
