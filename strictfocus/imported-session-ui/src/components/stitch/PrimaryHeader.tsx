import React from 'react';
import { useStrictSession } from '../../providers/StrictSessionContext';
import { useTheme } from '../../tokens/theme';

interface PrimaryHeaderProps {
  onToggleSidebar?: () => void;
  onOpenNotifications?: () => void;
  onOpenBroadcastModal?: () => void;
  onEmergencyLock?: () => void;
  isSidebarOpen?: boolean;
}

export const PrimaryHeader: React.FC<PrimaryHeaderProps> = ({
  onToggleSidebar,
  onOpenNotifications,
  onOpenBroadcastModal,
  onEmergencyLock,
  isSidebarOpen = true,
}) => {
  const { state, toggleAudioMute } = useStrictSession();
  const { theme, resolvedTheme, cycleTheme } = useTheme();

  return (
    <header className="fixed top-0 left-0 right-0 z-50 h-16 bg-[#0a0e16]/95 backdrop-blur-xl border-b border-[#273447]/80 flex items-center justify-between px-3 sm:px-6 shadow-[0_2px_12px_rgba(0,0,0,0.5)]">
      {/* Left: Mobile hamburger + Logo & Engine Badge */}
      <div className="flex items-center gap-3 sm:gap-4 flex-shrink-0">
        {onToggleSidebar && (
          <button
            type="button"
            onClick={onToggleSidebar}
            className="md:hidden p-1.5 rounded-lg bg-[#181c24] text-slate-300 hover:text-white border border-[#273447]"
            title="Toggle Menu"
            aria-label="Toggle navigation menu"
          >
            <span className="material-symbols-outlined text-[20px]">
              {isSidebarOpen ? 'close' : 'menu'}
            </span>
          </button>
        )}

        <div className="flex items-center gap-2.5">
          <div className="w-8 h-8 rounded-lg bg-gradient-to-br from-[#adc6ff]/20 to-[#4d8eff]/30 border border-[#adc6ff]/40 flex items-center justify-center text-[#adc6ff] shadow-sm shadow-[#4d8eff]/20">
            <span className="material-symbols-outlined text-[20px]">shield</span>
          </div>
          <div className="flex flex-col">
            <span className="font-heading text-[16px] font-bold tracking-tight text-white leading-none">
              StrictRecords
            </span>
          </div>
        </div>

        <div className="h-5 w-px bg-[#273447] hidden sm:block"></div>

        <div className="hidden lg:inline-flex items-center gap-2 px-2.5 py-1 rounded-full bg-[#181c24] border border-[#273447]">
          <span className="w-2 h-2 rounded-full bg-emerald-400 animate-pulse"></span>
          <span className="text-[12px] font-medium text-slate-300 whitespace-nowrap">
            Guard Engine v4.2 Active
          </span>
        </div>
      </div>

      {/* Center: Session & Stream Context */}
      <div className="hidden md:flex items-center gap-3 min-w-0 px-4">
        <div className="flex items-center gap-2.5 min-w-0">
          <span className="text-[13px] xl:text-[14px] font-semibold text-slate-100 truncate max-w-[240px] xl:max-w-none">
            CS401 Final Examination — Section B
          </span>
          <span className="px-2 py-0.5 rounded bg-[#1c2028] border border-[#273447] text-[11px] font-mono text-slate-400 whitespace-nowrap">
            {state.meta.sessionId || 'SR-2026-001'}
          </span>
          <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded bg-emerald-950/60 border border-emerald-500/30 text-emerald-400 text-[11px] font-medium whitespace-nowrap">
            <span className="w-1.5 h-1.5 rounded-full bg-emerald-400"></span>
            99.98% Stream Health
          </span>
        </div>
      </div>

      {/* Right: Session Action Controls & Proctor Profile */}
      <div className="flex items-center gap-2 sm:gap-2.5 flex-shrink-0">
        <button
          type="button"
          onClick={onOpenBroadcastModal}
          className="hidden sm:flex h-[36px] px-3 rounded-lg bg-[#181c24] hover:bg-[#262a33] text-slate-200 text-[12px] font-medium border border-[#273447] transition-all items-center gap-1.5 shadow-sm"
        >
          <span className="material-symbols-outlined text-[16px] text-cyan-400">campaign</span>
          <span>Broadcast</span>
        </button>

        <button
          type="button"
          onClick={toggleAudioMute}
          className="hidden sm:flex h-[36px] px-3 rounded-lg bg-[#181c24] hover:bg-[#262a33] text-slate-200 text-[12px] font-medium border border-[#273447] transition-all items-center gap-1.5 shadow-sm"
        >
          <span className="material-symbols-outlined text-[16px] text-slate-300">
            {state.proctoring.audioState === 'MUTED' ? 'mic_off' : 'mic'}
          </span>
          <span>{state.proctoring.audioState === 'MUTED' ? 'Muted' : 'Mute All'}</span>
        </button>

        <button
          type="button"
          onClick={onEmergencyLock}
          className="h-[36px] px-2.5 sm:px-3 rounded-lg bg-red-950/40 hover:bg-red-900/50 text-red-300 text-[12px] font-semibold border border-red-500/40 transition-all flex items-center gap-1.5 shadow-sm"
        >
          <span className="material-symbols-outlined text-[16px] text-red-400">lock</span>
          <span className="hidden xs:inline">Emergency Lock</span>
        </button>

        <div className="h-5 w-px bg-[#273447] mx-0.5 hidden sm:block"></div>

        <button
          type="button"
          onClick={cycleTheme}
          data-testid="theme-toggle-btn"
          className="h-[36px] px-2.5 rounded-lg bg-[#181c24] hover:bg-[#262a33] text-slate-200 text-[12px] font-medium border border-[#273447] flex items-center gap-1.5 transition-all"
          title={`Theme: ${theme} (resolved: ${resolvedTheme}) — Click to switch`}
          aria-label={`Switch theme, current mode ${theme}`}
        >
          <span className="material-symbols-outlined text-[17px]">
            {resolvedTheme === 'light' ? 'light_mode' : 'dark_mode'}
          </span>
          <span className="hidden lg:inline capitalize">{theme}</span>
        </button>

        <button
          type="button"
          onClick={onOpenNotifications}
          className="relative h-[36px] w-[36px] rounded-lg bg-[#181c24] hover:bg-[#262a33] text-slate-300 border border-[#273447] flex items-center justify-center transition-all"
          title="Notifications"
          aria-label="View notifications"
        >
          <span className="material-symbols-outlined text-[18px]">notifications</span>
          {state.proctoring.violationCount > 0 ? (
            <span className="absolute top-1 right-1 w-2.5 h-2.5 rounded-full bg-red-500 ring-2 ring-[#0a0e16] animate-pulse"></span>
          ) : (
            <span className="absolute top-1.5 right-1.5 w-2 h-2 rounded-full bg-amber-400 ring-2 ring-[#0a0e16]"></span>
          )}
        </button>

        {/* Proctor Avatar Profile */}
        <div className="flex items-center gap-2 pl-1">
          <div className="w-[36px] h-[36px] rounded-lg bg-gradient-to-tr from-cyan-600 to-[#4d8eff] flex items-center justify-center text-white font-bold text-[13px] shadow-sm select-none">
            AP
          </div>
          <div className="hidden xl:flex flex-col text-left">
            <span className="text-[12px] font-semibold text-slate-200 leading-tight">Arthur P.</span>
            <span className="text-[10px] text-slate-400 leading-none">Chief Proctor</span>
          </div>
        </div>
      </div>
    </header>
  );
};
