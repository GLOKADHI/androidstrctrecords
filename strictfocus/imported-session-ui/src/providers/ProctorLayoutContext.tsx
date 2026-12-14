/**
 * StrictRecords — Proctor Layout & Multi-Panel Minimization Context
 *
 * Implements Phase 1 requirements:
 * - 8 independently minimizable panels:
 *   1. PC camera
 *   2. iOS front camera
 *   3. iOS screen share
 *   4. Proctoring diagnostics
 *   5. Browser workspace
 *   6. Warning history
 *   7. Session information
 *   8. Connection details
 * - Actions: Expand all, Minimize all, Restore default layout
 * - Preserves layout in localStorage['strictrecords.proctor.layout.v2']
 * - Never disconnects WebRTC media tracks on panel minimization
 * - Enforces readable text status strings and staleness thresholds (> 3.0s -> Stalled)
 */

import React, { createContext, useContext, useEffect, useState, useCallback, useRef } from 'react';

export type PanelId =
  | 'pcCamera'
  | 'iosCamera'
  | 'iosScreen'
  | 'diagnostics'
  | 'browserWorkspace'
  | 'warningHistory'
  | 'sessionInfo'
  | 'connectionDetails';

export type PanelDisplayState = 'expanded' | 'minimized' | 'fullscreen';

export interface IProctorLayoutStyle {
  panels: Record<PanelId, PanelDisplayState>;
}

export type TextStatusLabel =
  | 'Connected'
  | 'Receiving'
  | 'Stalled'
  | 'Degraded'
  | 'Reconnecting'
  | 'Disconnected'
  | 'Unknown'
  | 'Disabled';

export interface IStreamTelemetry {
  sourceId: string;
  statusLabel: TextStatusLabel;
  rxFps: number;
  decodedFps: number;
  processingFps: number;
  lastFrameAgeSec: number | null;
  resolution: [number, number];
  classificationReason: string;
}

export interface IProctorWarning {
  id: string;
  timestampIso: string;
  sourceId: string;
  severity: 'INFO' | 'ADVISORY' | 'WARNING' | 'CRITICAL';
  title: string;
  description: string;
  correlation?: string;
  confidence?: number;
  resolved: boolean;
}

export interface IProctorTelemetrySummary {
  sessionStatus: 'Active' | 'Paused' | 'Ended' | 'Preparing';
  pcCameraStatus: TextStatusLabel;
  iosCameraStatus: TextStatusLabel;
  iosScreenStatus: TextStatusLabel;
  signallingStatus: TextStatusLabel;
  warningCount: number;
  summaryString: string;
  sources: Record<string, IStreamTelemetry>;
  warnings: IProctorWarning[];
}

interface IProctorLayoutContext {
  layout: IProctorLayoutStyle;
  telemetry: IProctorTelemetrySummary;
  minimizePanel: (id: PanelId) => void;
  expandPanel: (id: PanelId) => void;
  togglePanel: (id: PanelId) => void;
  setPanelFullscreen: (id: PanelId, fullscreen: boolean) => void;
  expandAll: () => void;
  minimizeAll: () => void;
  restoreDefaultLayout: () => void;
  isPreparationModalOpen: boolean;
  setIsPreparationModalOpen: (open: boolean) => void;
  activeCriticalWarning: IProctorWarning | null;
  dismissCriticalWarning: () => void;
  updateLocalTelemetry: (partial: Partial<IProctorTelemetrySummary>) => void;
}

const STORAGE_KEY = 'strictrecords.proctor.layout.v2';

const DEFAULT_LAYOUT: IProctorLayoutStyle = {
  panels: {
    pcCamera: 'expanded',
    iosCamera: 'expanded',
    iosScreen: 'minimized',
    diagnostics: 'minimized',
    browserWorkspace: 'expanded',
    warningHistory: 'minimized',
    sessionInfo: 'minimized',
    connectionDetails: 'minimized',
  },
};

