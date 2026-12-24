import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'
export default defineConfig({
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  test: {
    include: ['src/**/*.test.ts'],
    coverage: {
      include: [
        'src/api/client.ts',
        'src/api/diagnosis.ts',
        'src/api/tools.ts',
        'src/api/rbac.ts',
        'src/stores/permission.ts',
        'src/plugins/permission.ts',
      ],
      thresholds: { statements: 80, branches: 80, functions: 80, lines: 80 },
    },
  },
})
