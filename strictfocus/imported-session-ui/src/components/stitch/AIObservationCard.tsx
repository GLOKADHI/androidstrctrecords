import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';

export const AIObservationCard: React.FC = () => {
  const { state } = useStrictSession();
  const gaze = state.camera.gazeDirection;
  const isGazeAway = gaze === 'AWAY';
  const hasMultipleFaces = gaze === 'MULTIPLE_FACES';

  const stabilityIndex = hasMultipleFaces ? 4.2 : isGazeAway ? 7.5 : 9.8;
  const stabilityPct = Math.round(stabilityIndex * 10);

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-3 shadow-lg">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2">
          <span className="material-symbols-outlined text-[20px] text-[#22D3EE]">psychology</span>
          <span className="font-heading font-semibold text-[14px] text-white">
            AI Observation Summary
          </span>
        </div>
        <span className="relative flex h-2 w-2">
          <span className="animate-ping absolute inline-flex h-full w-full rounded-full bg-[#22C55E] opacity-75"></span>
          <span className="relative inline-flex rounded-full h-2 w-2 bg-[#22C55E]"></span>
        </span>
      </div>

      <p className="text-[12px] text-slate-300 leading-relaxed">
        {hasMultipleFaces
          ? 'CRITICAL ALERT: Secondary person detected in the peripheral camera frame. Examiner verification requested.'
          : isGazeAway
          ? 'ATTENTION: Minor off-screen gaze shift detected. AI gaze vector re-centering onto primary display area.'
          : 'Neural network inference indicates consistent attentive behavior. Gaze vector locked onto primary display area for 99.8% of elapsed session time. No secondary devices detected in dual-camera field of view. Audio signature remains within baseline parameters.'}
      </p>

      <div className="flex flex-col gap-1.5 pt-1 border-t border-[#273447]">
        <div className="flex items-center justify-between font-mono text-[11px]">
          <span className="text-slate-400">Focus Stability Index</span>
          <span className="text-[#22D3EE] font-bold">{stabilityIndex.toFixed(1)} / 10</span>
        </div>
        <div className="w-full bg-[#0B0F14] h-1.5 rounded overflow-hidden">
          <div
            className={`h-full transition-all duration-500 ${
              stabilityIndex >= 8 ? 'bg-[#22D3EE]' : 'bg-amber-400'
            }`}
            style={{ width: `${stabilityPct}%` }}
          ></div>
        </div>
      </div>
    </div>
  );
};
