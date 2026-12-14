/**
 * StrictRecords — Non-Obtrusive Warning Overlays & Critical Alert Dialog
 *
 * Implements Phase 1, Requirement 4:
 * - Compact non-blocking toast notifications that never cover workspace or cameras
 * - Expandable warning details
 * - Prominent modal ONLY for CRITICAL warnings requiring user acknowledgement
 */

import React, { useState, useEffect } from 'react';
import { AlertTriangle, AlertCircle, Info, X, ShieldAlert, Check } from 'lucide-react';
import { useProctorLayout, IProctorWarning } from '../../providers/ProctorLayoutContext';

export const ProctorWarningBanners: React.FC = () => {
  const { telemetry, activeCriticalWarning, dismissCriticalWarning } = useProctorLayout();
  const [activeToast, setActiveToast] = useState<IProctorWarning | null>(null);

  // Monitor latest warning and show a small auto-dismissing toast if not critical
  useEffect(() => {
    if (telemetry.warnings.length === 0) return;
    const latest = telemetry.warnings[telemetry.warnings.length - 1];
    if (latest && latest.severity !== 'CRITICAL' && !latest.resolved) {
      setActiveToast(latest);
      const timer = setTimeout(() => {
        setActiveToast(prev => (prev?.id === latest.id ? null : prev));
      }, 5000);
      return () => clearTimeout(timer);
    }
  }, [telemetry.warnings]);

  return (
    <>
      {/* 1. Small Non-Blocking Toast (Bottom-Right, non-obtrusive) */}
      {activeToast && (
        <aside
          role="status"
          aria-live="polite"
          className="fixed bottom-14 right-4 z-40 max-w-sm rounded-xl p-3 shadow-xl border bg-[#0E1522]/95 backdrop-blur-md flex items-start gap-2.5 transition-all duration-300 animate-slide-up"
          style={{
            borderColor:
              activeToast.severity === 'WARNING'
                ? '#F59E0B'
                : activeToast.severity === 'ADVISORY'
                ? '#38BDF8'
                : '#A855F7',
          }}
        >
          <div className="shrink-0 mt-0.5">
            {activeToast.severity === 'WARNING' ? (
              <AlertTriangle className="w-4 h-4 text-amber-400" />
            ) : activeToast.severity === 'ADVISORY' ? (
              <AlertCircle className="w-4 h-4 text-sky-400" />
            ) : (
              <Info className="w-4 h-4 text-purple-400" />
            )}
          </div>
          <div className="flex-1 min-w-0 text-xs">
            <div className="flex items-center justify-between gap-2">
              <strong className="text-slate-100 font-semibold truncate">
                [{activeToast.severity}] {activeToast.title}
              </strong>
              <span className="text-[10px] text-slate-400 font-mono">
                {activeToast.timestampIso.split('T')[1]?.slice(0, 8)}
              </span>
            </div>
            <p className="text-slate-300 mt-0.5 text-[11px] leading-snug line-clamp-2">
              {activeToast.description}
            </p>
          </div>
          <button
            type="button"
            onClick={() => setActiveToast(null)}
            className="p-1 rounded text-slate-400 hover:text-white transition-colors shrink-0"
            aria-label="Dismiss notification"
          >
            <X className="w-3.5 h-3.5" />
          </button>
        </aside>
      )}

      {/* 2. Prominent Modal ONLY for CRITICAL Warnings requiring acknowledgement */}
      {activeCriticalWarning && (
        <div className="fixed inset-0 z-50 bg-black/85 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="bg-[#141824] border-2 border-red-500 rounded-2xl max-w-md w-full p-5 shadow-2xl shadow-red-950/60 animate-in fade-in zoom-in duration-200">
            <div className="flex items-center gap-3 border-b border-red-900/60 pb-3">
              <div className="w-9 h-9 rounded-xl bg-red-950 border border-red-600 flex items-center justify-center text-red-400 shrink-0">
                <ShieldAlert className="w-5 h-5" />
              </div>
              <div>
                <span className="text-[10px] font-bold tracking-widest text-red-400 uppercase font-mono">
                  Critical Integrity Warning
                </span>
                <h3 className="text-sm font-bold text-white">{activeCriticalWarning.title}</h3>
              </div>
            </div>

            <div className="py-4 space-y-2 text-xs text-slate-300">
              <p className="leading-relaxed bg-red-950/30 p-3 rounded-lg border border-red-900/40 text-red-200">
                {activeCriticalWarning.description}
              </p>
              <div className="text-[11px] text-slate-400 flex items-center justify-between font-mono pt-1">
                <span>Source: {activeCriticalWarning.sourceId}</span>
                <span>Time: {activeCriticalWarning.timestampIso.replace('T', ' ').replace('Z', '')}</span>
              </div>
            </div>

            <div className="pt-2 flex justify-end gap-2 border-t border-slate-800">
              <button
                type="button"
                onClick={dismissCriticalWarning}
                className="px-4 py-2 rounded-xl bg-red-600 hover:bg-red-500 text-white font-semibold text-xs flex items-center gap-1.5 shadow-lg shadow-red-900/40 transition-colors"
              >
                <Check className="w-3.5 h-3.5" />
                <span>Acknowledge &amp; Resume</span>
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
};
