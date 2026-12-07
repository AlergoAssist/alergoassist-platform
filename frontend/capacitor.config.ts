import type { CapacitorConfig } from '@capacitor/cli'

const config: CapacitorConfig = {
  appId: 'com.alergoassist.mobile',
  appName: 'AlergoAssist',
  webDir: 'dist',
  loggingBehavior: 'none',
  android: { webContentsDebuggingEnabled: false },
  plugins: {
    CapacitorCookies: { enabled: false },
    CapacitorHttp: { enabled: false },
  },
}

export default config
