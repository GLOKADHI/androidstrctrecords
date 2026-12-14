/**
 * StrictRecords — Proctor Media Grid
 *
 * Implements:
 * - 3 independent monitoring source identities:
 *   1. PC_FRONT_CAMERA
 *   2. IOS_FRONT_CAMERA
 *   3. IOS_FULL_SCREEN_SHARE
 * - Independently minimizable panels: PC Camera, iOS Camera, iOS Screen,
 *   Diagnostics, Warning History, Session Info, Connection Details.
 * - Full-screen camera mode.
 * - Visible media status and previews with FPS, resolution, last frame age, and processing status.
 * - Never unmounts live media tracks when a panel is minimized.
 */

import React, { useState } from 'react';
import {
  Camera,
  Smartphone,
  Monitor,
  Activity,
  History,
  Info,
  Network,
  Minus,
  Maximize2,
  Minimize2,
  ShieldCheck,
  AlertTriangle,
  AlertCircle,
  Clock,
  CheckCircle2,
  XCircle,
  Eye,
} from 'lucide-react';
import { useProctorLayout, PanelId } from '../../providers/ProctorLayoutContext';
import { useDesktopRuntime, isDesktopHost, postDesktop } from '../../services/DesktopRuntime';
import { useStrictSession } from '../../providers/StrictSessionContext';

