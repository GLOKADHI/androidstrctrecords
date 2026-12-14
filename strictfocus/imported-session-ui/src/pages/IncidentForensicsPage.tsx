import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface IncidentForensicsPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const IncidentForensicsPage: React.FC<IncidentForensicsPageProps> = ({ onNavigate }) => {
  const [selectedIncident, setSelectedIncident] = useState('INC-2026-9041');

  const incidents = [
    {
      id: 'INC-2026-9041',
      candidate: 'Arthur Pendelton (ST-992814)',
      timestamp: '14:22:04.128',
      category: 'GAZE_AWAY_12S',
      severity: 'MEDIUM',
      confidence: '98.2%',
      status: 'UNDER_REVIEW',
      notes: 'Off-screen gaze shift towards bottom-left desk corner for 12 continuous seconds.',
    },
    {
      id: 'INC-2026-9038',
      candidate: 'Marcus Vance (ST-881920)',
      timestamp: '14:18:12.440',
      category: 'MULTIPLE_FACES',
      severity: 'CRITICAL',
      confidence: '99.7%',
      status: 'CONFIRMED',
      notes: 'Secondary person appeared behind examinee in the PC webcam perimeter.',
    },
    {
      id: 'INC-2026-9031',
      candidate: 'Chloe Bennett (ST-771239)',
      timestamp: '14:05:49.012',
      category: 'AUDIO_EXCEEDED',
      severity: 'LOW',
      confidence: '91.0%',
      status: 'DISMISSED',
      notes: 'Transient cough registered at 42 dB. Ambient returned to baseline immediately.',
    },
  ];

  const current = incidents.find((i) => i.id === selectedIncident) || incidents[0];

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Incident Forensics & Biometric Auditing
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Frame-accurate forensic playback, multi-camera synchronized event review, and cryptographic chain-of-custody logging.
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
        {/* Left: Incident List (5 cols) */}
        <div className="lg:col-span-5 bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-3 shadow-lg">
          <div className="flex items-center justify-between border-b border-[#273447] pb-3">
            <span className="font-heading font-semibold text-[14px] text-white">
              Flagged Incidents ({incidents.length})
            </span>
            <span className="font-mono text-[11px] text-amber-400 font-bold">1 REQUIRES ACTION</span>
          </div>

          <div className="flex flex-col gap-2.5">
            {incidents.map((inc) => (
              <div
                key={inc.id}
                onClick={() => setSelectedIncident(inc.id)}
                className={`p-3 rounded-lg border cursor-pointer transition-all flex flex-col gap-1.5 ${
                  selectedIncident === inc.id
                    ? 'bg-[#181c24] border-[#4d8eff] shadow-sm'
                    : 'bg-[#0B0F14] border-[#273447] hover:border-slate-600'
                }`}
              >
                <div className="flex items-center justify-between">
                  <span className="font-mono text-[11px] font-bold text-cyan-400">{inc.id}</span>
                  <span
                    className={`px-2 py-0.2 rounded font-mono text-[9px] font-bold uppercase border ${
                      inc.severity === 'CRITICAL'
                        ? 'bg-red-500/20 text-red-400 border-red-500/30'
                        : inc.severity === 'MEDIUM'
                        ? 'bg-amber-400/15 text-amber-400 border-amber-400/30'
                        : 'bg-slate-700/50 text-slate-300 border-slate-600'
                    }`}
                  >
                    {inc.severity}
                  </span>
                </div>
                <span className="font-heading font-semibold text-[13px] text-white">
                  {inc.candidate}
                </span>
                <div className="flex items-center justify-between font-mono text-[11px] text-slate-400">
                  <span>{inc.category}</span>
                  <span>{inc.timestamp}</span>
                </div>
              </div>
            ))}
          </div>
        </div>

        {/* Right: Detailed Forensic Analysis (7 cols) */}
        <div className="lg:col-span-7 bg-[#151D29] rounded-xl border border-[#273447] p-5 flex flex-col gap-4 shadow-lg">
          <div className="flex items-center justify-between border-b border-[#273447] pb-3">
            <div>
              <span className="font-mono text-[11px] text-cyan-400 font-bold">{current.id}</span>
              <h2 className="font-heading font-bold text-[16px] text-white leading-tight">
                {current.category}
              </h2>
            </div>
            <span className="px-2.5 py-1 rounded font-mono text-[11px] font-bold bg-[#181c24] text-slate-200 border border-[#273447]">
              Confidence: {current.confidence}
            </span>
          </div>

          {/* Forensic Replay Snapshot */}
          <div className="relative aspect-video bg-[#0B0F14] rounded-lg border border-[#273447] overflow-hidden flex items-center justify-center">
            <div className="text-center p-4">
              <span className="material-symbols-outlined text-[42px] text-amber-400 mb-2">
                slow_motion_video
              </span>
              <p className="font-heading font-semibold text-white text-[14px]">
                Synchronized Dual-Stream Forensic Snapshot
              </p>
              <p className="font-mono text-[11px] text-slate-400 mt-1">
                Timestamp: {current.timestamp} · Frame Offset: +0.000s
              </p>
            </div>
          </div>

          <div className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
            <span className="font-mono text-[10px] text-slate-400 uppercase font-semibold block mb-1">
              AI Forensic Inference Report
            </span>
            <p className="text-[12px] text-slate-200 leading-relaxed">{current.notes}</p>
          </div>

          {/* Proctor Resolution Actions */}
          <div className="pt-2 border-t border-[#273447] flex items-center gap-2.5 flex-wrap">
            <button
              type="button"
              onClick={() => alert(`Incident ${current.id} dismissed as false positive`)}
              className="px-3.5 py-2 rounded-lg bg-[#273447] text-slate-200 hover:bg-slate-700 text-[12px] font-semibold transition-all border border-[#273447]"
            >
              Dismiss as False Positive
            </button>
            <button
              type="button"
              onClick={() => alert(`Warning dispatched to examinee for incident ${current.id}`)}
              className="px-3.5 py-2 rounded-lg bg-[#F59E0B]/20 text-[#F59E0B] hover:bg-[#F59E0B]/30 text-[12px] font-semibold transition-all border border-[#F59E0B]/40"
            >
              Issue Candidate Warning
            </button>
            <button
              type="button"
              onClick={() => alert(`Incident ${current.id} confirmed and escalated to Academic Senate`)}
              className="px-3.5 py-2 rounded-lg bg-red-950/40 text-red-300 hover:bg-red-900/50 text-[12px] font-bold transition-all border border-red-500/40 ml-auto"
            >
              Confirm & Escalate Violation
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
