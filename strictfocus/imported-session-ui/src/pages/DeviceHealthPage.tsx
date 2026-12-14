import React from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface DeviceHealthPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const DeviceHealthPage: React.FC<DeviceHealthPageProps> = ({ onNavigate }) => {
  const devices = [
    {
      name: 'Primary PC Webcam',
      platform: 'Windows Desktop (DirectShow)',
      status: 'Optimal',
      metrics: [
        { label: 'Resolution', value: '1920 × 1080 (1080p)' },
        { label: 'Framerate', value: '60.0 FPS' },
        { label: 'Video Bitrate', value: '4.2 Mbps' },
        { label: 'Packet Loss', value: '0.00%' },
        { label: 'Hardware Decode', value: 'Direct3D11 Accelerated' },
      ],
      color: 'text-emerald-400',
    },
    {
      name: 'Secondary iOS Camera',
      platform: 'Apple iPhone 14 Pro (iOS Safari WebRTC)',
      status: 'Optimal',
      metrics: [
        { label: 'Resolution', value: '1280 × 720 (720p)' },
        { label: 'Framerate', value: '30.0 FPS' },
        { label: 'Battery Level', value: '92% (AC Charging)' },
        { label: 'Thermal State', value: 'Nominal (34°C)' },
        { label: 'WebRTC RTT', value: '18ms' },
      ],
      color: 'text-emerald-400',
    },
    {
      name: 'Android Companion Sensor',
      platform: 'Samsung Galaxy A55 5G (StrictRecords Companion)',
      status: 'Synced',
      metrics: [
        { label: 'Biometric Heart Rate', value: '72 BPM (Stable)' },
        { label: 'Ambient Noise Sensor', value: '28 dB (Room Quiet)' },
        { label: 'Foreground App Guard', value: 'Mi Fitness & Sweatcoin Whitelisted' },
        { label: 'Background Sync', value: 'Active (BLE 5.3)' },
      ],
      color: 'text-emerald-400',
    },
  ];

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Device Health & WebRTC Telemetry
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Real-time diagnostics for hardware decoders, network packet jitter, thermal stability, and peripheral integrity.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => onNavigate('live-proctoring')}
            className="px-4 py-2 rounded-lg bg-[#22D3EE] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22D3EE]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">videocam</span>
            <span>Inspect Live Stream</span>
          </button>
        </div>
      </div>

      {/* Device Diagnostics Grid */}
      <div className="grid grid-cols-1 lg:grid-cols-3 gap-5">
        {devices.map((d) => (
          <div
            key={d.name}
            className="bg-[#151D29] rounded-xl border border-[#273447] p-5 flex flex-col justify-between shadow-md"
          >
            <div>
              <div className="flex items-center justify-between mb-2">
                <span className="font-mono text-[10px] text-slate-400 uppercase font-semibold">
                  Hardware Diagnostic
                </span>
                <span className="px-2 py-0.5 rounded font-mono text-[10px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
                  {d.status}
                </span>
              </div>
              <h3 className="font-heading text-[16px] font-bold text-white leading-snug">
                {d.name}
              </h3>
              <p className="font-mono text-[11px] text-slate-400 mt-0.5">{d.platform}</p>

              <div className="mt-4 flex flex-col gap-2 pt-3 border-t border-[#273447]/60">
                {d.metrics.map((m) => (
                  <div
                    key={m.label}
                    className="flex items-center justify-between p-2 rounded bg-[#0B0F14] border border-[#273447]/50 font-mono text-[11px]"
                  >
                    <span className="text-slate-400">{m.label}</span>
                    <span className="text-white font-semibold">{m.value}</span>
                  </div>
                ))}
              </div>
            </div>
          </div>
        ))}
      </div>

      {/* Network Infrastructure Health */}
      <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-3">
        <h2 className="font-heading font-bold text-[15px] text-white flex items-center gap-2">
          <span className="material-symbols-outlined text-[18px] text-cyan-400">lan</span>
          WebRTC Signaling & ICE Infrastructure
        </h2>
        <div className="grid grid-cols-1 sm:grid-cols-4 gap-3 pt-1">
          <div className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
            <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
              ICE Connection
            </span>
            <span className="font-mono text-[14px] text-emerald-400 font-bold block mt-1">
              CONNECTED (P2P)
            </span>
          </div>
          <div className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
            <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
              STUN / TURN Server
            </span>
            <span className="font-mono text-[13px] text-slate-200 font-bold block mt-1">
              stun.strictrecords.local:3478
            </span>
          </div>
          <div className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
            <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
              Round Trip Time
            </span>
            <span className="font-mono text-[14px] text-cyan-400 font-bold block mt-1">
              18.4 ms avg
            </span>
          </div>
          <div className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
            <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
              Cipher Suite
            </span>
            <span className="font-mono text-[13px] text-slate-200 font-bold block mt-1">
              TLS_AES_256_GCM_SHA384
            </span>
          </div>
        </div>
      </div>
    </div>
  );
};
