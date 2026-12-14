import React, { useState } from 'react';
import { PrimaryHeader } from './PrimaryHeader';
import { SecondaryStatusBar } from './SecondaryStatusBar';
import { PrimarySidebar, NavigationPath } from './PrimarySidebar';
import { MobileNavBar } from './MobileNavBar';

import { LiveProctoringPage } from '../../pages/LiveProctoringPage';
import { OverviewDashboardPage } from '../../pages/OverviewDashboardPage';
import { SessionManagerPage } from '../../pages/SessionManagerPage';
import { CandidateRoomPage } from '../../pages/CandidateRoomPage';
import { DevicePairingPage } from '../../pages/DevicePairingPage';
import { DeviceHealthPage } from '../../pages/DeviceHealthPage';
import { IncidentForensicsPage } from '../../pages/IncidentForensicsPage';
import { EvidenceEventsPage } from '../../pages/EvidenceEventsPage';
import { ReportsAnalyticsPage } from '../../pages/ReportsAnalyticsPage';
import { SettingsPage } from '../../pages/SettingsPage';
import { LoginPage } from '../../pages/LoginPage';
import { StrictSessionNotepadPanel } from './StrictSessionNotepadPanel';

import { EndSessionModal } from '../modals/EndSessionModal';
import { ProctorPreparationModal } from '../modals/ProctorPreparationModal';
import { ProctorWarningBanners } from '../notifications/ProctorWarningBanners';
import { useStrictSession } from '../../providers/StrictSessionContext';

