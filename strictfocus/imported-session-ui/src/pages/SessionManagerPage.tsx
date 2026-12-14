import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface SessionManagerPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const SessionManagerPage: React.FC<SessionManagerPageProps> = ({ onNavigate }) => {
  const [filter, setFilter] = useState<'ALL' | 'ACTIVE' | 'SCHEDULED' | 'COMPLETED'>('ALL');

  const sessions = [
    {
      id: 'SR-2026-001',
      title: 'CS401 Final Examination — Section B',
      date: 'Today, 14:00 - 16:00',
      policy: 'STRICT_CLOSED_BOOK',
      examinees: 48,
      status: 'ACTIVE',
    },
    {
      id: 'SR-2026-002',
      title: 'BIO301 Genetics — Spring Final',
      date: 'Today, 14:15 - 17:15',
      policy: 'OPEN_SCRATCHPAD_ONLY',
      examinees: 32,
      status: 'ACTIVE',
    },
    {
      id: 'SR-2026-005',
      title: 'ENG102 Academic Writing & Rhetoric',
      date: 'Tomorrow, 09:00 - 11:30',
      policy: 'STRICT_CLOSED_BOOK',
      examinees: 110,
      status: 'SCHEDULED',
    },
    {
      id: 'SR-2026-006',
      title: 'MATH205 Differential Equations',
      date: 'Tomorrow, 13:00 - 15:00',
      policy: 'CALCULATOR_PERMITTED',
      examinees: 75,
      status: 'SCHEDULED',
    },
    {
      id: 'SR-2026-000',
      title: 'CS301 Algorithms & Data Structures',
      date: 'Yesterday, 10:00 - 12:30',
      policy: 'STRICT_CLOSED_BOOK',
      examinees: 56,
      status: 'COMPLETED',
    },
  ];

  const filtered = sessions.filter(
    (s) => filter === 'ALL' || s.status === filter
  );

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Examination Session Manager
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Configure examination schedules, assign proctor cohorts, and calibrate dual-camera security enforcement rules.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => alert('New examination session wizard initialized')}
            className="px-4 py-2 rounded-lg bg-[#4d8eff] text-white font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#4d8eff]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">add</span>
            <span>Schedule New Session</span>
          </button>
        </div>
      </div>

      {/* Filter Tabs */}
      <div className="flex items-center gap-2 border-b border-[#273447] pb-3">
        {(['ALL', 'ACTIVE', 'SCHEDULED', 'COMPLETED'] as const).map((tab) => (
          <button
            key={tab}
            type="button"
            onClick={() => setFilter(tab)}
            className={`px-3 py-1.5 rounded-lg font-mono text-[11px] font-semibold transition-all border ${
              filter === tab
                ? 'bg-[#adc6ff]/15 text-[#adc6ff] border-[#adc6ff]/30'
                : 'text-slate-400 hover:text-slate-200 border-transparent'
            }`}
          >
            {tab}
          </button>
        ))}
      </div>

      {/* Sessions Grid */}
      <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
        {filtered.map((s) => (
          <div
            key={s.id}
            className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col justify-between shadow-md gap-3"
          >
            <div>
              <div className="flex items-center justify-between mb-2">
                <span className="font-mono text-[11px] text-cyan-400 font-bold">{s.id}</span>
                <span
                  className={`px-2 py-0.5 rounded font-mono text-[10px] font-bold uppercase border ${
                    s.status === 'ACTIVE'
                      ? 'bg-emerald-500/15 text-emerald-400 border-emerald-500/30'
                      : s.status === 'SCHEDULED'
                      ? 'bg-cyan-500/15 text-cyan-400 border-cyan-500/30'
                      : 'bg-slate-700/50 text-slate-400 border-slate-600'
                  }`}
                >
                  {s.status}
                </span>
              </div>
              <h3 className="font-heading text-[15px] font-bold text-white leading-snug">
                {s.title}
              </h3>
              <p className="font-mono text-[11px] text-slate-400 mt-1 flex items-center gap-1.5">
                <span className="material-symbols-outlined text-[14px]">calendar_today</span>
                {s.date}
              </p>
            </div>

            <div className="pt-2 border-t border-[#273447]/60 flex items-center justify-between text-[11px]">
              <span className="font-mono text-slate-400">
                Candidates: <strong className="text-white">{s.examinees}</strong>
              </span>
              <button
                type="button"
                onClick={() => onNavigate('live-proctoring')}
                className="px-2.5 py-1 rounded bg-[#273447] hover:bg-[#4d8eff]/20 hover:text-[#adc6ff] text-slate-200 font-mono text-[11px] font-semibold transition-all border border-[#273447]"
              >
                {s.status === 'ACTIVE' ? 'Monitor Session →' : 'View Roster →'}
              </button>
            </div>
          </div>
        ))}
      </div>
    </div>
  );
};
