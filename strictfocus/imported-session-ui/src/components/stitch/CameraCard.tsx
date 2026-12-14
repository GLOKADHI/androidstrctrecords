import React, { useEffect, useRef, useState } from 'react';

interface CameraCardProps {
  id: string;
  title: string;
  badgeLeft: string;
  badgeRight?: string;
  badgeRightIcon?: string;
  aspectRatio?: string;
  bitrate?: string;
  latency?: string;
  battery?: string;
  signal?: string;
  isIosCamera?: boolean;
  externalFrameUrl?: string | null;
  mediaStream?: MediaStream | null;
  onSnapshot?: () => void;
  onFullscreen?: () => void;
  onRotate?: () => void;
  isMinimized?: boolean;
  onToggleMinimize?: () => void;
  showBoundingBox?: boolean;
}

export const CameraCard: React.FC<CameraCardProps> = ({
  id,
  title,
  badgeLeft,
  badgeRight,
  badgeRightIcon = 'face',
  bitrate = '4.2 Mbps',
  latency = '24ms',
  battery,
  signal,
  isIosCamera = false,
  externalFrameUrl,
  mediaStream,
  onSnapshot,
  onFullscreen,
  onRotate,
  isMinimized = false,
  onToggleMinimize,
  showBoundingBox = true,
}) => {
  const videoRef = useRef<HTMLVideoElement>(null);
  const [internalStream, setInternalStream] = useState<MediaStream | null>(null);
  const [streamError, setStreamError] = useState<string | null>(null);

  // If no external mediaStream or frameUrl is passed and this is PC camera, try getUserMedia
  useEffect(() => {
    if (!isIosCamera && !externalFrameUrl && !mediaStream) {
      let isMounted = true;
      navigator.mediaDevices
        ?.getUserMedia({ video: { width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false })
        .then((s) => {
          if (isMounted) {
            setInternalStream(s);
            if (videoRef.current) {
              videoRef.current.srcObject = s;
            }
          }
        })
        .catch((err) => {
          if (isMounted) {
            setStreamError(err.message || 'Camera permission denied or camera offline');
          }
        });

      return () => {
        isMounted = false;
        // Do not stop stream abruptly to preserve WebRTC track across views
      };
    }
  }, [isIosCamera, externalFrameUrl, mediaStream]);

  // Bind active mediaStream
  useEffect(() => {
    const activeStream = mediaStream || internalStream;
    if (videoRef.current && activeStream) {
      videoRef.current.srcObject = activeStream;
      videoRef.current.play().catch(() => {});
    }
  }, [mediaStream, internalStream]);

  if (isMinimized) {
    return (
      <div className="bg-[#151D29] rounded-xl border border-[#273447] p-3 flex items-center justify-between shadow-md">
        <div className="flex items-center gap-2">
          <span className="w-2 h-2 rounded-full bg-emerald-400"></span>
          <span className="font-mono text-[12px] font-semibold text-slate-200">{title}</span>
          <span className="text-[10px] text-slate-400 bg-[#1c2028] px-2 py-0.5 rounded border border-[#273447]">
            Minimized (Live)
          </span>
        </div>
        <button
          type="button"
          onClick={onToggleMinimize}
          className="p-1.5 rounded bg-[#273447] hover:bg-[#22D3EE]/20 hover:text-[#22D3EE] text-slate-300 transition-colors"
          title="Restore"
        >
          <span className="material-symbols-outlined text-[16px]">open_in_full</span>
        </button>
      </div>
    );
  }

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] overflow-hidden flex flex-col shadow-lg relative group transition-all">
      {/* Top Left HUD Telemetry Tag */}
      <div className="absolute top-3 left-3 z-10 bg-[#0B0F14]/85 backdrop-blur-md px-2.5 py-1 rounded border border-[#273447] flex items-center gap-2 shadow-sm">
        <span className="w-2 h-2 rounded-full bg-[#22C55E] animate-pulse"></span>
        <span className="font-mono text-[11px] text-white font-semibold tracking-tight">
          {badgeLeft}
        </span>
      </div>

      {/* Top Right HUD Telemetry Tag */}
      {badgeRight && (
        <div className="absolute top-3 right-3 z-10 bg-[#0B0F14]/85 backdrop-blur-md px-2.5 py-1 rounded border border-[#273447] flex items-center gap-1.5 shadow-sm">
          <span className="material-symbols-outlined text-[14px] text-[#22D3EE]">
            {badgeRightIcon}
          </span>
          <span className="font-mono text-[11px] text-[#22D3EE] font-medium">{badgeRight}</span>
        </div>
      )}

      {/* Video Stream Stage */}
      <div className="relative w-full aspect-video min-h-[220px] sm:min-h-[260px] bg-[#070a0f] flex items-center justify-center overflow-hidden">
        {externalFrameUrl ? (
          <img
            src={externalFrameUrl}
            alt={title}
            className="w-full h-full object-cover select-none"
          />
        ) : (
          <video
            ref={videoRef}
            autoPlay
            playsInline
            muted
            className="w-full h-full object-cover transform scale-x-[-1]"
          />
        )}

        {/* Fallback Simulation if device camera is unavailable */}
        {!externalFrameUrl && streamError && !mediaStream && (
          <div className="sr-camera-viewport absolute inset-0 flex flex-col items-center justify-center p-4 bg-gradient-to-b from-[#0f141f] to-[#080b12] text-center">
            <span className="material-symbols-outlined text-[36px] text-slate-500 mb-2">
              videocam_off
            </span>
            <span className="font-mono text-[12px] font-semibold text-slate-300">
              {isIosCamera ? 'Awaiting iOS WebRTC Stream' : 'PC Webcam Initializing'}
            </span>
            <span className="text-[11px] text-slate-500 max-w-xs mt-1">
              {isIosCamera
                ? 'Scan QR code from Device Pairing to connect iOS front camera'
                : streamError}
            </span>
          </div>
        )}

        {/* Simulated AI Face Bounding Box HUD (matching Stitch code.html) */}
        {showBoundingBox && (
          <div className="absolute top-1/4 left-1/3 w-28 sm:w-36 h-36 sm:h-44 border-2 border-[#22C55E]/80 rounded pointer-events-none flex flex-col justify-between p-1 shadow-[0_0_15px_rgba(34,197,94,0.3)]">
            <span className="bg-[#22C55E]/20 text-[#22C55E] text-[9px] font-mono px-1 rounded self-start font-bold">
              ID_VERIFIED
            </span>
            <span className="bg-[#22C55E]/20 text-[#22C55E] text-[9px] font-mono px-1 rounded self-end font-bold">
              GAZE_LOCKED
            </span>
          </div>
        )}
      </div>

      {/* Bottom Telemetry & Control Strip */}
      <div className="p-2.5 sm:p-3 bg-[#0B0F14]/70 flex items-center justify-between border-t border-[#273447]">
        <div className="flex items-center gap-3 sm:gap-4 font-mono text-[11px]">
          {battery ? (
            <>
              <span className="text-slate-400">
                Battery: <strong className="text-slate-200 font-mono">{battery}</strong>
              </span>
              <span className="text-slate-400 hidden xs:inline">
                Signal: <strong className="text-[#22C55E] font-mono">{signal || '5/5 Bars'}</strong>
              </span>
            </>
          ) : (
            <>
              <span className="text-slate-400">
                Bitrate: <strong className="text-slate-200 font-mono">{bitrate}</strong>
              </span>
              <span className="text-slate-400 hidden xs:inline">
                Latency: <strong className="text-[#22C55E] font-mono">{latency}</strong>
              </span>
            </>
          )}
        </div>

        <div className="flex items-center gap-1.5">
          {onRotate && (
            <button
              type="button"
              onClick={onRotate}
              className="p-1.5 rounded bg-[#273447] hover:bg-[#22D3EE]/20 hover:text-[#22D3EE] text-slate-300 transition-colors"
              title="Rotate Feed"
            >
              <span className="material-symbols-outlined text-[16px]">rotate_right</span>
            </button>
          )}
          {onSnapshot && (
            <button
              type="button"
              onClick={onSnapshot}
              className="p-1.5 rounded bg-[#273447] hover:bg-[#22D3EE]/20 hover:text-[#22D3EE] text-slate-300 transition-colors"
              title="Snapshot"
            >
              <span className="material-symbols-outlined text-[16px]">photo_camera</span>
            </button>
          )}
          {onFullscreen && (
            <button
              type="button"
              onClick={onFullscreen}
              className="p-1.5 rounded bg-[#273447] hover:bg-[#22D3EE]/20 hover:text-[#22D3EE] text-slate-300 transition-colors"
              title="Fullscreen"
            >
              <span className="material-symbols-outlined text-[16px]">fullscreen</span>
            </button>
          )}
          {onToggleMinimize && (
            <button
              type="button"
              onClick={onToggleMinimize}
              className="p-1.5 rounded bg-[#273447] hover:bg-slate-600 text-slate-300 transition-colors"
              title="Minimize panel"
            >
              <span className="material-symbols-outlined text-[16px]">remove</span>
            </button>
          )}
        </div>
      </div>
    </div>
  );
};
