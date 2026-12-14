import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';

interface AndroidCompanionCardProps {
  deviceName?: string;
  isSynced?: boolean;
  heartRate?: string;
  ambientNoise?: string;
}

export const AndroidCompanionCard: React.FC<AndroidCompanionCardProps> = ({
  deviceName = 'Samsung Galaxy A55 5G (SM-A556E)',
  isSynced = true,
  heartRate = '72 BPM (Stable)',
  ambientNoise = '28 dB (Quiet)',
}) => {
  const { state } = useStrictSession();

  const isActuallySynced =
    isSynced &&
    (state.deviceConnections.devices.ANDROID.status === 'CONNECTED' ||
      state.deviceConnections.devices.ANDROID.status === 'HOST');

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] p-3 sm:p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3 shadow-lg">
      <div className="flex items-center gap-3">
        <div className="w-10 h-10 rounded-lg bg-[#273447] flex items-center justify-center text-[#22D3EE] flex-shrink-0">
          <span className="material-symbols-outlined text-[24px]">android</span>
        </div>
        <div>
          <div className="flex items-center gap-2">
            <span className="font-heading font-semibold text-[14px] text-white">
              Android Companion App Status
            </span>
            <span
              className={`px-2 py-0.5 rounded font-mono text-[10px] font-bold uppercase border ${
                isActuallySynced
                  ? 'bg-[#22C55E]/15 text-[#22C55E] border-[#22C55E]/30'
                  : 'bg-amber-400/15 text-amber-400 border-amber-400/30'
              }`}
            >
              {isActuallySynced ? 'Synced' : 'Pairing'}
            </span>
          </div>
          <span className="text-[11px] sm:text-[12px] text-slate-400 block mt-0.5">
            Device: {deviceName} · Biometric Heart Rate & Ambient Audio Stream Active
          </span>
        </div>
      </div>

      <div className="flex items-center gap-4 sm:gap-6 self-end sm:self-auto pt-2 sm:pt-0 border-t sm:border-t-0 border-[#273447]">
        <div className="flex flex-col text-left sm:text-right">
          <span className="font-mono text-[10px] text-slate-400 uppercase font-semibold">
            Heart Rate
          </span>
          <span className="font-mono text-[12px] sm:text-[13px] text-[#22D3EE] font-bold">
            {heartRate}
          </span>
        </div>
        <div className="flex flex-col text-left sm:text-right">
          <span className="font-mono text-[10px] text-slate-400 uppercase font-semibold">
            Ambient Noise
          </span>
          <span className="font-mono text-[12px] sm:text-[13px] text-[#22C55E] font-bold">
            {ambientNoise}
          </span>
        </div>
      </div>
    </div>
  );
};
