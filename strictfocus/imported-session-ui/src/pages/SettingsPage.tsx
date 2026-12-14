import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';
import { useStrictSession } from '../providers/StrictSessionContext';
import { ThemeMode, useTheme } from '../tokens/theme';

interface SettingsPageProps {
  onNavigate: (path: NavigationPath) => void;
}

export const SettingsPage: React.FC<SettingsPageProps> = ({ onNavigate }) => {
  const { state, addAllowedDomain, removeAllowedDomain } = useStrictSession();
  const { theme, resolvedTheme, setTheme } = useTheme();

  const [gazeTolerance, setGazeTolerance] = useState(15);
  const [absenceThreshold, setAbsenceThreshold] = useState(5);
  const [audioThresholdDb, setAudioThresholdDb] = useState(35);
  const [newDomain, setNewDomain] = useState('');
  const [stunServer, setStunServer] = useState('stun:stun.strictrecords.local:3478');
  const [savedSuccess, setSavedSuccess] = useState(false);

  const handleAddDomain = (e: React.FormEvent) => {
    e.preventDefault();
    if (newDomain.trim()) {
      addAllowedDomain(newDomain.trim().toLowerCase());
      setNewDomain('');
    }
  };

  const handleSave = () => {
    setSavedSuccess(true);
    setTimeout(() => setSavedSuccess(false), 2500);
  };

  return (
    <div className="w-full flex flex-col gap-5 p-3 sm:p-6 max-w-[1920px] mx-auto pb-20 md:pb-6">
      {/* Top Banner */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-[#151D29] p-4 sm:p-5 rounded-xl border border-[#273447] shadow-lg">
        <div>
          <h1 className="font-heading text-[18px] sm:text-[22px] font-bold text-white tracking-tight">
            System Configuration & AI Model Parameters
          </h1>
          <p className="text-[12px] sm:text-[13px] text-slate-400 mt-1">
            Tune biometric inference sensitivity, manage candidate browser whitelists, and configure institutional WebRTC relays.
          </p>
        </div>
        <div className="flex items-center gap-2">
          {savedSuccess && (
            <span className="font-mono text-[11px] text-emerald-400 font-bold bg-emerald-500/10 px-3 py-1.5 rounded border border-emerald-500/30">
              Settings Saved Successfully
            </span>
          )}
          <button
            type="button"
            onClick={handleSave}
            className="px-4 py-2 rounded-lg bg-[#22C55E] text-[#0B0F14] font-heading text-[12px] sm:text-[13px] font-bold hover:bg-[#22C55E]/90 transition-all flex items-center gap-2 shadow-sm"
          >
            <span className="material-symbols-outlined text-[18px]">save</span>
            <span>Save Configuration</span>
          </button>
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        {/* Section 1: AI Inference Sensitivity */}
        <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-4">
          <div className="flex items-center gap-2 border-b border-[#273447] pb-3">
            <span className="material-symbols-outlined text-[20px] text-cyan-400">tune</span>
            <h2 className="font-heading font-bold text-[15px] text-white">
              AI Vision & Acoustic Thresholds
            </h2>
          </div>

          <div className="flex flex-col gap-4">
            <div>
              <div className="flex justify-between font-mono text-[12px] mb-1.5">
                <span className="text-slate-300">Gaze Angle Deviation Tolerance</span>
                <span className="text-cyan-400 font-bold">±{gazeTolerance}°</span>
              </div>
              <input
                type="range"
                min="5"
                max="35"
                value={gazeTolerance}
                onChange={(e) => setGazeTolerance(Number(e.target.value))}
                className="w-full accent-cyan-400 cursor-pointer"
              />
              <span className="text-[11px] text-slate-400 mt-1 block">
                Permits normal eye shifts between screen corners without triggering a false alert.
              </span>
            </div>

            <div>
              <div className="flex justify-between font-mono text-[12px] mb-1.5">
                <span className="text-slate-300">Absence From Frame Trigger</span>
                <span className="text-cyan-400 font-bold">{absenceThreshold} Seconds</span>
              </div>
              <input
                type="range"
                min="2"
                max="15"
                value={absenceThreshold}
                onChange={(e) => setAbsenceThreshold(Number(e.target.value))}
                className="w-full accent-cyan-400 cursor-pointer"
              />
              <span className="text-[11px] text-slate-400 mt-1 block">
                Continuous face loss duration before a formal violation is flagged.
              </span>
            </div>

            <div>
              <div className="flex justify-between font-mono text-[12px] mb-1.5">
                <span className="text-slate-300">Room Audio Noise Trigger</span>
                <span className="text-cyan-400 font-bold">{audioThresholdDb} dB</span>
              </div>
              <input
                type="range"
                min="25"
                max="60"
                value={audioThresholdDb}
                onChange={(e) => setAudioThresholdDb(Number(e.target.value))}
                className="w-full accent-cyan-400 cursor-pointer"
              />
              <span className="text-[11px] text-slate-400 mt-1 block">
                Threshold above baseline room noise for triggering acoustic anomaly audit.
              </span>
            </div>
          </div>
        </div>

        {/* Section 2: Candidate Restricted Browser URL Allowlist */}
        <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-4">
          <div className="flex items-center gap-2 border-b border-[#273447] pb-3">
            <span className="material-symbols-outlined text-[20px] text-[#adc6ff]">language</span>
            <h2 className="font-heading font-bold text-[15px] text-white">
              Candidate Restricted Browser URL Whitelist
            </h2>
          </div>

          <form onSubmit={handleAddDomain} className="flex gap-2">
            <input
              type="text"
              value={newDomain}
              onChange={(e) => setNewDomain(e.target.value)}
              placeholder="e.g. docs.python.org"
              className="flex-1 bg-[#0B0F14] border border-[#273447] rounded-lg px-3 py-1.5 text-[12px] text-white font-mono focus:border-cyan-400 focus:outline-none"
            />
            <button
              type="submit"
              className="px-3.5 py-1.5 bg-[#4d8eff] text-white font-semibold rounded-lg text-[12px] hover:bg-[#4d8eff]/90 transition-all flex items-center gap-1"
            >
              <span className="material-symbols-outlined text-[16px]">add</span>
              <span>Add</span>
            </button>
          </form>

          <div className="flex flex-wrap gap-2 max-h-40 overflow-y-auto pt-1">
            {state.browserRestrictions.allowedDomains.map((dom) => (
              <span
                key={dom}
                className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded bg-[#0B0F14] border border-[#273447] font-mono text-[11px] text-slate-200"
              >
                <span>{dom}</span>
                <button
                  type="button"
                  onClick={() => removeAllowedDomain(dom)}
                  className="text-slate-400 hover:text-red-400 transition-colors"
                >
                  <span className="material-symbols-outlined text-[14px]">close</span>
                </button>
              </span>
            ))}
          </div>

          <div className="mt-auto pt-3 border-t border-[#273447]">
            <span className="font-mono text-[11px] text-slate-400 uppercase block font-semibold mb-1">
              STUN / TURN WebRTC Relay
            </span>
            <input
              type="text"
              value={stunServer}
              onChange={(e) => setStunServer(e.target.value)}
              className="w-full bg-[#0B0F14] border border-[#273447] rounded-lg px-3 py-1.5 text-[12px] text-white font-mono focus:border-cyan-400 focus:outline-none"
            />
          </div>
        </div>

        {/* Section 3: Appearance & WCAG Contrast Theme */}
        <div className="bg-[#151D29] rounded-xl border border-[#273447] p-5 shadow-lg flex flex-col gap-3 lg:col-span-2">
          <div className="flex items-center justify-between gap-2 border-b border-[#273447] pb-3">
            <div className="flex items-center gap-2">
              <span className="material-symbols-outlined text-[20px] text-[#22C55E]">contrast</span>
              <h2 className="font-heading font-bold text-[15px] text-white">
                Appearance &amp; Accessibility Theme
              </h2>
            </div>
            <span className="font-mono text-[11px] text-slate-400 uppercase">
              Active: {resolvedTheme}
            </span>
          </div>
          <p className="text-[12px] text-slate-400">
            Choose Daylight Cream (Light), Obsidian Sentinel (Dark), or follow your operating system preference.
          </p>
          <div className="flex flex-wrap gap-2" role="radiogroup" aria-label="Color theme mode">
            {(['system', 'light', 'dark'] as ThemeMode[]).map((opt) => {
              const selected = theme === opt;
              return (
                <button
                  key={opt}
                  type="button"
                  role="radio"
                  aria-checked={selected}
                  onClick={() => setTheme(opt)}
                  className={`px-4 py-2 rounded-lg text-[12px] font-semibold border transition-all capitalize ${
                    selected
                      ? 'bg-[#22C55E] text-[#0B0F14] border-[#22C55E]'
                      : 'bg-[#0B0F14] text-slate-200 border-[#273447] hover:border-cyan-400'
                  }`}
                >
                  {opt}
                </button>
              );
            })}
          </div>
        </div>
      </div>
    </div>
  );
};
