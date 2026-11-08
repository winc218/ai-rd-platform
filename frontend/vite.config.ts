import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// 后端地址可通过环境变量覆盖（默认 8080）
const apiTarget = process.env.VITE_API_TARGET || 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    // tokens-B.json 在仓库 docs/ 下（frontend 之外），dev 需显式允许读取上级目录
    fs: {
      allow: ['..'],
    },
    proxy: {
      '/api': {
        target: apiTarget,
        changeOrigin: true,
      },
    },
  },
});
