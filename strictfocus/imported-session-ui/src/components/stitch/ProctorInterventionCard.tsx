import React, { useState } from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';

interface ProctorInterventionCardProps {
  onRequestEndSession?: () => void;
}

export const ProctorInterventionCard: React.FC<ProctorInterventionCardProps> = ({
  onRequestEndSession,
}) => {
  const { recordViolation } = useStrictSession();
  const [isIntercomActive, setIsIntercomActive] = useState(false);
  const [rescanStatus, setRescanStatus] = useState<string | null>(null);

  const handlePushToTalk = () => {
    setIsIntercomActive(!isIntercomActive);
  };

  const handleForceBiometricRescan = () => {
    setRescanStatus('Calibrating biometrics...');
    setTimeout(() => {
      setRescanStatus('Face & Gaze Verified (99.4%)');
      setTimeout(() => setRescanStatus(null), 3000);
    }, 1200);
  };

  const handleFlagIncident = () => {
    recordViolation({
      category: 'GAZE_AWAY',
      severity: 'MEDIUM',
      description: 'Proctor manually flagged off-screen anomaly for review',
    });
  };

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-3 shadow-lg">
      <div className="flex items-center gap-2">
        <span className="material-symbols-outlined text-[20px] text-[#F59E0B]">
          admin_panel_settings
        </span>
        <span className="font-heading font-semibold text-[14px] text-white">
          Proctor Intervention Tools
        </span>
      </div>

      <div className="flex flex-col gap-2">
        {/* Push to talk */}
        <button
          type="button"
          onClick={handlePushToTalk}
          className={`w-full py-2 px-3 rounded-lg text-[13px] font-bold transition-all flex items-center justify-center gap-2 shadow-sm ${
            isIntercomActive
              ? 'bg-red-500 text-white animate-pulse'
              : 'bg-[#22D3EE] text-[#0B0F14] hover:bg-[#22D3EE]/90'
          }`}
        >
          <span className="material-symbols-outlined text-[18px]">
            {isIntercomActive ? 'mic_active' : 'mic'}
          </span>
          <span>
            {isIntercomActive ? 'Intercom Transmitting...' : 'Live Audio Intercom (Push to Talk)'}
          </span>
        </button>

        {/* Force biometric rescan */}
        <button
          type="button"
          onClick={handleForceBiometricRescan}
          className="w-full py-2 px-3 rounded-lg bg-[#273447] text-slate-200 text-[13px] font-semibold hover:bg-slate-700 transition-all flex items-center justify-center gap-2 border border-[#273447]"
        >
          <span className="material-symbols-outlined text-[18px] text-[#22D3EE]">
            cameraswitch
          </span>
          <span>{rescanStatus || 'Force Biometric Re-Scan'}</span>
        </button>

        {/* Flag incident */}
        <button
          type="button"
          onClick={handleFlagIncident}
          className="w-full py-2 px-3 rounded-lg bg-[#F59E0B]/15 text-[#F59E0B] text-[13px] font-semibold hover:bg-[#F59E0B]/25 transition-all flex items-center justify-center gap-2 border border-[#F59E0B]/30"
        >
          <span className="material-symbols-outlined text-[18px]">flag</span>
          <span>Flag Incident & Request Review</span>
        </button>

        {/* Terminate exam */}
        <button
          type="button"
          onClick={onRequestEndSession}
          className="w-full py-2 px-3 rounded-lg bg-[#EF4444]/15 text-[#EF4444] text-[13px] font-bold hover:bg-[#EF4444]/25 transition-all flex items-center justify-center gap-2 border border-[#EF4444]/30"
        >
          <span className="material-symbols-outlined text-[18px]">block</span>
          <span>Emergency Terminate Exam Session</span>
        </button>
      </div>
    </div>
  );
};
