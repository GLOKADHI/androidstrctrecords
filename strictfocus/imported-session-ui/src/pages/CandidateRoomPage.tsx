import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface CandidateRoomPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const CandidateRoomPage: React.FC<CandidateRoomPageProps> = ({ onNavigate }) => {
  const [activeStep, setActiveStep] = useState(1);
  const [idVerified, setIdVerified] = useState(true);
  const [camerasAligned, setCamerasAligned] = useState(true);
  const [audioCalibrated, setAudioCalibrated] = useState(true);
  const [deskScanApproved, setDeskScanApproved] = useState(true);

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Candidate Admittance & Preflight Verification Room
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Perform institutional biometric matching, dual-angle camera field calibration, and 360° workspace security scans before admit.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => onNavigate('live-proctoring')}
            className="px-4 py-2 rounded-lg bg-[#22C55E] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22C55E]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">check_circle</span>
            <span>Admit Candidate to CS401</span>
          </button>
        </div>
      </div>

      {/* 4-Step Preflight Inspection Flow */}
      <div className="grid grid-cols-1 md:grid-cols-4 gap-4">
        {[
          {
            step: 1,
            title: 'Biometric ID Verification',
            desc: 'Face match confidence: 99.4%',
            status: idVerified ? 'VERIFIED' : 'PENDING',
            icon: 'badge',
          },
          {
            step: 2,
            title: 'Dual Camera Alignment',
            desc: 'PC 90° & iOS 45° angles locked',
            status: camerasAligned ? 'ALIGNED' : 'PENDING',
            icon: 'videocam',
          },
          {
            step: 3,
            title: 'Audio & Bluetooth Scan',
            desc: 'Ambient 28 dB · No headset detected',
            status: audioCalibrated ? 'CALIBRATED' : 'PENDING',
            icon: 'graphic_eq',
          },
          {
            step: 4,
            title: '360° Workspace Scan',
            desc: 'Desk clear · No secondary screens',
            status: deskScanApproved ? 'APPROVED' : 'PENDING',
            icon: 'view_in_ar',
          },
        ].map((item) => (
          <div
            key={item.step}
            onClick={() => setActiveStep(item.step)}
            className={`p-4 rounded-xl border cursor-pointer transition-all flex flex-col justify-between ${
              activeStep === item.step
                ? 'bg-[#181c24] border-[#4d8eff] shadow-lg shadow-[#4d8eff]/10'
                : 'bg-[#151D29] border-[#273447] hover:border-slate-600'
            }`}
          >
            <div>
              <div className="flex items-center justify-between mb-2">
                <span className="font-mono text-[10px] text-cyan-400 font-bold uppercase">
                  Step 0{item.step}
                </span>
                <span className="px-2 py-0.5 rounded font-mono text-[9px] font-bold bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
                  {item.status}
                </span>
              </div>
              <h3 className="font-heading font-bold text-[14px] text-white flex items-center gap-1.5">
                <span className="material-symbols-outlined text-[18px] text-[#adc6ff]">
                  {item.icon}
                </span>
                {item.title}
              </h3>
              <p className="text-[11px] text-slate-400 mt-1">{item.desc}</p>
            </div>
          </div>
        ))}
      </div>

      {/* Candidate Dossier & Camera Alignment Visualizer */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
        {/* Left: Verification Stream Stage */}
        <div className="lg:col-span-8 bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-4 shadow-lg">
          <div className="flex items-center justify-between border-b border-[#273447] pb-3">
            <span className="font-heading font-semibold text-[14px] text-white flex items-center gap-2">
              <span className="material-symbols-outlined text-[18px] text-cyan-400">
                camera_front
              </span>
              Biometric Calibration Feed & Gaze Test
            </span>
            <span className="font-mono text-[11px] text-emerald-400">FPS: 60 · LATENCY: 24ms</span>
          </div>

          <div className="relative aspect-video bg-[#0B0F14] rounded-lg border border-[#273447] overflow-hidden flex items-center justify-center">
            {/* Visual Crosshair for 3D Face Alignment */}
            <div className="absolute inset-0 flex items-center justify-center pointer-events-none">
              <div className="w-56 h-72 border-2 border-dashed border-[#22D3EE]/60 rounded-3xl flex flex-col justify-between p-3">
                <span className="bg-[#22D3EE]/20 text-[#22D3EE] text-[10px] font-mono px-2 py-0.5 rounded self-center font-bold">
                  POSITION FACE WITHIN RETICLE
                </span>
                <span className="bg-[#22C55E]/20 text-[#22C55E] text-[10px] font-mono px-2 py-0.5 rounded self-center font-bold">
                  BIOMETRIC CONVERGENCE: 99.4%
                </span>
              </div>
            </div>

            <div className="text-center p-4">
              <span className="material-symbols-outlined text-[48px] text-cyan-400 mb-2">
                face_retouching_natural
              </span>
              <p className="font-heading font-bold text-white text-[15px]">
                Arthur Pendelton (ST-992814)
              </p>
              <p className="font-mono text-[12px] text-slate-400 mt-0.5">
                Government ID & Student Biometrics Verified
              </p>
            </div>
          </div>
        </div>

        {/* Right: Security Checklist */}
        <div className="lg:col-span-4 bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-4 shadow-lg">
          <h2 className="font-heading font-bold text-[14px] text-white flex items-center gap-2 border-b border-[#273447] pb-3">
            <span className="material-symbols-outlined text-[18px] text-emerald-400">
              verified_user
            </span>
            Compliance Checklist
          </h2>

          <div className="flex flex-col gap-2.5 font-mono text-[12px]">
            <label className="flex items-center gap-2.5 p-2.5 rounded bg-[#0B0F14] border border-[#273447] cursor-pointer">
              <input
                type="checkbox"
                checked={idVerified}
                onChange={(e) => setIdVerified(e.target.checked)}
                className="rounded text-cyan-500 focus:ring-0"
              />
              <span className="text-slate-200">Government Photo ID Scanned</span>
            </label>

            <label className="flex items-center gap-2.5 p-2.5 rounded bg-[#0B0F14] border border-[#273447] cursor-pointer">
              <input
                type="checkbox"
                checked={camerasAligned}
                onChange={(e) => setCamerasAligned(e.target.checked)}
                className="rounded text-cyan-500 focus:ring-0"
              />
              <span className="text-slate-200">Secondary iOS Camera at 45° Angle</span>
            </label>

            <label className="flex items-center gap-2.5 p-2.5 rounded bg-[#0B0F14] border border-[#273447] cursor-pointer">
              <input
                type="checkbox"
                checked={audioCalibrated}
                onChange={(e) => setAudioCalibrated(e.target.checked)}
                className="rounded text-cyan-500 focus:ring-0"
              />
              <span className="text-slate-200">Noise Calibration Passed (&lt; 35 dB)</span>
            </label>

            <label className="flex items-center gap-2.5 p-2.5 rounded bg-[#0B0F14] border border-[#273447] cursor-pointer">
              <input
                type="checkbox"
                checked={deskScanApproved}
                onChange={(e) => setDeskScanApproved(e.target.checked)}
                className="rounded text-cyan-500 focus:ring-0"
              />
              <span className="text-slate-200">360° Workspace Sweep Approved</span>
            </label>
          </div>

          <div className="mt-auto pt-4 border-t border-[#273447]">
            <button
              type="button"
              onClick={() => onNavigate('live-proctoring')}
              className="w-full py-2.5 px-4 rounded-lg bg-[#22C55E] text-[#0B0F14] font-heading text-[13px] font-bold hover:bg-[#22C55E]/90 transition-all flex items-center justify-center gap-2 shadow-md"
            >
              <span className="material-symbols-outlined text-[18px]">verified</span>
              <span>Confirm Clearance & Admit</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
