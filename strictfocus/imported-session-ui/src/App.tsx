/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 *
 * StrictRecords — Obsidian Sentinel Proctoring Platform
 * Google Stitch Reference Implementation (DESIGN.md / code.html)
 * Dual-Camera WebRTC Surveillance (PC + iOS), Android Companion Telemetry,
 * Full Responsive Support (Desktop 1920×1080/1366×768, iPad, iPhone Safari 5-Section Nav).
 */

import React from 'react';
import { StrictSessionProvider } from './providers/StrictSessionContext';
import { DesktopRuntimeProvider, isDesktopHost } from './services/DesktopRuntime';
import { ProctorLayoutProvider } from './providers/ProctorLayoutContext';
import { ApplicationShell } from './components/stitch/ApplicationShell';
import { ThemeProvider } from './tokens/theme';
import { EnvironmentMode } from './types/strictSession';

function getInitialEnvironmentMode(): EnvironmentMode {
  if (isDesktopHost) return 'PRODUCTION';
  if (typeof window !== 'undefined') {
    const params = new URLSearchParams(window.location.search);
    if (params.get('mode')?.toUpperCase() === 'PRODUCTION') {
      return 'PRODUCTION';
    }
    if (params.get('env')?.toUpperCase() === 'PROD') {
      return 'PRODUCTION';
    }
  }
  return 'DEMO';
}

export function App() {
  return (
    <ThemeProvider>
      <DesktopRuntimeProvider>
        <StrictSessionProvider initialMode={getInitialEnvironmentMode()}>
          <ProctorLayoutProvider>
            <ApplicationShell />
          </ProctorLayoutProvider>
        </StrictSessionProvider>
      </DesktopRuntimeProvider>
    </ThemeProvider>
  );
}

export default App;
