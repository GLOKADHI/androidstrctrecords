import React, { useState } from 'react';
import { NavigationPath } from '../components/stitch/PrimarySidebar';

interface LoginPageProps {
  onLoginSuccess: (path?: NavigationPath) => void;
}

export const LoginPage: React.FC<LoginPageProps> = ({ onLoginSuccess }) => {
  const [role, setRole] = useState<'PROCTOR' | 'CANDIDATE'>('PROCTOR');
  const [username, setUsername] = useState('arthur.pendelton@institution.edu');
  const [password, setPassword] = useState('••••••••••••');
  const [isAuthenticating, setIsAuthenticating] = useState(false);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setIsAuthenticating(true);
    setTimeout(() => {
      setIsAuthenticating(false);
      onLoginSuccess(role === 'PROCTOR' ? 'live-proctoring' : 'candidate-room');
    }, 800);
  };

  return (
    <div className="w-full min-h-[calc(100dvh-4rem)] flex items-center justify-center p-4 bg-[#0f131c]">
      <div className="w-full max-w-md bg-[#151D29] rounded-2xl border border-[#273447] p-6 sm:p-8 shadow-2xl flex flex-col gap-5">
        {/* Logo and Title */}
        <div className="flex flex-col items-center text-center gap-2">
          <div className="w-12 h-12 rounded-xl bg-gradient-to-br from-[#adc6ff]/20 to-[#4d8eff]/30 border border-[#adc6ff]/40 flex items-center justify-center text-[#adc6ff] shadow-lg shadow-[#4d8eff]/20">
            <span className="material-symbols-outlined text-[28px]">shield</span>
          </div>
          <h1 className="font-heading text-[22px] font-bold text-white tracking-tight mt-1">
            StrictRecords Sentinel
          </h1>
          <p className="text-[12px] text-slate-400 max-w-xs">
            Institutional Exam Integrity & AI-Assisted Dual-Camera Surveillance Portal
          </p>
        </div>

        {/* Role Toggle */}
        <div className="grid grid-cols-2 gap-1.5 p-1 bg-[#0B0F14] rounded-xl border border-[#273447]">
          <button
            type="button"
            onClick={() => setRole('PROCTOR')}
            className={`py-2 rounded-lg font-heading text-[12px] font-bold transition-all ${
              role === 'PROCTOR'
                ? 'bg-[#22D3EE] text-[#0B0F14] shadow-sm'
                : 'text-slate-400 hover:text-white'
            }`}
          >
            Chief Proctor Portal
          </button>
          <button
            type="button"
            onClick={() => setRole('CANDIDATE')}
            className={`py-2 rounded-lg font-heading text-[12px] font-bold transition-all ${
              role === 'CANDIDATE'
                ? 'bg-[#4d8eff] text-white shadow-sm'
                : 'text-slate-400 hover:text-white'
            }`}
          >
            Candidate Room
          </button>
        </div>

        {/* Login Form */}
        <form onSubmit={handleSubmit} className="flex flex-col gap-4">
          <div>
            <label className="font-mono text-[11px] text-slate-400 uppercase font-semibold block mb-1.5">
              Institutional ID / Email
            </label>
            <input
              type="text"
              required
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              className="w-full bg-[#0B0F14] border border-[#273447] rounded-lg px-3.5 py-2 text-[13px] text-white font-mono focus:border-cyan-400 focus:outline-none transition-colors"
            />
          </div>

          <div>
            <label className="font-mono text-[11px] text-slate-400 uppercase font-semibold block mb-1.5">
              Security Credentials / Passkey
            </label>
            <input
              type="password"
              required
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              className="w-full bg-[#0B0F14] border border-[#273447] rounded-lg px-3.5 py-2 text-[13px] text-white font-mono focus:border-cyan-400 focus:outline-none transition-colors"
            />
          </div>

          <div className="flex items-center justify-between text-[11px] text-slate-400">
            <label className="flex items-center gap-1.5 cursor-pointer">
              <input type="checkbox" defaultChecked className="rounded text-cyan-500" />
              <span>Biometric Fast-Login</span>
            </label>
            <span className="text-[#adc6ff] hover:underline cursor-pointer">SSO Help</span>
          </div>

          <button
            type="submit"
            disabled={isAuthenticating}
            className="w-full py-2.5 px-4 rounded-lg bg-[#4d8eff] text-white font-heading text-[13px] font-bold hover:bg-[#4d8eff]/90 transition-all flex items-center justify-center gap-2 shadow-lg mt-2"
          >
            {isAuthenticating ? (
              <span className="font-mono text-[12px] flex items-center gap-2">
                <span className="w-3 h-3 border-2 border-white border-t-transparent rounded-full animate-spin"></span>
                Authenticating Biometrics...
              </span>
            ) : (
              <>
                <span className="material-symbols-outlined text-[18px]">login</span>
                <span>Enter Secure Exam Console</span>
              </>
            )}
          </button>
        </form>

        <div className="pt-2 border-t border-[#273447]/60 text-center">
          <span className="font-mono text-[10px] text-slate-500">
            Guard Engine v4.2 · FIPS 140-3 Encryption Enforced
          </span>
        </div>
      </div>
    </div>
  );
};
