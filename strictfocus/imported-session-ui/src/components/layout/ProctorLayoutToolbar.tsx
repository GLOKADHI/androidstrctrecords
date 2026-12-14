/**
 * StrictRecords — Proctor Layout Toolbar & Minimized Dock
 *
 * Provides global layout controls:
 * - Expand all
 * - Minimize all
 * - Restore default layout
 * - Interactive dock displaying compact badges for minimized modules with 1-click restore
 */

import React from 'react';
import {
  Maximize2,
  Minimize2,
  RotateCcw,
  Camera,
  Smartphone,
  Monitor,
  Activity,
  History,
  Info,
  Network,
  LayoutGrid,
} from 'lucide-react';
import { useProctorLayout, PanelId } from '../../providers/ProctorLayoutContext';

interface IDockItem {
  id: PanelId;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
  status?: string;
  isAlert?: boolean;
}

export const ProctorLayoutToolbar: React.FC = () => {
  const {
    layout,
    expandAll,
    minimizeAll,
    restoreDefaultLayout,
    expandPanel,
    telemetry,
    setIsPreparationModalOpen,
  } = useProctorLayout();

  const dockDefinitions: IDockItem[] = [
    {
      id: 'pcCamera',
      label: 'PC Camera',
      icon: Camera,
      status: telemetry.pcCameraStatus,
      isAlert: telemetry.pcCameraStatus === 'Stalled' || telemetry.pcCameraStatus === 'Disconnected',
    },
    {
      id: 'iosCamera',
      label: 'iOS Front Cam',
      icon: Smartphone,
      status: telemetry.iosCameraStatus,
      isAlert: telemetry.iosCameraStatus === 'Stalled' || telemetry.iosCameraStatus === 'Disconnected',
    },
    {
      id: 'iosScreen',
      label: 'iOS Screen Share',
      icon: Monitor,
      status: telemetry.iosScreenStatus,
    },
    {
      id: 'diagnostics',
      label: 'Diagnostics',
      icon: Activity,
    },
    {
      id: 'warningHistory',
      label: `Warnings (${telemetry.warningCount})`,
      icon: History,
      isAlert: telemetry.warningCount > 0,
    },
    {
      id: 'sessionInfo',
      label: 'Session Info',
      icon: Info,
    },
    {
      id: 'connectionDetails',
      label: 'Connection',
      icon: Network,
    },
  ];

  const minimizedItems = dockDefinitions.filter(item => layout.panels[item.id] === 'minimized');

  return (
    <div className="bg-[#0B0F17] border-b border-[#1E293B] px-3 py-1.5 flex flex-wrap items-center justify-between gap-2 text-xs select-none">
      {/* Left: Global Layout Actions */}
      <div className="flex items-center gap-1.5">
        <span className="text-slate-400 font-medium mr-1 flex items-center gap-1 text-[11px]">
          <LayoutGrid className="w-3.5 h-3.5 text-purple-400" />
          <span>Layout:</span>
        </span>
        <button
          type="button"
          onClick={expandAll}
          className="px-2 py-0.5 rounded bg-[#161F2E] hover:bg-[#1E293B] text-slate-200 border border-slate-700/60 flex items-center gap-1 text-[11px] transition-colors"
          title="Expand all proctoring panels"
        >
          <Maximize2 className="w-3 h-3 text-blue-400" />
          <span>Expand all</span>
        </button>
        <button
          type="button"
          onClick={minimizeAll}
          className="px-2 py-0.5 rounded bg-[#161F2E] hover:bg-[#1E293B] text-slate-200 border border-slate-700/60 flex items-center gap-1 text-[11px] transition-colors"
          title="Minimize all modules to bottom dock"
        >
          <Minimize2 className="w-3 h-3 text-amber-400" />
          <span>Minimize all</span>
        </button>
        <button
          type="button"
          onClick={restoreDefaultLayout}
          className="px-2 py-0.5 rounded bg-[#161F2E] hover:bg-[#1E293B] text-slate-200 border border-slate-700/60 flex items-center gap-1 text-[11px] transition-colors"
          title="Restore default clean layout"
        >
          <RotateCcw className="w-3 h-3 text-green-400" />
          <span>Restore default</span>
        </button>

        <button
          type="button"
          onClick={() => setIsPreparationModalOpen(true)}
          className="ml-2 px-2.5 py-0.5 rounded bg-purple-900/40 hover:bg-purple-800/50 text-purple-200 border border-purple-600/60 flex items-center gap-1 text-[11px] font-semibold transition-colors"
          title="Open PC Camera Setup and iOS QR Pairing"
        >
          <Camera className="w-3 h-3 text-purple-300" />
          <span>Prepare PC &amp; Pair iOS</span>
        </button>
      </div>

      {/* Right: Minimized Panels Dock Bar */}
      <div className="flex items-center gap-1.5 flex-wrap min-w-0">
        {minimizedItems.length > 0 && (
          <span className="text-[10px] text-slate-500 font-mono uppercase tracking-wider mr-1">
            Minimized:
          </span>
        )}
        {minimizedItems.map(item => {
          const Icon = item.icon;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => expandPanel(item.id)}
              className={`px-2 py-0.5 rounded-full border text-[11px] flex items-center gap-1.5 transition-colors ${
                item.isAlert
                  ? 'bg-amber-950/40 border-amber-600/60 text-amber-300 hover:bg-amber-900/60'
                  : 'bg-[#111722] border-slate-700/80 text-slate-300 hover:bg-[#1A2333] hover:border-slate-500'
              }`}
              title={`Click to restore ${item.label}`}
            >
              <Icon className="w-3 h-3 text-slate-400" />
              <span className="font-medium">{item.label}</span>
              {item.status && (
                <span
                  className={`text-[9px] px-1 py-0.2 rounded font-semibold ${
                    item.status === 'Receiving'
                      ? 'bg-green-950 text-green-400'
                      : item.status === 'Stalled'
                      ? 'bg-amber-950 text-amber-300'
                      : 'bg-slate-800 text-slate-400'
                  }`}
                >
                  {item.status}
                </span>
              )}
            </button>
          );
        })}
      </div>
    </div>
  );
};
