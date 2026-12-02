import type { StorybookConfig } from '@storybook/react-vite';
import remarkGfm from 'remark-gfm';

const config: StorybookConfig = {
  stories: ['../src/**/*.mdx', '../src/**/*.stories.@(js|jsx|mjs|ts|tsx)'],
  addons: [
    '@storybook/addon-links',
    // Docs is configured on its own so MDX gets GFM tables: the Foundations
    // and Guides pages are mostly tables.
    { name: '@storybook/addon-essentials', options: { docs: false } },
    {
      name: '@storybook/addon-docs',
      options: {
        mdxPluginOptions: { mdxCompileOptions: { remarkPlugins: [remarkGfm] } },
      },
    },
    '@storybook/addon-interactions',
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
};
export default config;
