import React from 'react';
import { NavigationPath } from './PrimarySidebar';
import { useStrictSession } from '../../providers/StrictSessionContext';

interface MobileNavBarProps {
  currentPath: NavigationPath;
  onNavigate: (path: NavigationPath) => void;
}

export const MobileNavBar: React.FC<MobileNavBarProps> = ({ currentPath, onNavigate }) => {
  const { state } = useStrictSession();
  const alertCount = state.proctoring.violationCount;

  const tabs: { id: NavigationPath; label: string; icon: string; badge?: number }[] = [
    { id: 'overview', label: 'Home', icon: 'dashboard' },
    { id: 'session-manager', label: 'Session', icon: 'calendar_month' },
    { id: 'live-proctoring', label: 'Camera', icon: 'videocam' },
    { id: 'incident-forensics', label: 'Alerts', icon: 'notifications', badge: alertCount },
    { id: 'settings', label: 'Settings', icon: 'settings' },
  ];

  return (
    <nav
      aria-label="Mobile Navigation"
      className="md:hidden fixed bottom-0 left-0 right-0 z-40 bg-[#0a0e16]/95 backdrop-blur-xl border-t border-[#273447] safe-bottom flex items-center justify-around px-2 shadow-[0_-4px_16px_rgba(0,0,0,0.5)]"
      style={{ paddingBottom: 'max(0.5rem, env(safe-area-inset-bottom))' }}
    >
      {tabs.map((tab) => {
        const isActive =
          currentPath === tab.id ||
          (tab.id === 'live-proctoring' && currentPath === 'candidate-room') ||
          (tab.id === 'incident-forensics' && currentPath === 'evidence-events');

        return (
          <button
            key={tab.id}
            type="button"
            onClick={() => onNavigate(tab.id)}
            className={`min-h-[48px] min-w-[56px] py-1.5 px-2 flex flex-col items-center justify-center gap-0.5 relative transition-colors ${
              isActive ? 'text-[#adc6ff]' : 'text-slate-400 hover:text-slate-200'
            }`}
          >
            <div className="relative flex items-center justify-center">
              <span className="material-symbols-outlined text-[22px]">{tab.icon}</span>
              {tab.badge && tab.badge > 0 ? (
                <span className="absolute -top-1 -right-2 min-w-[16px] h-4 px-1 rounded-full bg-red-500 text-white text-[9px] font-bold font-mono flex items-center justify-center ring-1 ring-[#0a0e16]">
                  {tab.badge}
                </span>
              ) : null}
            </div>

            <span
              className={`text-[10px] leading-tight font-medium ${
                isActive ? 'font-semibold text-white' : 'text-slate-400'
              }`}
            >
              {tab.label}
            </span>

            {isActive && (
              <span className="absolute bottom-0 w-8 h-0.5 rounded-full bg-[#4d8eff]" />
            )}
          </button>
        );
      })}
    </nav>
  );
};
