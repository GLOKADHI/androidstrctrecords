import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';

interface CandidateProfileCardProps {
  name?: string;
  candidateId?: string;
  section?: string;
  initials?: string;
}

export const CandidateProfileCard: React.FC<CandidateProfileCardProps> = ({
  name = 'Arthur Pendelton',
  candidateId = 'ST-992814',
  section = 'Section B',
  initials = 'AP',
}) => {
  const { state } = useStrictSession();
  const flagsCount = state.proctoring.violationCount;
  const integrityScore = Math.max(0, 100 - flagsCount * 15);

  return (
    <div className="bg-[#151D29] rounded-xl border border-[#273447] p-4 flex flex-col gap-3 shadow-lg">
      <div className="flex items-center gap-3">
        <div className="w-12 h-12 rounded-full bg-[#273447] border border-cyan-500/30 flex items-center justify-center text-[#22D3EE] font-heading text-[16px] font-bold select-none shadow-sm">
          {initials}
        </div>
        <div>
          <span className="font-heading font-bold text-[15px] text-white block leading-tight">
            {name}
          </span>
          <span className="font-mono text-[11px] text-slate-400">
            ID: {candidateId} · {section}
          </span>
        </div>
      </div>

      <div className="grid grid-cols-2 gap-2 pt-1">
        <div className="bg-[#0B0F14] p-2.5 rounded-lg border border-[#273447]">
          <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
            Integrity Score
          </span>
          <span
            className={`font-heading text-[20px] font-bold ${
              integrityScore >= 80 ? 'text-[#22C55E]' : 'text-amber-400'
            }`}
          >
            {integrityScore}%
          </span>
        </div>
        <div className="bg-[#0B0F14] p-2.5 rounded-lg border border-[#273447]">
          <span className="font-mono text-[10px] text-slate-400 uppercase block font-semibold">
            Flags Raised
          </span>
          <span
            className={`font-heading text-[20px] font-bold ${
              flagsCount > 0 ? 'text-red-400' : 'text-slate-100'
            }`}
          >
            {flagsCount}
          </span>
        </div>
      </div>
    </div>
  );
};
