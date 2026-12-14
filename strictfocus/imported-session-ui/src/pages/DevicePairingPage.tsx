import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';
import { useStrictSession } from '../providers/StrictSessionContext';

interface DevicePairingPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const DevicePairingPage: React.FC<DevicePairingPageProps> = ({ onNavigate }) => {
  const { state } = useStrictSession();
  const [pairingPin] = useState('849-210');

  const pairingUrl = `https://strictrecords.local/pair?pin=${pairingPin}&session=${state.meta.sessionId}`;

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Device Pairing & Multi-Angle Camera Setup
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Pair secondary iOS device via QR Code for 45° room surveillance and verify Android companion app synchronization.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => onNavigate('live-proctoring')}
            className="px-4 py-2 rounded-lg bg-[#22D3EE] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22D3EE]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">videocam</span>
            <span>Return to Live Console</span>
          </button>
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-5">
        {/* Left: iOS QR Code Pairing Card */}
        <div className="lg:col-span-6 bg-[#151D29] rounded-xl border border-[#273447] p-5 flex flex-col gap-4 shadow-lg">
          <div className="flex items-center justify-between border-b border-[#273447] pb-3">
            <div className="flex items-center gap-2">
              <span className="material-symbols-outlined text-[20px] text-cyan-400">
                qr_code_scanner
              </span>
              <h2 className="font-heading font-bold text-[15px] text-white">
                Pair Secondary iOS Camera
              </h2>
            </div>
            <span className="px-2 py-0.5 rounded font-mono text-[10px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
              WEBRTC READY
            </span>
          </div>

          <div className="flex flex-col sm:flex-row items-center gap-5 pt-2">
            {/* SVG QR Code Simulation */}
            <div className="w-44 h-44 bg-white p-3 rounded-xl flex items-center justify-center flex-shrink-0 shadow-md">
              <div className="w-full h-full border-4 border-black p-1 flex flex-col justify-between">
                <div className="flex justify-between">
                  <div className="w-8 h-8 bg-black"></div>
                  <div className="w-8 h-8 bg-black"></div>
                </div>
                <div className="text-center font-mono text-[9px] font-bold text-black">
                  SCAN WITH IPHONE
                </div>
                <div className="flex justify-between items-end">
                  <div className="w-8 h-8 bg-black"></div>
                  <div className="w-6 h-6 bg-black"></div>
                </div>
              </div>
            </div>

            <div className="flex flex-col gap-2.5">
              <span className="font-mono text-[11px] text-slate-400 uppercase font-semibold">
                Pairing PIN Code
              </span>
              <span className="font-mono text-[28px] font-bold text-[#22D3EE] tracking-wider leading-none">
                {pairingPin}
              </span>
              <p className="text-[12px] text-slate-300 leading-relaxed mt-1">
                Scan the QR code with iPhone Camera or open Safari and navigate to{' '}
                <code className="text-[#adc6ff] bg-[#0a0e16] px-1.5 py-0.5 rounded border border-[#273447] text-[11px]">
                  {pairingUrl}
                </code>
              </p>
              <span className="font-mono text-[11px] text-emerald-400 flex items-center gap-1.5 mt-1">
                <span className="w-2 h-2 rounded-full bg-emerald-400 animate-pulse"></span>
                Awaiting iOS WebRTC Signaling Handshake
              </span>
            </div>
          </div>

          {/* Setup Guidelines */}
          <div className="bg-[#0B0F14] p-3.5 rounded-lg border border-[#273447] flex flex-col gap-2 mt-2">
            <span className="font-mono text-[11px] font-bold text-slate-300 uppercase">
              Positioning Guidelines:
            </span>
            <ul className="text-[12px] text-slate-400 list-disc list-inside space-y-1">
              <li>Place iPhone on a tripod approximately 3–4 feet to the side.</li>
              <li>Ensure the camera angle is approximately 45° towards the examinee.</li>
              <li>Hands, keyboard, desktop surface, and candidate profile must be visible.</li>
              <li>Connect iPhone to AC power to prevent battery drainage during the exam.</li>
            </ul>
          </div>
        </div>

        {/* Right: Companion Devices Status */}
        <div className="lg:col-span-6 flex flex-col gap-4">
          {/* PC Webcam Status */}
          <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex items-center justify-between shadow-md">
            <div className="flex items-center gap-3">
              <div className="w-10 h-10 rounded-lg bg-[#273447] flex items-center justify-center text-cyan-400">
                <span className="material-symbols-outlined text-[22px]">desktop_windows</span>
              </div>
              <div>
                <span className="font-heading font-semibold text-[14px] text-white block">
                  Primary PC Webcam (Front Angle)
                </span>
                <span className="font-mono text-[11px] text-slate-400">
                  Resolution: 1920×1080 @ 60FPS · Direct Video Capture
                </span>
              </div>
            </div>
            <span className="px-2.5 py-1 rounded font-mono text-[11px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
              CONNECTED
            </span>
          </div>

          {/* iOS Camera Status */}
          <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex items-center justify-between shadow-md">
            <div className="flex items-center gap-3">
              <div className="w-10 h-10 rounded-lg bg-[#273447] flex items-center justify-center text-[#22D3EE]">
                <span className="material-symbols-outlined text-[22px]">phone_iphone</span>
              </div>
              <div>
                <span className="font-heading font-semibold text-[14px] text-white block">
                  iOS Side Angle Camera (CAM-02)
                </span>
                <span className="font-mono text-[11px] text-slate-400">
                  Apple iPhone 14 Pro · WebRTC P2P Room View
                </span>
              </div>
            </div>
            <span className="px-2.5 py-1 rounded font-mono text-[11px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
              PAIRED (45°)
            </span>
          </div>

          {/* Android Companion App Status (TELEMETRY ONLY - NO CAMERA) */}
          <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex items-center justify-between shadow-md">
            <div className="flex items-center gap-3">
              <div className="w-10 h-10 rounded-lg bg-[#273447] flex items-center justify-center text-emerald-400">
                <span className="material-symbols-outlined text-[22px]">android</span>
              </div>
              <div>
                <span className="font-heading font-semibold text-[14px] text-white block">
                  Android Companion App (Usage Monitoring)
                </span>
                <span className="font-mono text-[11px] text-slate-400">
                  Samsung Galaxy A55 5G · App-Usage & Biometric Telemetry
                </span>
              </div>
            </div>
            <span className="px-2.5 py-1 rounded font-mono text-[11px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
              SYNCED
            </span>
          </div>
        </div>
      </div>
    </div>
  );
};
