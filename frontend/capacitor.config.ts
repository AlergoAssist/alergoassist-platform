import type { CapacitorConfig } from '@capacitor/cli'

const config: CapacitorConfig = {
  appId: 'com.alergoassist.mobile',
  appName: 'AlergoAssist',
  webDir: 'dist',
  loggingBehavior: 'none',
  // Enable remote WebView diagnostics only for an explicitly requested local debug build.
  android: { webContentsDebuggingEnabled: process.env.CAPACITOR_DEVTOOLS === 'true' },
  plugins: {
    CapacitorCookies: { enabled: false },
    CapacitorHttp: { enabled: true },
  },
}

export default config
