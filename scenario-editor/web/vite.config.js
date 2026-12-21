import { defineConfig } from 'vite';
import preact from '@preact/preset-vite';

// base './': GitHub Pages의 하위 경로(/Mission/service-editor/)와 로컬 서버(/) 어디서나 열린다.
// 개발 중(npm run dev)에는 /api를 로컬 서버(8080)로 넘긴다.
export default defineConfig({
  base: './',
  plugins: [preact()],
  server: { fs: { allow: ['../..'] }, proxy: { '/api': 'http://localhost:8080' } },
  build: { outDir: 'dist', emptyOutDir: true, chunkSizeWarningLimit: 900 },
});
