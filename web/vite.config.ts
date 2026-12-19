// 开发环境仅监听本机，并将 API 代理给 WebFlux。
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig({plugins:[vue()],server:{host:'127.0.0.1',proxy:{'/api/v1':'http://127.0.0.1:8080'}}})
