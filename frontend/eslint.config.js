import js from '@eslint/js'
import { defineConfig, globalIgnores } from 'eslint/config'
import reactHooks from 'eslint-plugin-react-hooks'
import reactRefresh from 'eslint-plugin-react-refresh'
import tseslint from 'typescript-eslint'

export default defineConfig([
  globalIgnores([
    '.wrangler/',
    'dist/',
    'desktop-dist/',
    'coverage/',
    'playwright-report/',
    'test-results/',
    'src-tauri/gen/',
    'src-tauri/target/',
    'android/**/build/',
    'android/.gradle/',
    'android/app/src/main/assets/public/',
    'android/capacitor-cordova-android-plugins/',
  ]),
  js.configs.recommended,
  {
    files: ['**/*.{ts,tsx}'],
    extends: [tseslint.configs.recommended],
  },
  {
    files: ['src/**/*.tsx'],
    extends: [reactHooks.configs.flat.recommended, reactRefresh.configs.vite],
  },
])