export const ApplicationShell: React.FC = () => {
  const [currentPath, setCurrentPath] = useState<NavigationPath>('live-proctoring');
  const [isSidebarOpen, setIsSidebarOpen] = useState(false);
  const [isEndSessionModalOpen, setIsEndSessionModalOpen] = useState(false);
  const [isBroadcastModalOpen, setIsBroadcastModalOpen] = useState(false);
  const [broadcastMessage, setBroadcastMessage] = useState('');

  const { recordViolation } = useStrictSession();

  const handleSendBroadcast = (e: React.FormEvent) => {
    e.preventDefault();
    if (broadcastMessage.trim()) {
      alert(`Broadcast transmitted to all 48 examinees: "${broadcastMessage}"`);
      setBroadcastMessage('');
      setIsBroadcastModalOpen(false);
    }
  };

  const handleEmergencyLock = () => {
    recordViolation({
      category: 'PROCESS_BLACKLIST',
      severity: 'CRITICAL',
      description: 'Proctor initiated EMERGENCY LOCKDOWN across candidate terminals.',
    });
    alert('EMERGENCY LOCKDOWN ACTIVATED: Candidate inputs locked and flagged for review.');
  };

  const renderActivePage = () => {
    switch (currentPath) {
      case 'overview':
        return <OverviewDashboardPage onNavigate={setCurrentPath} />;
      case 'live-proctoring':
        return <LiveProctoringPage onRequestEndSession={() => setIsEndSessionModalOpen(true)} />;
      case 'notepad':
        return (
          <div className="w-full max-w-[1920px] mx-auto p-3 sm:p-5 pb-20 md:pb-6">
            <StrictSessionNotepadPanel />
          </div>
        );
      case 'session-manager':
        return <SessionManagerPage onNavigate={setCurrentPath} />;
      case 'candidate-room':
        return <CandidateRoomPage onNavigate={setCurrentPath} />;
      case 'device-pairing':
        return <DevicePairingPage onNavigate={setCurrentPath} />;
      case 'device-health':
        return <DeviceHealthPage onNavigate={setCurrentPath} />;
      case 'incident-forensics':
        return <IncidentForensicsPage onNavigate={setCurrentPath} />;
      case 'evidence-events':
        return <EvidenceEventsPage onNavigate={setCurrentPath} />;
      case 'reports-analytics':
        return <ReportsAnalyticsPage onNavigate={setCurrentPath} />;
      case 'settings':
        return <SettingsPage onNavigate={setCurrentPath} />;
      case 'login':
        return <LoginPage onLoginSuccess={(target) => setCurrentPath(target || 'live-proctoring')} />;
      default:
        return <LiveProctoringPage onRequestEndSession={() => setIsEndSessionModalOpen(true)} />;
    }
  };

  return (
    <div className="w-full h-full min-h-[100dvh] flex flex-col bg-[#0f131c] text-[#dfe2ee] font-sans overflow-hidden select-none">
      {/* LEVEL 1: PRIMARY TOP HEADER (Height 64px) */}
      <PrimaryHeader
        onToggleSidebar={() => setIsSidebarOpen(!isSidebarOpen)}
        isSidebarOpen={isSidebarOpen}
        onOpenNotifications={() => setCurrentPath('incident-forensics')}
        onOpenBroadcastModal={() => setIsBroadcastModalOpen(true)}
        onEmergencyLock={handleEmergencyLock}
      />

      {/* Main Layout Body (Starts below 64px header) */}
      <div className="flex-1 flex w-full pt-16 overflow-hidden relative">
        {/* SIDEBAR (Collapsible, Fixed w-64) */}
        {currentPath !== 'login' && (
          <PrimarySidebar
            currentPath={currentPath}
            onNavigate={(p) => {
              setCurrentPath(p);
              setIsSidebarOpen(false);
            }}
            isOpen={isSidebarOpen}
            onCloseMobile={() => setIsSidebarOpen(false)}
          />
        )}

        {/* MAIN STAGE (with pl-0 on mobile, md:pl-64 on desktop) */}
        <div
          className={`flex-1 flex flex-col h-[calc(100dvh-4rem)] overflow-y-auto transition-all ${
            currentPath !== 'login' ? 'md:pl-64' : 'pl-0'
          }`}
        >
          {/* LEVEL 2: SECONDARY STATUS BAR */}
          {currentPath !== 'login' && <SecondaryStatusBar />}

          {/* ACTIVE PAGE CONTENT */}
          <main className="flex-1 w-full bg-[#0B0F17] overflow-y-auto">
            {renderActivePage()}
          </main>
        </div>
      </div>

      {/* IPHONE SAFARI 5-SECTION BOTTOM NAVIGATION (Mobile only) */}
      {currentPath !== 'login' && (
        <MobileNavBar
          currentPath={currentPath}
          onNavigate={(p) => {
            setCurrentPath(p);
            setIsSidebarOpen(false);
          }}
        />
      )}

      {/* Modals & Banners */}
      <ProctorWarningBanners />
      <ProctorPreparationModal />

      <EndSessionModal
        isOpen={isEndSessionModalOpen}
        onClose={() => setIsEndSessionModalOpen(false)}
      />

      {/* Broadcast Modal */}
      {isBroadcastModalOpen && (
        <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4">
          <div className="bg-[#151D29] rounded-2xl border border-[#273447] p-5 w-full max-w-md shadow-2xl flex flex-col gap-4">
            <div className="flex items-center justify-between border-b border-[#273447] pb-3">
              <span className="font-heading font-bold text-[15px] text-white flex items-center gap-2">
                <span className="material-symbols-outlined text-[20px] text-cyan-400">campaign</span>
                Broadcast Message to Exam Cohort
              </span>
              <button
                type="button"
                onClick={() => setIsBroadcastModalOpen(false)}
                className="text-slate-400 hover:text-white"
              >
                <span className="material-symbols-outlined text-[18px]">close</span>
              </button>
            </div>

            <form onSubmit={handleSendBroadcast} className="flex flex-col gap-3">
              <textarea
                required
                rows={3}
                value={broadcastMessage}
                onChange={(e) => setBroadcastMessage(e.target.value)}
                placeholder="Type emergency alert or instructional announcement to all candidates..."
                className="w-full bg-[#0B0F14] border border-[#273447] rounded-lg p-3 text-[12px] text-white focus:border-cyan-400 focus:outline-none"
              ></textarea>

              <div className="flex items-center justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={() => setIsBroadcastModalOpen(false)}
                  className="px-3.5 py-1.5 rounded-lg bg-[#273447] text-slate-300 text-[12px] font-semibold hover:bg-slate-700"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  className="px-4 py-1.5 rounded-lg bg-cyan-400 text-[#0B0F14] text-[12px] font-bold hover:bg-cyan-300"
                >
                  Transmit Announcement
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
};
