import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { resolve } from 'path';

export default defineConfig({
  plugins: [react()],
  define: {
    'process.env.NODE_ENV': '"production"',
  },
  build: {
    outDir: 'dist-android',
    emptyOutDir: true,
    copyPublicDir: false,
    cssCodeSplit: false,
    minify: 'esbuild',
    lib: {
      entry: resolve(__dirname, 'src/android/androidEntry.jsx'),
      name: 'AiubPlusAndroid',
      formats: ['iife'],
      fileName: () => 'aiub_plus.js',
    },
    rollupOptions: {
      output: {
        inlineDynamicImports: true,
        assetFileNames: (assetInfo) => {
          if (assetInfo.name && assetInfo.name.endsWith('.css')) {
            return 'aiub_plus.css';
          }
          return '[name][extname]';
        },
      },
    },
  },
});
