import React from 'react';

export type NavigationPath =
  | 'overview'
  | 'live-proctoring'
  | 'notepad'
  | 'session-manager'
  | 'candidate-room'
  | 'device-pairing'
  | 'device-health'
  | 'incident-forensics'
  | 'evidence-events'
  | 'reports-analytics'
  | 'settings'
  | 'login';

interface PrimarySidebarProps {
  currentPath: NavigationPath;
  onNavigate: (path: NavigationPath) => void;
  isOpen: boolean;
  onCloseMobile?: () => void;
}

export const PrimarySidebar: React.FC<PrimarySidebarProps> = ({
  currentPath,
  onNavigate,
  isOpen,
  onCloseMobile,
}) => {
  const navSections = [
    {
      title: 'WORKSPACE',
      items: [
        { id: 'overview', label: 'Overview', icon: 'dashboard' },
        { id: 'live-proctoring', label: 'Live Console', icon: 'grid_view', badge: '48', badgeType: 'secondary' },
        { id: 'notepad', label: 'Strict Session Notepad', icon: 'edit_note' },
        { id: 'session-manager', label: 'Session Manager', icon: 'calendar_month' },
        { id: 'candidate-room', label: 'Candidate Room', icon: 'badge' },
      ],
    },
    {
      title: 'DEVICES',
      items: [
        { id: 'device-pairing', label: 'Device Pairing', icon: 'devices_other' },
        { id: 'device-health', label: 'Device Health', icon: 'vital_signs' },
      ],
    },
    {
      title: 'INVESTIGATION',
      items: [
        { id: 'incident-forensics', label: 'Incident Forensics', icon: 'history_edu', badge: '12', badgeType: 'error' },
        { id: 'evidence-events', label: 'Evidence & Events', icon: 'folder_supervised' },
      ],
    },
    {
      title: 'ANALYTICS',
      items: [
        { id: 'reports-analytics', label: 'Reports & Analytics', icon: 'analytics' },
      ],
    },
    {
      title: 'CONFIGURATION',
      items: [
        { id: 'settings', label: 'Settings', icon: 'settings' },
      ],
    },
  ];

  const handleItemClick = (path: NavigationPath) => {
    onNavigate(path);
    if (onCloseMobile) {
      onCloseMobile();
    }
  };

  return (
    <>
      {/* Mobile Backdrop */}
      {isOpen && (
        <div
          className="fixed inset-0 z-30 bg-black/60 backdrop-blur-sm md:hidden"
          onClick={onCloseMobile}
        />
      )}

      <aside
        className={`fixed left-0 top-16 h-[calc(100dvh-4rem)] w-64 bg-[#0a0e16] z-40 flex flex-col justify-between p-3 sm:p-4 border-r border-[#273447]/60 transition-transform duration-200 ease-in-out ${
          isOpen ? 'translate-x-0' : '-translate-x-full md:translate-x-0'
        }`}
      >
        <div className="flex flex-col gap-3 overflow-y-auto no-scrollbar">
          {/* Top Live Operational Units Banner */}
          <div className="px-3 py-1.5 flex items-center justify-between rounded bg-[#181c24]/70 border border-[#273447]/50">
            <span className="font-mono text-[10px] text-slate-400 uppercase tracking-wider font-bold">
              Operational Units
            </span>
            <span className="font-mono text-[11px] text-[#4edea3] font-bold">48 / 48 LIVE</span>
          </div>

          {/* Navigation Groups */}
          <nav className="flex flex-col gap-3">
            {navSections.map((sec) => (
              <div key={sec.title} className="flex flex-col gap-1">
                <span className="px-3 text-[10px] font-mono font-bold text-slate-500 uppercase tracking-wider">
                  {sec.title}
                </span>

                {sec.items.map((item) => {
                  const isActive = currentPath === item.id;
                  return (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => handleItemClick(item.id as NavigationPath)}
                      className={`w-full flex items-center justify-between px-3 py-2 rounded text-[13px] font-medium transition-all text-left ${
                        isActive
                          ? 'bg-[#4d8eff]/15 text-[#adc6ff] border border-[#4d8eff]/30 shadow-sm font-semibold'
                          : 'text-[#c2c6d6] hover:bg-[#262a33] hover:text-white border border-transparent'
                      }`}
                    >
                      <div className="flex items-center gap-2.5 truncate">
                        <span
                          className={`material-symbols-outlined text-[18px] ${
                            isActive ? 'text-[#adc6ff]' : 'text-slate-400'
                          }`}
                        >
                          {item.icon}
                        </span>
                        <span className="truncate">{item.label}</span>
                      </div>

                      {item.badge && (
                        <span
                          className={`px-1.5 py-0.2 rounded font-mono text-[10px] font-bold ${
                            item.badgeType === 'error'
                              ? 'bg-red-950/80 text-red-300 border border-red-500/30'
                              : 'bg-[#1c2028] text-[#4edea3] border border-[#273447]'
                          }`}
                        >
                          {item.badge}
                        </span>
                      )}
                    </button>
                  );
                })}
              </div>
            ))}
          </nav>
        </div>

        {/* Bottom Hardware & GPU Telemetry Card */}
        <div className="flex flex-col gap-2 bg-[#181c24]/90 p-3 rounded-lg border border-[#273447]/60 mt-2">
          <div className="flex items-center justify-between">
            <span className="font-mono text-[10px] text-slate-400 uppercase font-semibold">
              GPU Inference Load
            </span>
            <span className="font-mono text-[11px] text-[#4edea3] font-semibold">41.8%</span>
          </div>

          <div className="w-full bg-[#31353e] h-1.5 rounded overflow-hidden">
            <div className="bg-[#4edea3] h-full w-[42%] transition-all"></div>
          </div>

          <div className="flex items-center justify-between font-mono text-[10px] text-[#c2c6d6] pt-1">
            <span>Inference Latency</span>
            <span className="text-[#adc6ff] font-bold">18ms avg</span>
          </div>
        </div>
      </aside>
    </>
  );
};
