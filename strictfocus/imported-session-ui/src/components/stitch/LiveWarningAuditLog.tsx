import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';

export const LiveWarningAuditLog: React.FC = () => {
  const { state } = useStrictSession();

  // Baseline telemetry events
  const defaultEvents = [
    {
      id: 'evt-1',
      time: '14:22:04',
      type: 'INFO',
      message: 'Continuous face match verified across dual cameras. Confidence: 99.4%',
      source: 'AI-CORE-04',
    },
    {
      id: 'evt-2',
      time: '14:15:30',
      type: 'INFO',
      message: 'Network jitter minimal. Bitrate stable at 4.2 Mbps.',
      source: 'STREAM-MONITOR',
    },
    {
      id: 'evt-3',
      time: '14:00:00',
      type: 'SESSION_START',
      message: 'Candidate Arthur Pendelton authenticated and admitted to CS401 Exam Room.',
      source: 'AUTH-SYSTEM',
    },
  ];

  // Map real violations if any exist
  const violationEvents = state.proctoring.violations.map((v) => {
    const time = v.timestampIso ? new Date(v.timestampIso).toLocaleTimeString() : 'NOW';
    return {
      id: v.id,
      time,
      type: v.severity === 'CRITICAL' ? 'CRITICAL' : 'WARN',
      message: `${v.category}: ${v.description}`,
      source: 'GUARD-ENGINE',
    };
  });

  const allEvents = [...violationEvents, ...defaultEvents];

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] p-3 sm:p-4 flex flex-col gap-3 shadow-lg">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2">
          <span className="material-symbols-outlined text-[20px] text-[#22D3EE]">history_edu</span>
          <span className="font-heading font-semibold text-[14px] text-white">
            Live Warning Feed & Telemetry Log
          </span>
        </div>
        <span className="font-mono text-[10px] text-slate-400 font-bold tracking-wider">
          STREAM BUFFER: REAL-TIME
        </span>
      </div>

      <div className="flex flex-col gap-1.5 font-mono text-[11px] max-h-48 overflow-y-auto pr-1">
        {allEvents.map((evt) => (
          <div
            key={evt.id}
            className="flex items-center justify-between p-2 rounded bg-[#0B0F14]/70 border border-[#273447]/80 gap-2"
          >
            <div className="flex items-center gap-2 sm:gap-3 truncate">
              <span className="text-slate-400 flex-shrink-0 text-[10px]">{evt.time}</span>
              <span
                className={`px-1.5 py-0.2 rounded text-[9px] font-bold tracking-tight uppercase flex-shrink-0 border ${
                  evt.type === 'CRITICAL'
                    ? 'bg-red-500/20 text-red-400 border-red-500/40'
                    : evt.type === 'WARN'
                    ? 'bg-amber-400/15 text-amber-400 border-amber-400/30'
                    : evt.type === 'SESSION_START'
                    ? 'bg-[#22D3EE]/15 text-[#22D3EE] border-[#22D3EE]/30'
                    : 'bg-[#22C55E]/15 text-[#22C55E] border-[#22C55E]/30'
                }`}
              >
                {evt.type}
              </span>
              <span className="text-slate-200 truncate">{evt.message}</span>
            </div>
            <span className="text-slate-500 text-[9px] font-semibold flex-shrink-0 hidden sm:inline">
              {evt.source}
            </span>
          </div>
        ))}
      </div>
    </div>
  );
};