const DEFAULT_TELEMETRY: IProctorTelemetrySummary = {
  sessionStatus: 'Active',
  pcCameraStatus: 'Receiving',
  iosCameraStatus: 'Receiving',
  iosScreenStatus: 'Stalled',
  signallingStatus: 'Connected',
  warningCount: 0,
  summaryString: 'Session: Active · PC Camera: Receiving · iOS Camera: Receiving · iOS Screen: Stalled · Signalling: Connected · Warnings: 0',
  sources: {
    PC_FRONT_CAMERA: {
      sourceId: 'PC_FRONT_CAMERA',
      statusLabel: 'Receiving',
      rxFps: 30.0,
      decodedFps: 30.0,
      processingFps: 30.0,
      lastFrameAgeSec: 0.1,
      resolution: [1280, 720],
      classificationReason: 'Active live stream',
    },
    IOS_FRONT_CAMERA: {
      sourceId: 'IOS_FRONT_CAMERA',
      statusLabel: 'Receiving',
      rxFps: 30.0,
      decodedFps: 30.0,
      processingFps: 30.0,
      lastFrameAgeSec: 0.1,
      resolution: [1280, 720],
      classificationReason: 'Active live stream',
    },
    IOS_FULL_SCREEN_SHARE: {
      sourceId: 'IOS_FULL_SCREEN_SHARE',
      statusLabel: 'Stalled',
      rxFps: 0.0,
      decodedFps: 0.0,
      processingFps: 0.0,
      lastFrameAgeSec: 12.4,
      resolution: [0, 0],
      classificationReason: 'Stream paused or awaiting permissions',
    },
  },
  warnings: [],
};

const ProctorLayoutContext = createContext<IProctorLayoutContext | null>(null);

