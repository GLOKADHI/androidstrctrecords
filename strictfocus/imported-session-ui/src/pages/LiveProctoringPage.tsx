import React, { useState } from 'react';
import { CameraCard } from '../components/stitch/CameraCard';
import { AndroidCompanionCard } from '../components/stitch/AndroidCompanionCard';
import { CandidateProfileCard } from '../components/stitch/CandidateProfileCard';
import { AIObservationCard } from '../components/stitch/AIObservationCard';
import { ProctorInterventionCard } from '../components/stitch/ProctorInterventionCard';
import { LiveWarningAuditLog } from '../components/stitch/LiveWarningAuditLog';
import { SplitBrowserWorkspace } from '../components/browser/SplitBrowserWorkspace';
import { StrictSessionNotepadPanel } from '../components/stitch/StrictSessionNotepadPanel';
import { useDesktopRuntime, isDesktopHost } from '../services/DesktopRuntime';

interface LiveProctoringPageProps {
  onRequestEndSession: () => void;
}

export const LiveProctoringPage: React.FC<LiveProctoringPageProps> = ({
  onRequestEndSession,
}) => {
  const desktopRuntime = useDesktopRuntime();

  // Minimization states for independent panels
  const [isPcCamMinimized, setIsPcCamMinimized] = useState(false);
  const [isIosCamMinimized, setIsIosCamMinimized] = useState(false);
  const [isScreenMinimized, setIsScreenMinimized] = useState(true);
  const [showCandidateBrowser, setShowCandidateBrowser] = useState(false);
  const [showNotepad, setShowNotepad] = useState(false);

  // External frame snapshots from host if available
  const hostPcFrame = desktopRuntime.snapshot?.camera.externalFrameDataUrl || null;
  const hostIosCamFrame = desktopRuntime.ios_camera_preview?.jpeg
    ? `data:image/jpeg;base64,${desktopRuntime.ios_camera_preview.jpeg}`
    : null;
  const hostIosScreenFrame = desktopRuntime.ios_screen?.jpeg || null;

  return (
    <div className="w-full flex flex-col gap-4 p-3 sm:p-5 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner Toolbar: Toggle Workspace View */}
      <div className="flex items-center justify-between bg-[#151D29] px-4 py-2.5 rounded-xl border border-[#273447] shadow-md">
        <div className="flex items-center gap-2">
          <span className="material-symbols-outlined text-[18px] text-cyan-400">videocam</span>
          <span className="font-heading font-semibold text-[13px] text-white">
            Live High-Stakes Inspection Mode
          </span>
          <span className="hidden sm:inline-block px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-400 font-mono text-[10px] font-bold border border-emerald-500/30">
            SYNC LOCKED
          </span>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => setIsScreenMinimized(!isScreenMinimized)}
            className={`px-3 py-1 rounded-lg text-[11px] font-mono font-semibold transition-all border ${
              !isScreenMinimized
                ? 'bg-cyan-500/20 text-cyan-300 border-cyan-500/40'
                : 'bg-[#181c24] text-slate-400 border-[#273447] hover:text-slate-200'
            }`}
          >
            {isScreenMinimized ? '+ Show Screen Share' : '- Hide Screen Share'}
          </button>

          <button
            type="button"
            onClick={() => setShowNotepad(!showNotepad)}
            className={`px-3 py-1 rounded-lg text-[11px] font-mono font-semibold transition-all border ${
              showNotepad
                ? 'bg-emerald-500/20 text-emerald-300 border-emerald-500/40'
                : 'bg-[#181c24] text-slate-300 border-[#273447] hover:text-white'
            }`}
          >
            {showNotepad ? 'Hide Notepad' : 'Open Notepad'}
          </button>

          <button
            type="button"
            onClick={() => setShowCandidateBrowser(!showCandidateBrowser)}
            className={`px-3 py-1 rounded-lg text-[11px] font-mono font-semibold transition-all border ${
              showCandidateBrowser
                ? 'bg-[#4d8eff]/20 text-[#adc6ff] border-[#4d8eff]/40'
                : 'bg-[#181c24] text-slate-400 border-[#273447] hover:text-slate-200'
            }`}
          >
            {showCandidateBrowser ? 'Hide Candidate Browser' : 'Inspect Candidate Browser (50:50)'}
          </button>
        </div>
      </div>

      {/* Main 12-Column Grid (8 cols Stage, 4 cols Intelligence Sidebar) */}
      {showNotepad && (
        <StrictSessionNotepadPanel compact onClose={() => setShowNotepad(false)} />
      )}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
        {/* Left Column: Video Feeds & Companion Telemetry (8 cols) */}
        <div className="lg:col-span-8 flex flex-col gap-4">
          {/* Primary Feeds Grid: PC Camera & iOS Camera */}
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {/* PC Camera Feed Card */}
            <CameraCard
              id="PC_FRONT_CAMERA"
              title="PC Front Camera"
              badgeLeft="CAM-01: PC Webcam (1080p 60FPS)"
              badgeRight="Face Match: 99.4%"
              badgeRightIcon="face"
              bitrate="4.2 Mbps"
              latency="24ms"
              isIosCamera={false}
              externalFrameUrl={hostPcFrame}
              isMinimized={isPcCamMinimized}
              onToggleMinimize={() => setIsPcCamMinimized(!isPcCamMinimized)}
              onSnapshot={() => alert('Snapshot captured for forensic log')}
              onFullscreen={() => {
                const elem = document.documentElement;
                if (!document.fullscreenElement) {
                  elem.requestFullscreen?.().catch(() => {});
                } else {
                  document.exitFullscreen?.().catch(() => {});
                }
              }}
              showBoundingBox={true}
            />

            {/* iOS Secondary Camera Feed Card */}
            <CameraCard
              id="IOS_FRONT_CAMERA"
              title="iOS Side Angle Camera"
              badgeLeft="CAM-02: iOS Side Angle (Room View)"
              badgeRight="Angle: 45° Stable"
              badgeRightIcon="smartphone"
              battery="92% (Charging)"
              signal="5/5 Bars"
              isIosCamera={true}
              externalFrameUrl={hostIosCamFrame}
              isMinimized={isIosCamMinimized}
              onToggleMinimize={() => setIsIosCamMinimized(!isIosCamMinimized)}
              onRotate={() => alert('Feed rotated 90 degrees')}
              onSnapshot={() => alert('Snapshot captured from iOS angle')}
              onFullscreen={() => {
                const elem = document.documentElement;
                if (!document.fullscreenElement) {
                  elem.requestFullscreen?.().catch(() => {});
                } else {
                  document.exitFullscreen?.().catch(() => {});
                }
              }}
              showBoundingBox={false}
            />
          </div>

          {/* Optional iOS Full Screen Share Panel */}
          {!isScreenMinimized && (
            <div className="bg-[#151D29] rounded-xl border border-[#273447] overflow-hidden flex flex-col shadow-lg">
              <div className="p-3 bg-[#0B0F14]/80 flex items-center justify-between border-b border-[#273447]">
                <div className="flex items-center gap-2">
                  <span className="w-2 h-2 rounded-full bg-cyan-400"></span>
                  <span className="font-mono text-[11px] font-semibold text-white">
                    CAM-03: iOS Full Screen Broadcast (1080p 30FPS)
                  </span>
                </div>
                <button
                  type="button"
                  onClick={() => setIsScreenMinimized(true)}
                  className="p-1 rounded bg-[#273447] text-slate-300 hover:text-white"
                >
                  <span className="material-symbols-outlined text-[16px]">close</span>
                </button>
              </div>
              <div className="relative aspect-video bg-black flex items-center justify-center min-h-[200px]">
                {hostIosScreenFrame ? (
                  <img
                    src={hostIosScreenFrame}
                    alt="iOS Screen Share"
                    className="w-full h-full object-contain"
                  />
                ) : (
                  <div className="text-center p-4">
                    <span className="material-symbols-outlined text-[32px] text-slate-500 mb-1">
                      screen_share
                    </span>
                    <p className="font-mono text-[11px] text-slate-400">
                      iOS Screen broadcast active · 1920×1080 · No unauthorized apps running
                    </p>
                  </div>
                )}
              </div>
            </div>
          )}

          {/* Android Companion Telemetry Status Bar (NO CAMERA TILE PER 2.1) */}
          <AndroidCompanionCard
            deviceName="Samsung Galaxy A55 5G (SM-A556E)"
            isSynced={true}
            heartRate="72 BPM (Stable)"
            ambientNoise="28 dB (Quiet)"
          />

          {/* Optional Embedded Candidate Browser Workspace */}
          {showCandidateBrowser && (
            <div className="bg-[#151D29] rounded-xl border border-[#273447] p-3 shadow-lg flex flex-col gap-2">
              <div className="flex items-center justify-between pb-2 border-b border-[#273447]">
                <span className="font-heading font-semibold text-[13px] text-white flex items-center gap-2">
                  <span className="material-symbols-outlined text-[18px] text-[#4d8eff]">
                    splitscreen
                  </span>
                  Candidate Dual-Pane Restricted Split Workspace
                </span>
                <button
                  type="button"
                  onClick={() => setShowCandidateBrowser(false)}
                  className="text-slate-400 hover:text-white text-[11px] font-mono"
                >
                  Close Workspace View
                </button>
              </div>
              <div className="h-[420px] rounded overflow-hidden border border-[#273447]">
                <SplitBrowserWorkspace />
              </div>
            </div>
          )}

          {/* Live Warning Feed & Audit Log */}
          <LiveWarningAuditLog />
        </div>

        {/* Right Column: AI Observation Summary & Proctor Controls (4 cols) */}
        <div className="lg:col-span-4 flex flex-col gap-4">
          {/* Candidate Profile Card */}
          <CandidateProfileCard
            name="Arthur Pendelton"
            candidateId="ST-992814"
            section="Section B"
            initials="AP"
          />

          {/* AI Observation Summary */}
          <AIObservationCard />

          {/* Direct Proctor Intervention Controls */}
          <ProctorInterventionCard onRequestEndSession={onRequestEndSession} />
        </div>
      </div>
    </div>
  );
};
