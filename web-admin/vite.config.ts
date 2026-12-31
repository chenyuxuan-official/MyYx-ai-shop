import vue from '@vitejs/plugin-vue';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5174,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
  build: {
    chunkSizeWarningLimit: 900,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!/node_modules[\\/]/.test(id)) return undefined;
          if (/node_modules[\\/](qrcode|dijkstrajs|encode-utf8|pngjs)[\\/]/.test(id)) {
            return 'vendor-qrcode';
          }
          if (/node_modules[\\/](vue|@vue)[\\/]/.test(id)) {
            return 'vendor-vue';
          }
          if (/node_modules[\\/](element-plus|@element-plus)[\\/]/.test(id)) {
            return 'vendor-element-plus';
          }
          return 'vendor-misc';
        },
      },
    },
  },
});