export const ProctorLayoutProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [layout, setLayout] = useState<IProctorLayoutStyle>(() => {
    try {
      const stored = localStorage.getItem(STORAGE_KEY);
      if (stored) {
        const parsed = JSON.parse(stored);
        if (parsed && parsed.panels) {
          return { panels: { ...DEFAULT_LAYOUT.panels, ...parsed.panels } };
        }
      }
    } catch (_) {}
    return DEFAULT_LAYOUT;
  });

  const [telemetry, setTelemetry] = useState<IProctorTelemetrySummary>(DEFAULT_TELEMETRY);
  const [isPreparationModalOpen, setIsPreparationModalOpen] = useState(false);
  const [activeCriticalWarning, setActiveCriticalWarning] = useState<IProctorWarning | null>(null);

  // Persist layout preferences (never persists connection status)
  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(layout));
    } catch (_) {}
  }, [layout]);

  // Periodic telemetry refresh & staleness enforcement (> 3.0s -> Stalled)
  useEffect(() => {
    const fetchStatus = async () => {
      try {
        const res = await fetch('/api/proctor/session/status', { cache: 'no-store' });
        if (!res.ok) return;
        const data = await res.json();
        if (data.success && data.summary_status_text) {
          const rawSources = data.sources || {};
          const parseSrc = (key: string, defLabel: TextStatusLabel): IStreamTelemetry => {
            const s = rawSources[key] || {};
            const age = s.last_frame_age_sec != null ? s.last_frame_age_sec : null;
            let status: TextStatusLabel = (s.status_label as TextStatusLabel) || defLabel;
            if (age !== null && age > 3.0) {
              status = 'Stalled';
            }
            return {
              sourceId: key,
              statusLabel: status,
              rxFps: s.rx_fps || 0.0,
              decodedFps: s.decoded_fps || 0.0,
              processingFps: s.processing_fps || 0.0,
              lastFrameAgeSec: age,
              resolution: s.resolution || [0, 0],
              classificationReason: s.classification_reason || '',
            };
          };

          const pcSrc = parseSrc('PC_FRONT_CAMERA', 'Receiving');
          const iosSrc = parseSrc('IOS_FRONT_CAMERA', 'Receiving');
          const scrSrc = parseSrc('IOS_FULL_SCREEN_SHARE', 'Stalled');
          const warningsList: IProctorWarning[] = data.warnings || [];

          const summary = `Session: ${data.is_active ? 'Active' : 'Ended'} · PC Camera: ${pcSrc.statusLabel} · iOS Camera: ${iosSrc.statusLabel} · iOS Screen: ${scrSrc.statusLabel} · Signalling: Connected · Warnings: ${data.warning_count || warningsList.length}`;

          setTelemetry({
            sessionStatus: data.is_active ? 'Active' : 'Ended',
            pcCameraStatus: pcSrc.statusLabel,
            iosCameraStatus: iosSrc.statusLabel,
            iosScreenStatus: scrSrc.statusLabel,
            signallingStatus: 'Connected',
            warningCount: data.warning_count || warningsList.length,
            summaryString: summary,
            sources: {
              PC_FRONT_CAMERA: pcSrc,
              IOS_FRONT_CAMERA: iosSrc,
              IOS_FULL_SCREEN_SHARE: scrSrc,
            },
            warnings: warningsList,
          });

          // Check if any fresh critical warning needs alert banner
          const unresCrit = warningsList.find(w => w.severity === 'CRITICAL' && !w.resolved);
          if (unresCrit) {
            setActiveCriticalWarning(unresCrit);
          }
        }
      } catch (_) {}
    };

    fetchStatus();
    const interval = setInterval(fetchStatus, 2000);
    return () => clearInterval(interval);
  }, []);

  const minimizePanel = useCallback((id: PanelId) => {
    setLayout(prev => ({
      panels: { ...prev.panels, [id]: 'minimized' },
    }));
  }, []);

  const expandPanel = useCallback((id: PanelId) => {
    setLayout(prev => ({
      panels: { ...prev.panels, [id]: 'expanded' },
    }));
  }, []);

  const togglePanel = useCallback((id: PanelId) => {
    setLayout(prev => ({
      panels: {
        ...prev.panels,
        [id]: prev.panels[id] === 'minimized' ? 'expanded' : 'minimized',
      },
    }));
  }, []);

  const setPanelFullscreen = useCallback((id: PanelId, fullscreen: boolean) => {
    setLayout(prev => ({
      panels: {
        ...prev.panels,
        [id]: fullscreen ? 'fullscreen' : 'expanded',
      },
    }));
  }, []);

  const expandAll = useCallback(() => {
    setLayout({
      panels: {
        pcCamera: 'expanded',
        iosCamera: 'expanded',
        iosScreen: 'expanded',
        diagnostics: 'expanded',
        browserWorkspace: 'expanded',
        warningHistory: 'expanded',
        sessionInfo: 'expanded',
        connectionDetails: 'expanded',
      },
    });
  }, []);

  const minimizeAll = useCallback(() => {
    setLayout({
      panels: {
        pcCamera: 'minimized',
        iosCamera: 'minimized',
        iosScreen: 'minimized',
        diagnostics: 'minimized',
        browserWorkspace: 'minimized',
        warningHistory: 'minimized',
        sessionInfo: 'minimized',
        connectionDetails: 'minimized',
      },
    });
  }, []);

  const restoreDefaultLayout = useCallback(() => {
    setLayout(DEFAULT_LAYOUT);
  }, []);

  const dismissCriticalWarning = useCallback(() => {
    setActiveCriticalWarning(null);
  }, []);

  const updateLocalTelemetry = useCallback((partial: Partial<IProctorTelemetrySummary>) => {
    setTelemetry(prev => ({ ...prev, ...partial }));
  }, []);

  return (
    <ProctorLayoutContext.Provider
      value={{
        layout,
        telemetry,
        minimizePanel,
        expandPanel,
        togglePanel,
        setPanelFullscreen,
        expandAll,
        minimizeAll,
        restoreDefaultLayout,
        isPreparationModalOpen,
        setIsPreparationModalOpen,
        activeCriticalWarning,
        dismissCriticalWarning,
        updateLocalTelemetry,
      }}
    >
      {children}
    </ProctorLayoutContext.Provider>
  );
};

export const useProctorLayout = () => {
  const ctx = useContext(ProctorLayoutContext);
  if (!ctx) {
    throw new Error('useProctorLayout must be used within a ProctorLayoutProvider');
  }
  return ctx;
};
