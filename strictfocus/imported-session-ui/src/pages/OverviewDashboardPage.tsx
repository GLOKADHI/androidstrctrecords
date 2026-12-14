import React from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface OverviewDashboardPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const OverviewDashboardPage: React.FC<OverviewDashboardPageProps> = ({ onNavigate }) => {
  const metrics = [
    { label: 'Active Sessions', value: '48', change: '+4 from yesterday', icon: 'grid_view', color: 'text-[#4edea3]' },
    { label: 'Total Examinees', value: '1,248', change: '100% verified', icon: 'badge', color: 'text-[#22D3EE]' },
    { label: 'Average Stream Health', value: '99.98%', change: 'Ultra-low latency', icon: 'vital_signs', color: 'text-emerald-400' },
    { label: 'Active Flags', value: '12', change: '8 require review', icon: 'flag', color: 'text-amber-400' },
  ];

  const cohorts = [
    {
      id: 'SR-2026-001',
      title: 'CS401 Final Examination — Section B',
      proctor: 'Arthur P.',
      examinees: '48 / 48 Active',
      status: 'In Progress',
      health: '99.98%',
      incidents: 0,
      startedAt: '14:00',
    },
    {
      id: 'SR-2026-002',
      title: 'BIO301 Genetics — Spring Final',
      proctor: 'Elena M.',
      examinees: '32 / 32 Active',
      status: 'In Progress',
      health: '99.85%',
      incidents: 2,
      startedAt: '14:15',
    },
    {
      id: 'SR-2026-003',
      title: 'CHEM202 Organic Chemistry — Midterm',
      proctor: 'David K.',
      examinees: '64 / 64 Active',
      status: 'In Progress',
      health: '99.91%',
      incidents: 1,
      startedAt: '13:30',
    },
    {
      id: 'SR-2026-004',
      title: 'LAW504 Professional Ethics Exam',
      proctor: 'Sarah T.',
      examinees: '24 / 24 Active',
      status: 'In Progress',
      health: '100%',
      incidents: 0,
      startedAt: '14:30',
    },
  ];

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Institutional Proctoring Operations Center
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Real-time multi-stream monitoring, automated AI gaze tracking, and dual-device security across active cohorts.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => onNavigate('live-proctoring')}
            className="px-4 py-2 rounded-lg bg-[#22D3EE] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22D3EE]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">videocam</span>
            <span>Open Live Console (CAM-01 / CAM-02)</span>
          </button>
        </div>
      </div>

      {/* 4 Metric Cards */}
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        {metrics.map((m) => (
          <div
            key={m.label}
            className="bg-[#151D29] p-4 rounded-xl border border-[#273447] flex flex-col justify-between shadow-md"
          >
            <div className="flex items-center justify-between">
              <span className="font-mono text-[11px] text-slate-400 font-semibold uppercase">
                {m.label}
              </span>
              <span className={`material-symbols-outlined text-[20px] ${m.color}`}>{m.icon}</span>
            </div>
            <div className="mt-3">
              <span className={`font-heading text-[26px] font-bold ${m.color} block leading-tight`}>
                {m.value}
              </span>
              <span className="text-[11px] text-slate-400 font-mono mt-0.5 block">{m.change}</span>
            </div>
          </div>
        ))}
      </div>

      {/* Active Exam Cohorts Grid */}
      <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 sm:p-5 shadow-lg flex flex-col gap-4">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2">
            <span className="material-symbols-outlined text-[20px] text-cyan-400">grid_view</span>
            <h2 className="font-heading text-[16px] font-bold text-white">
              Active Proctored Exam Cohorts
            </h2>
          </div>
          <span className="font-mono text-[11px] text-emerald-400 font-bold bg-emerald-500/10 px-2.5 py-1 rounded border border-emerald-500/20">
            ALL SYSTEMS NORMAL
          </span>
        </div>

        <div className="overflow-x-auto no-scrollbar">
          <table className="w-full text-left text-[12px]">
            <thead className="border-b border-[#273447] text-slate-400 font-mono text-[10px] uppercase">
              <tr>
                <th className="pb-3 px-2">Session ID</th>
                <th className="pb-3 px-2">Examination Title</th>
                <th className="pb-3 px-2">Chief Proctor</th>
                <th className="pb-3 px-2">Attendance</th>
                <th className="pb-3 px-2">Stream Health</th>
                <th className="pb-3 px-2">Violations</th>
                <th className="pb-3 px-2 text-right">Action</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[#273447]/60">
              {cohorts.map((c) => (
                <tr key={c.id} className="hover:bg-[#181c24]/50 transition-colors">
                  <td className="py-3 px-2 font-mono text-cyan-400 font-semibold">{c.id}</td>
                  <td className="py-3 px-2 font-medium text-white">{c.title}</td>
                  <td className="py-3 px-2 text-slate-300">{c.proctor}</td>
                  <td className="py-3 px-2 font-mono text-slate-300">{c.examinees}</td>
                  <td className="py-3 px-2">
                    <span className="inline-flex items-center gap-1 font-mono text-emerald-400">
                      <span className="w-1.5 h-1.5 rounded-full bg-emerald-400"></span>
                      {c.health}
                    </span>
                  </td>
                  <td className="py-3 px-2">
                    <span
                      className={`font-mono font-bold px-1.5 py-0.2 rounded border text-[10px] ${
                        c.incidents > 0
                          ? 'bg-amber-400/10 text-amber-400 border-amber-400/30'
                          : 'bg-[#1c2028] text-slate-400 border-[#273447]'
                      }`}
                    >
                      {c.incidents}
                    </span>
                  </td>
                  <td className="py-3 px-2 text-right">
                    <button
                      type="button"
                      onClick={() => onNavigate('live-proctoring')}
                      className="px-2.5 py-1 rounded bg-[#273447] hover:bg-cyan-500/20 hover:text-cyan-400 text-slate-200 font-mono text-[11px] font-semibold transition-all border border-[#273447]"
                    >
                      Inspect Feed →
                    </button>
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
