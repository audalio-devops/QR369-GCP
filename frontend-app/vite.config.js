import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

const VA_TARGET = process.env.VITE_VA_API_URL || 'http://localhost:8080';
const PS_TARGET = process.env.VITE_PS_API_URL || 'http://localhost:8081';
const VA_LUIGGI_TARGET = process.env.VITE_VA_LUIGGI_API_URL || 'http://localhost:8084';
const PS_LUIGGI_TARGET = process.env.VITE_PS_LUIGGI_API_URL || 'http://localhost:8085';
const PS_ANTONELLA_TARGET = process.env.VITE_PS_ANTONELLA_API_URL || 'http://localhost:8088';

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [react()],
  server: {
    port: 3000,
    host: true, // Necessário para possibilitar o redirecionamento de portas do Docker Container para o Host
    proxy: {
      // Redireciona requisições de chat do Luiggi (porta 8084)
      '/chat/luiggi': {
        target: VA_LUIGGI_TARGET,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/chat\/luiggi/, '/chat'),
      },
      // Redireciona requisições de prospecção do Luiggi (porta 8085)
      '/prospecting-account/luiggi': {
        target: PS_LUIGGI_TARGET,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/prospecting-account\/luiggi/, '/prospecting-account'),
      },
      // Redireciona requisições de prospecção da Antonella - telefone fixo (porta 8088)
      '/prospecting-account/antonella': {
        target: PS_ANTONELLA_TARGET,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/prospecting-account\/antonella/, '/prospecting-account'),
      },
      // Redireciona requisições para o virtual-assistant Fillipo (porta 8080)
      '/api': {
        target: VA_TARGET,
        changeOrigin: true,
      },
      '/chat': {
        target: VA_TARGET,
        changeOrigin: true,
      },
      '/cnpj': {
        target: VA_TARGET,
        changeOrigin: true,
      },
      // Redireciona requisições para o prospecting-service Fillipo (porta 8081)
      '/prospecting-account': {
        target: PS_TARGET,
        changeOrigin: true,
      },
      '/prospecting': {
        target: PS_TARGET,
        changeOrigin: true,
      }
    }
  }
})