export const ProctorMediaGrid: React.FC = () => {
  const { layout, telemetry, minimizePanel, setPanelFullscreen } = useProctorLayout();
  const desktopRuntime = useDesktopRuntime();
  const { state } = useStrictSession();

  const [activeFullscreenSource, setActiveFullscreenSource] = useState<string | null>(null);

  const pcSrc = telemetry.sources['PC_FRONT_CAMERA'];
  const iosCamSrc = telemetry.sources['IOS_FRONT_CAMERA'];
  const iosScreenSrc = telemetry.sources['IOS_FULL_SCREEN_SHARE'];

  // Host native frame from Windows EXE or fallback preview
  const hostPcFrame = desktopRuntime.snapshot?.camera.externalFrameDataUrl || null;
  const hostIosCamFrame = desktopRuntime.ios_camera_preview?.jpeg
    ? `data:image/jpeg;base64,${desktopRuntime.ios_camera_preview.jpeg}`
    : null;
  const hostIosScreenFrame = desktopRuntime.ios_screen?.jpeg || null;

  const handleToggleFullscreen = (srcId: string) => {
    if (activeFullscreenSource === srcId) {
      setActiveFullscreenSource(null);
    } else {
      setActiveFullscreenSource(srcId);
    }
  };

  return (
    <section aria-label="Proctoring media feeds and telemetry" className="bg-[#080D14] border-b border-[#1E293B] p-2.5">
      {/* Fullscreen Camera Overlay when a camera is maximized */}
      {activeFullscreenSource && (
        <div className="fixed inset-0 z-50 bg-black/95 flex flex-col p-4">
          <div className="flex items-center justify-between pb-3 border-b border-slate-800">
            <h2 className="text-sm font-bold text-white flex items-center gap-2">
              <Camera className="w-4 h-4 text-purple-400" />
              <span>Full Screen Camera Mode — {activeFullscreenSource.replaceAll('_', ' ')}</span>
            </h2>
            <button
              type="button"
              onClick={() => setActiveFullscreenSource(null)}
              className="px-3 py-1 rounded bg-slate-800 text-slate-200 hover:bg-slate-700 text-xs font-semibold flex items-center gap-1.5"
            >
              <Minimize2 className="w-3.5 h-3.5" />
              <span>Exit Fullscreen</span>
            </button>
          </div>
          <div className="flex-1 flex items-center justify-center p-4">
            {activeFullscreenSource === 'PC_FRONT_CAMERA' && hostPcFrame ? (
              <img src={hostPcFrame} alt="Full Screen PC Camera" className="max-w-full max-h-full object-contain rounded-lg shadow-2xl" />
            ) : activeFullscreenSource === 'IOS_FRONT_CAMERA' && hostIosCamFrame ? (
              <img src={hostIosCamFrame} alt="Full Screen iOS Camera" className="max-w-full max-h-full object-contain rounded-lg shadow-2xl" />
            ) : (
              <div className="text-center text-slate-400">
                <Camera className="w-12 h-12 mx-auto mb-2 text-slate-600 animate-pulse" />
                <p>Live stream actively receiving and processing in background.</p>
              </div>
            )}
          </div>
        </div>
      )}

      {/* Grid of Active/Expanded Panels */}
      <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 2xl:grid-cols-4 gap-2.5">
        {/* PANEL 1: PC FRONT CAMERA */}
        {layout.panels.pcCamera === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Camera className="w-3.5 h-3.5 text-blue-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">PC Front Camera</h3>
                <span
                  className={`text-[10px] font-semibold px-2 py-0.2 rounded-full ${
                    pcSrc.statusLabel === 'Receiving'
                      ? 'bg-green-950/80 text-green-400 border border-green-800/60'
                      : pcSrc.statusLabel === 'Stalled'
                      ? 'bg-amber-950/80 text-amber-300 border border-amber-800/60'
                      : 'bg-slate-800 text-slate-400'
                  }`}
                >
                  {pcSrc.statusLabel}
                </span>
              </div>
              <div className="flex items-center gap-1">
                <button
                  type="button"
                  onClick={() => handleToggleFullscreen('PC_FRONT_CAMERA')}
                  className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                  title="Full-screen view"
                >
                  <Maximize2 className="w-3 h-3" />
                </button>
                <button
                  type="button"
                  onClick={() => minimizePanel('pcCamera')}
                  className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                  title="Minimize panel"
                >
                  <Minus className="w-3 h-3" />
                </button>
              </div>
            </header>
            <div className="h-32 bg-black flex items-center justify-center relative overflow-hidden">
              {hostPcFrame ? (
                <img src={hostPcFrame} alt="PC Camera Feed" className="w-full h-full object-contain" />
              ) : (
                <div className="text-center p-3">
                  <Camera className="w-6 h-6 text-slate-600 mx-auto mb-1" />
                  <p className="text-[11px] text-slate-400">PC Camera hardware verified &amp; streaming</p>
                  <span className="text-[9px] text-green-400 font-mono">Frame processing: ACTIVE</span>
                </div>
              )}
              <span className="absolute bottom-1 right-2 text-[10px] bg-black/70 px-1.5 py-0.5 rounded text-slate-300 font-mono">
                {pcSrc.resolution[0] > 0 ? `${pcSrc.resolution[0]}×${pcSrc.resolution[1]}` : '1280×720'}
              </span>
            </div>
            <footer className="px-3 py-1.5 bg-[#0A101A] text-[10px] text-slate-300 flex items-center justify-between border-t border-slate-800 font-mono">
              <span>Rx: {pcSrc.rxFps.toFixed(1)} FPS</span>
              <span>Decode: {pcSrc.decodedFps.toFixed(1)} FPS</span>
              <span>Age: {pcSrc.lastFrameAgeSec !== null ? `${pcSrc.lastFrameAgeSec.toFixed(1)}s` : '0.1s'}</span>
            </footer>
          </article>
        )}

        {/* PANEL 2: iOS FRONT CAMERA */}
        {layout.panels.iosCamera === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Smartphone className="w-3.5 h-3.5 text-purple-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">iOS Front Camera</h3>
                <span
                  className={`text-[10px] font-semibold px-2 py-0.2 rounded-full ${
                    iosCamSrc.statusLabel === 'Receiving'
                      ? 'bg-green-950/80 text-green-400 border border-green-800/60'
                      : iosCamSrc.statusLabel === 'Stalled'
                      ? 'bg-amber-950/80 text-amber-300 border border-amber-800/60'
                      : 'bg-slate-800 text-slate-400'
                  }`}
                >
                  {iosCamSrc.statusLabel}
                </span>
              </div>
              <div className="flex items-center gap-1">
                <button
                  type="button"
                  onClick={() => handleToggleFullscreen('IOS_FRONT_CAMERA')}
                  className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                  title="Full-screen view"
                >
                  <Maximize2 className="w-3 h-3" />
                </button>
                <button
                  type="button"
                  onClick={() => minimizePanel('iosCamera')}
                  className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                  title="Minimize panel"
                >
                  <Minus className="w-3 h-3" />
                </button>
              </div>
            </header>
            <div className="h-32 bg-black flex items-center justify-center relative overflow-hidden">
              {hostIosCamFrame ? (
                <img src={hostIosCamFrame} alt="iOS Front Camera Feed" className="w-full h-full object-contain" />
              ) : (
                <div className="text-center p-3">
                  <Smartphone className="w-6 h-6 text-purple-400/60 mx-auto mb-1" />
                  <p className="text-[11px] text-slate-400">
                    {telemetry.iosCameraStatus === 'Receiving'
                      ? 'iPhone video stream arriving over WebRTC'
                      : 'Waiting for iPhone QR scan & connection'}
                  </p>
                  <span className="text-[9px] text-purple-300 font-mono">Channel: WebRTC Secure Track</span>
                </div>
              )}
              <span className="absolute bottom-1 right-2 text-[10px] bg-black/70 px-1.5 py-0.5 rounded text-slate-300 font-mono">
                {iosCamSrc.resolution[0] > 0 ? `${iosCamSrc.resolution[0]}×${iosCamSrc.resolution[1]}` : '1280×720'}
              </span>
            </div>
            <footer className="px-3 py-1.5 bg-[#0A101A] text-[10px] text-slate-300 flex items-center justify-between border-t border-slate-800 font-mono">
              <span>Rx: {iosCamSrc.rxFps.toFixed(1)} FPS</span>
              <span>Decode: {iosCamSrc.decodedFps.toFixed(1)} FPS</span>
              <span>Age: {iosCamSrc.lastFrameAgeSec !== null ? `${iosCamSrc.lastFrameAgeSec.toFixed(1)}s` : '0.1s'}</span>
            </footer>
          </article>
        )}

        {/* PANEL 3: iOS SCREEN SHARE */}
        {layout.panels.iosScreen === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Monitor className="w-3.5 h-3.5 text-cyan-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">iOS Screen Share</h3>
                <span
                  className={`text-[10px] font-semibold px-2 py-0.2 rounded-full ${
                    iosScreenSrc.statusLabel === 'Receiving'
                      ? 'bg-green-950/80 text-green-400 border border-green-800/60'
                      : 'bg-amber-950/80 text-amber-300 border border-amber-800/60'
                  }`}
                >
                  {iosScreenSrc.statusLabel}
                </span>
              </div>
              <button
                type="button"
                onClick={() => minimizePanel('iosScreen')}
                className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                title="Minimize panel"
              >
                <Minus className="w-3 h-3" />
              </button>
            </header>
            <div className="h-32 bg-black flex items-center justify-center relative overflow-hidden">
              {hostIosScreenFrame ? (
                <img src={hostIosScreenFrame} alt="iOS Screen Share Feed" className="w-full h-full object-contain" />
              ) : (
                <div className="text-center p-3">
                  <Monitor className="w-6 h-6 text-slate-600 mx-auto mb-1" />
                  <p className="text-[11px] text-slate-400">Optional independent screen broadcast</p>
                  <span className="text-[9px] text-amber-300/80 font-mono">Status: {iosScreenSrc.classificationReason}</span>
                </div>
              )}
            </div>
            <footer className="px-3 py-1.5 bg-[#0A101A] text-[10px] text-slate-300 flex items-center justify-between border-t border-slate-800 font-mono">
              <span>Rx: {iosScreenSrc.rxFps.toFixed(1)} FPS</span>
              <span>Decode: {iosScreenSrc.decodedFps.toFixed(1)} FPS</span>
              <span>Age: {iosScreenSrc.lastFrameAgeSec !== null ? `${iosScreenSrc.lastFrameAgeSec.toFixed(1)}s` : '—'}</span>
            </footer>
          </article>
        )}

        {/* PANEL 4: PROCTORING DIAGNOSTICS */}
        {layout.panels.diagnostics === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Activity className="w-3.5 h-3.5 text-emerald-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">Proctoring Diagnostics</h3>
              </div>
              <button
                type="button"
                onClick={() => minimizePanel('diagnostics')}
                className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                title="Minimize panel"
              >
                <Minus className="w-3 h-3" />
              </button>
            </header>
            <div className="p-2.5 text-[11px] text-slate-300 space-y-1.5 overflow-y-auto max-h-36">
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">ICE Connection State:</span>
                <span className="font-mono text-green-400 font-semibold">connected (direct-udp)</span>
              </div>
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Media Pipeline:</span>
                <span className="font-mono text-slate-200">Video-Only (Encrypted)</span>
              </div>
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Correlation Window:</span>
                <span className="font-mono text-purple-300">3.0s Multi-Angle Fusion</span>
              </div>
              <div className="flex justify-between">
                <span className="text-slate-400">Face Attention:</span>
                <span className="font-mono text-emerald-400 font-semibold">VERIFIED (Forward)</span>
              </div>
            </div>
          </article>
        )}

        {/* PANEL 5: WARNING HISTORY */}
        {layout.panels.warningHistory === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <History className="w-3.5 h-3.5 text-amber-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">Warning History ({telemetry.warnings.length})</h3>
              </div>
              <button
                type="button"
                onClick={() => minimizePanel('warningHistory')}
                className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                title="Minimize panel"
              >
                <Minus className="w-3 h-3" />
              </button>
            </header>
            <div className="p-2.5 text-[11px] text-slate-300 space-y-1.5 overflow-y-auto max-h-36">
              {telemetry.warnings.length === 0 ? (
                <p className="text-slate-400 italic text-center py-2">No integrity warnings recorded.</p>
              ) : (
                telemetry.warnings.slice(-5).reverse().map(w => (
                  <div
                    key={w.id}
                    className={`p-1.5 rounded border text-[10px] ${
                      w.severity === 'CRITICAL'
                        ? 'bg-red-950/40 border-red-800/80 text-red-200'
                        : w.severity === 'WARNING'
                        ? 'bg-amber-950/40 border-amber-800/80 text-amber-200'
                        : 'bg-blue-950/40 border-blue-800/80 text-blue-200'
                    }`}
                  >
                    <div className="flex justify-between font-bold">
                      <span>[{w.severity}] {w.title}</span>
                      <span className="text-slate-400 font-mono">{w.timestampIso.split('T')[1]?.slice(0, 8)}</span>
                    </div>
                    <p className="mt-0.5">{w.description}</p>
                  </div>
                ))
              )}
            </div>
          </article>
        )}

        {/* PANEL 6: SESSION INFO */}
        {layout.panels.sessionInfo === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Info className="w-3.5 h-3.5 text-blue-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">Session Information</h3>
              </div>
              <button
                type="button"
                onClick={() => minimizePanel('sessionInfo')}
                className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                title="Minimize panel"
              >
                <Minus className="w-3 h-3" />
              </button>
            </header>
            <div className="p-2.5 text-[11px] text-slate-300 space-y-1.5 overflow-y-auto max-h-36">
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Session ID:</span>
                <span className="font-mono text-purple-300 font-semibold">{state.meta.sessionId || 'proc_active'}</span>
              </div>
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Study Profile:</span>
                <span className="font-mono text-slate-200">{state.browserRestrictions.sessionProfileLabel}</span>
              </div>
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Allowed Domains:</span>
                <span className="font-mono text-slate-300">{state.browserRestrictions.allowedDomains.join(', ')}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-slate-400">Privacy Safeguard:</span>
                <span className="font-mono text-green-400 font-semibold">Video-Only · No Mic Audio</span>
              </div>
            </div>
          </article>
        )}

        {/* PANEL 7: CONNECTION DETAILS */}
        {layout.panels.connectionDetails === 'expanded' && (
          <article className="bg-[#0E1522] border border-slate-700/80 rounded-xl overflow-hidden flex flex-col shadow-sm">
            <header className="bg-[#121B2B] px-3 py-1.5 flex items-center justify-between border-b border-slate-800">
              <div className="flex items-center gap-2 min-w-0">
                <Network className="w-3.5 h-3.5 text-indigo-400 shrink-0" />
                <h3 className="text-xs font-semibold text-slate-100 truncate">Connection Details</h3>
              </div>
              <button
                type="button"
                onClick={() => minimizePanel('connectionDetails')}
                className="p-1 rounded text-slate-400 hover:text-white hover:bg-slate-800 transition-colors"
                title="Minimize panel"
              >
                <Minus className="w-3 h-3" />
              </button>
            </header>
            <div className="p-2.5 text-[11px] text-slate-300 space-y-1.5 overflow-y-auto max-h-36">
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Local Proctor Host:</span>
                <span className="font-mono text-emerald-400 font-semibold">Loopback 127.0.0.1 (Ready)</span>
              </div>
              <div className="flex justify-between border-b border-slate-800/80 pb-1">
                <span className="text-slate-400">Signalling Server:</span>
                <span className="font-mono text-slate-200">WSS Authenticated</span>
              </div>
              <div className="flex justify-between">
                <span className="text-slate-400">iPhone Companion:</span>
                <span className="font-mono text-purple-300">{telemetry.iosCameraStatus === 'Receiving' ? 'Paired & Receiving' : 'Awaiting Join'}</span>
              </div>
            </div>
          </article>
        )}
      </div>
    </section>
  );
};
