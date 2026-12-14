import React from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface ReportsAnalyticsPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const ReportsAnalyticsPage: React.FC<ReportsAnalyticsPageProps> = ({ onNavigate }) => {
  const breakdown = [
    { category: 'Nominal Attentive Behavior', percentage: 94.2, color: 'bg-emerald-400', count: 1176 },
    { category: 'Transient Gaze Shifts (< 5s)', percentage: 4.1, color: 'bg-cyan-400', count: 51 },
    { category: 'Audio Spikes (Cough / Ambient)', percentage: 1.2, color: 'bg-amber-400', count: 15 },
    { category: 'Flagged Multi-Face Anomaly', percentage: 0.5, color: 'bg-red-400', count: 6 },
  ];

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            Institutional Proctoring Analytics & Compliance Reports
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Cohort aggregate integrity indices, automated anomaly distribution charts, and proctor intervention efficiency telemetry.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => alert('Exporting full analytics dossier (CSV / PDF)')}
            className="px-4 py-2 rounded-lg bg-[#4d8eff] text-white font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#4d8eff]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">file_download</span>
            <span>Export Analytics CSV</span>
          </button>
        </div>
      </div>

      {/* Aggregate KPI Grid */}
      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
        {[
          { label: 'Overall Cohort Integrity', val: '98.6%', sub: '+0.4% from last semester', color: 'text-emerald-400' },
          { label: 'Avg Proctor Response Time', val: '1.4s', sub: 'Instantaneous audio push', color: 'text-cyan-400' },
          { label: 'False Positive Rate', val: '0.12%', sub: 'AI Neural model v4.2', color: 'text-[#adc6ff]' },
          { label: 'Flagged Escalations', val: '2', sub: 'Out of 1,248 candidates', color: 'text-amber-400' },
        ].map((k) => (
          <div key={k.label} className="bg-[#151D29] p-4 rounded-xl border border-[#273447] shadow-md">
            <span className="font-mono text-[11px] text-slate-400 uppercase font-semibold">{k.label}</span>
            <span className={`font-heading text-[26px] font-bold block mt-2 ${k.color}`}>{k.val}</span>
            <span className="text-[11px] text-slate-400 font-mono mt-0.5 block">{k.sub}</span>
          </div>
        ))}
      </div>

      {/* Integrity Distribution Breakdown */}
      <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-4">
        <h2 className="font-heading font-bold text-[16px] text-white flex items-center gap-2">
          <span className="material-symbols-outlined text-[20px] text-cyan-400">donut_large</span>
          Session Behavioral Taxonomy Breakdown
        </h2>

        {/* Stacked Progress Bar */}
        <div className="w-full h-4 rounded-lg bg-[#0B0F14] overflow-hidden flex shadow-inner">
          {breakdown.map((b) => (
            <div
              key={b.category}
              className={`h-full ${b.color} transition-all duration-500`}
              style={{ width: `${b.percentage}%` }}
              title={`${b.category}: ${b.percentage}%`}
            />
          ))}
        </div>

        {/* Legend */}
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3 pt-2">
          {breakdown.map((b) => (
            <div key={b.category} className="p-3 bg-[#0B0F14] rounded-lg border border-[#273447]">
              <div className="flex items-center gap-2 mb-1">
                <span className={`w-3 h-3 rounded-full ${b.color}`}></span>
                <span className="font-heading font-semibold text-[13px] text-white">{b.percentage}%</span>
              </div>
              <span className="text-[11px] text-slate-300 block">{b.category}</span>
              <span className="font-mono text-[10px] text-slate-500 mt-0.5 block">{b.count} events recorded</span>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
};
