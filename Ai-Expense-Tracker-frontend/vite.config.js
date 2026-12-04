import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import path from 'path'

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
  },
  server: {
    port: 3000,
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (!id.includes('node_modules')) return;
          if (id.includes('/recharts/') || id.includes('\\recharts\\')
              || id.includes('/d3-') || id.includes('\\d3-')
              || id.includes('victory-vendor')) {
            return 'vendor-recharts';
          }
          if (id.includes('@radix-ui')) {
            return 'vendor-radix';
          }
          if (id.includes('lucide-react') || id.includes('sonner')) {
            return 'vendor-ui';
          }
          if (id.includes('/react/') || id.includes('\\react\\')
              || id.includes('/react-dom/') || id.includes('\\react-dom\\')
              || id.includes('react-router')) {
            return 'vendor-react';
          }
        },
      },
    },
  },
})
