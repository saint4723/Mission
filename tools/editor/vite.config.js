import { defineConfig } from 'vite';
import preact from '@preact/preset-vite';
import { viteSingleFile } from 'vite-plugin-singlefile';

// 빌드 결과는 파일 하나(mission-editor.html)라서 더블클릭으로 열 수 있다.
export default defineConfig({
  plugins: [preact(), viteSingleFile()],
  server: { fs: { allow: ['../..'] } },
  build: { outDir: 'dist', emptyOutDir: true },
});
