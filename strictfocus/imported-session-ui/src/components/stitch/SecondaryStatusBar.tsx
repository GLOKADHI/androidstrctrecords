import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';
import { useDesktopRuntime, isDesktopHost } from '../../services/DesktopRuntime';

export const SecondaryStatusBar: React.FC = () => {
  const { state } = useStrictSession();
  const desktopRuntime = useDesktopRuntime();

  // Format countdown timer (HH:MM:SS)
  const formatSeconds = (sec: number) => {
    const hours = Math.floor(sec / 3600);
    const minutes = Math.floor((sec % 3600) / 60);
    const seconds = sec % 60;
    return `${hours.toString().padStart(2, '0')}:${minutes
      .toString()
      .padStart(2, '0')}:${seconds.toString().padStart(2, '0')}`;
  };

  const timerText = formatSeconds(state.timer.remainingSeconds);

  // PC camera stream status
  const pcStreaming =
    state.camera.isStreaming ||
    (isDesktopHost && !!desktopRuntime.snapshot?.camera.externalFrameDataUrl);

  // iOS camera stream status
  const iosStreaming =
    state.deviceConnections.devices.IOS.status === 'CONNECTED' ||
    (isDesktopHost &&
      desktopRuntime.ios_media_health?.control?.state === 'CONNECTED') ||
    !!desktopRuntime.ios_camera_preview?.jpeg;

  // Android companion status
  const androidSynced =
    state.deviceConnections.devices.ANDROID.status === 'CONNECTED' ||
    state.deviceConnections.devices.ANDROID.status === 'HOST';

  const alertCount = state.proctoring.violationCount;

  return (
    <div className="w-full bg-[#0d121a] px-3 sm:px-6 py-2 flex items-center justify-between border-b border-[#273447] text-[12px] shadow-sm z-30 overflow-x-auto no-scrollbar">
      <div className="flex items-center gap-3 sm:gap-4 flex-nowrap">
        {/* 1. Session Status */}
        <div className="flex items-center gap-1.5 whitespace-nowrap">
          <span className="w-2.5 h-2.5 rounded-full bg-emerald-400 animate-pulse"></span>
          <span className="font-semibold text-emerald-400 text-[12px]">Session Active</span>
        </div>

        <div className="w-px h-3.5 bg-slate-700 hidden sm:block"></div>

        {/* 2. PC Camera */}
        <div className="flex items-center gap-1.5 whitespace-nowrap">
          <span className="material-symbols-outlined text-[16px] text-cyan-400">desktop_windows</span>
          <span className="text-slate-400">PC Camera:</span>
          <span className="font-medium text-slate-200 flex items-center gap-1">
            {pcStreaming ? 'Receiving' : 'Standby'}
            <span
              className={`w-1.5 h-1.5 rounded-full ${
                pcStreaming ? 'bg-emerald-400' : 'bg-slate-500'
              }`}
            ></span>
          </span>
        </div>

        <div className="w-px h-3.5 bg-slate-700 hidden sm:block"></div>

        {/* 3. iOS Camera */}
        <div className="flex items-center gap-1.5 whitespace-nowrap">
          <span className="material-symbols-outlined text-[16px] text-cyan-400">phone_iphone</span>
          <span className="text-slate-400">iOS Camera:</span>
          <span className="font-medium text-slate-200 flex items-center gap-1">
            {iosStreaming ? 'Receiving' : 'Paired'}
            <span
              className={`w-1.5 h-1.5 rounded-full ${
                iosStreaming ? 'bg-emerald-400' : 'bg-amber-400'
              }`}
            ></span>
          </span>
        </div>

        <div className="w-px h-3.5 bg-slate-700 hidden md:block"></div>

        {/* 4. Android Companion (Telemetry only - NO CAMERA TILE) */}
        <div className="hidden md:flex items-center gap-1.5 whitespace-nowrap">
          <span className="material-symbols-outlined text-[16px] text-emerald-400">android</span>
          <span className="text-slate-400">Android Companion:</span>
          <span className={`font-medium ${androidSynced ? 'text-emerald-400' : 'text-amber-300'}`}>
            {androidSynced ? 'Synced' : 'Connecting'}
          </span>
        </div>

        <div className="w-px h-3.5 bg-slate-700 hidden sm:block"></div>

        {/* 5. Alerts Indicator */}
        <div className="flex items-center gap-1.5 whitespace-nowrap">
          <span
            className={`material-symbols-outlined text-[16px] ${
              alertCount > 0 ? 'text-red-400' : 'text-amber-400'
            }`}
          >
            {alertCount > 0 ? 'error' : 'warning'}
          </span>
          <span className="text-slate-400">Alerts:</span>
          <span
            className={`font-semibold font-mono text-[11px] px-1.5 py-0.5 rounded border ${
              alertCount > 0
                ? 'text-red-400 bg-red-400/10 border-red-400/30'
                : 'text-amber-400 bg-amber-400/10 border-amber-400/20'
            }`}
          >
            {alertCount}
          </span>
        </div>
      </div>

      {/* 6. Time Remaining (Right Aligned) */}
      <div className="flex items-center gap-1.5 whitespace-nowrap pl-3">
        <span className="material-symbols-outlined text-[16px] text-cyan-400">schedule</span>
        <span className="text-slate-400 hidden xs:inline">Time Remaining:</span>
        <span className="font-mono text-slate-100 font-bold tracking-tight text-[13px]">
          {timerText}
        </span>
      </div>
    </div>
  );
};
