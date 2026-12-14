import React from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface EvidenceEventsPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const EvidenceEventsPage: React.FC<EvidenceEventsPageProps> = ({ onNavigate }) => {
  const events = [
    {
      id: 'EVT-SHA-8921',
      timestamp: '14:22:04.128',
      action: 'BIOMETRIC_FACE_MATCH_VERIFIED',
      actor: 'AI-CORE-04',
      hash: '9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08',
      verified: true,
    },
    {
      id: 'EVT-SHA-8920',
      timestamp: '14:22:00.000',
      action: 'FRAME_HASH_COMMIT_CAM01_CAM02',
      actor: 'STREAM-LEDGER',
      hash: '5e884898da28047151d0e56f8dc6292773603d0d6aabbdd62a11ef721d1542d8',
      verified: true,
    },
    {
      id: 'EVT-SHA-8919',
      timestamp: '14:15:30.000',
      action: 'NETWORK_JITTER_AUDIT_PASS',
      actor: 'STREAM-MONITOR',
      hash: '4b227777d4dd1fc61c6f884f48641d02b4d121d3fd328cb08b5531fcacdabf8a',
      verified: true,
    },
    {
      id: 'EVT-SHA-8918',
      timestamp: '14:00:00.000',
      action: 'CANDIDATE_ADMITTED_EXAM_CS401',
      actor: 'PROCTOR_ARTHUR_P',
      hash: 'ef2d127de37b942baad06145e54b0c619a1f22327b2ebbcfbec78f5564afe39d',
      verified: true,
    },
    {
      id: 'EVT-SHA-8917',
      timestamp: '13:58:12.000',
      action: 'IOS_CAMERA_LINK_WEBRTC_PAIR',
      actor: 'DISCOVERY_BLE',
      hash: 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855',
      verified: true,
    },
  ];

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Evidence Vault & Cryptographic Event Ledger
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Immutable SHA-256 event chaining ensuring institutional regulatory compliance, privacy masking verification, and accreditation readiness.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => alert('Cryptographic audit package generated and exported as signed JSON/PDF dossier')}
            className="px-4 py-2 rounded-lg bg-[#22C55E] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22C55E]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">download</span>
            <span>Export Verified Audit Dossier</span>
          </button>
        </div>
      </div>

      {/* Ledger Table */}
      <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-4">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2">
            <span className="material-symbols-outlined text-[20px] text-cyan-400">lock</span>
            <h2 className="font-heading text-[15px] font-bold text-white">
              Chain-of-Custody Telemetry Blocks
            </h2>
          </div>
          <span className="font-mono text-[11px] text-emerald-400 font-bold bg-emerald-500/10 px-2.5 py-1 rounded border border-emerald-500/20">
            CHAIN VERIFIED: 100% VALID
          </span>
        </div>

        <div className="overflow-x-auto no-scrollbar">
          <table className="w-full text-left text-[12px]">
            <thead className="border-b border-[#273447] text-slate-400 font-mono text-[10px] uppercase">
              <tr>
                <th className="pb-3 px-2">Block ID</th>
                <th className="pb-3 px-2">Timestamp</th>
                <th className="pb-3 px-2">Event Action</th>
                <th className="pb-3 px-2">Subsystem / Actor</th>
                <th className="pb-3 px-2">Cryptographic SHA-256 Hash</th>
                <th className="pb-3 px-2 text-right">Integrity</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[#273447]/60">
              {events.map((e) => (
                <tr key={e.id} className="hover:bg-[#181c24]/50 transition-colors">
                  <td className="py-3 px-2 font-mono text-cyan-400 font-semibold">{e.id}</td>
                  <td className="py-3 px-2 font-mono text-slate-300">{e.timestamp}</td>
                  <td className="py-3 px-2 font-semibold text-white">{e.action}</td>
                  <td className="py-3 px-2 font-mono text-slate-400">{e.actor}</td>
                  <td className="py-3 px-2 font-mono text-slate-400 text-[10px] truncate max-w-[200px]" title={e.hash}>
                    {e.hash}
                  </td>
                  <td className="py-3 px-2 text-right">
                    <span className="inline-flex items-center gap-1 font-mono text-[10px] font-bold text-emerald-400 bg-emerald-500/15 px-2 py-0.5 rounded border border-emerald-500/30">
                      <span className="material-symbols-outlined text-[13px]">verified</span>
                      VALID
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
};
