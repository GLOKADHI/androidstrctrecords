import { useState, type ReactNode } from "react";
import type { User } from "firebase/auth";
import { AlertTriangle, CheckCircle2, Cloud, LockKeyhole, LogOut, Monitor, Shield, ShieldCheck } from "lucide-react";
import { firebaseConfigured, friendlyFirebaseError } from "../firebase";
import "./auth.css";

function Brand() {
  return (
    <div className="sr-auth-brand">
      <span className="sr-auth-logo"><ShieldCheck aria-hidden="true" /></span>
      <span>Strict<b>Records</b></span>
    </div>
  );
}

export function BootScreen({ label }: { label: string }) {
  return (
    <main className="sr-boot" aria-live="polite" aria-busy="true">
      <div className="sr-boot-card">
        <span className="sr-spinner" aria-hidden="true" />
        <span>{label}</span>
      </div>
    </main>
  );
}

export function AuthScreen({
  error,
  busy,
  success,
  onEmail,
  onGoogle,
  onReset,
}: {
  error: string;
  busy: boolean;
  success: string;
  onEmail: (email: string, password: string) => void;
  onGoogle: () => void;
  onReset: (email: string) => void;
}) {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  return (
    <main className="sr-auth-shell">
      <section className="sr-auth-story">
        <Brand />
        <div>
          <p className="sr-auth-eyebrow">ADMIN &amp; PARENT CONTROL</p>
          <h1 className="sr-auth-headline">Every routine.<br /><span>One clear view.</span></h1>
          <p className="sr-auth-copy">
            A secure workspace for evidence, schedules, rewards and connected devices — built around the StrictRecords forest-green identity.
          </p>
          <ul className="sr-auth-trust">
            <li><CheckCircle2 aria-hidden="true" /> Evidence integrity</li>
            <li><Monitor aria-hidden="true" /> Device oversight</li>
            <li><Shield aria-hidden="true" /> Auditable controls</li>
          </ul>
        </div>
        <p className="sr-auth-foot">STRICTRECORDS FOREST CONTROL CENTRE</p>
      </section>
      <section className="sr-auth-side">
        <div className="sr-auth-card">
          <p className="sr-auth-eyebrow">SECURE SIGN IN</p>
          <h2>Welcome back</h2>
          <p className="sr-auth-sub">Use an authorized administrator or parent account.</p>
          {!firebaseConfigured && (
            <div className="sr-auth-alert sr-auth-warning" role="alert">
              <Cloud aria-hidden="true" />
              <span>Firebase web configuration is missing. Add the variables listed in <code>admin/.env.example</code>.</span>
            </div>
          )}
          <button type="button" className="sr-auth-google" disabled={!firebaseConfigured || busy} onClick={onGoogle}>
            <b aria-hidden="true">G</b> {busy ? "Connecting…" : "Continue with Google"}
          </button>
          <div className="sr-auth-divider"><span />or use email<span /></div>
          <form onSubmit={(e) => { e.preventDefault(); onEmail(email, password); }}>
            <label>
              Email address
              <input
                type="email"
                autoComplete="username"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="admin@example.com"
                required
              />
            </label>
            <label>
              Password
              <input
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="Your password"
                required
              />
            </label>
            <button type="submit" className="sr-auth-primary" disabled={!firebaseConfigured || busy || !email || !password}>
              {busy ? "Signing in…" : "Sign in securely"}
            </button>
          </form>
          <button
            type="button"
            className="sr-auth-link"
            disabled={!firebaseConfigured || busy || !email.trim()}
            onClick={() => onReset(email)}
          >
            Forgot password? Send reset email
          </button>
          {success && <div className="sr-auth-alert sr-auth-success" role="status">{success}</div>}
          {error && <div className="sr-auth-alert sr-auth-danger" role="alert">{error}</div>}
          <p className="sr-auth-note">
            <LockKeyhole aria-hidden="true" />
            <span>Firebase confirms identity; StrictRecords server authorization grants management access.</span>
          </p>
        </div>
      </section>
    </main>
  );
}

export function GateScreen({
  kicker,
  title,
  children,
  actions,
}: {
  kicker: string;
  title: string;
  children?: ReactNode;
  actions?: ReactNode;
}) {
  return (
    <main className="sr-auth-gate">
      <div className="sr-auth-gate-card">
        <Brand />
        <p className="sr-auth-eyebrow">{kicker}</p>
        <h1>{title}</h1>
        <div className="sr-auth-gate-body">{children}</div>
        {actions && <div className="sr-auth-actions">{actions}</div>}
      </div>
    </main>
  );
}

export function ParentAccessNotConfigured({
  email,
  message,
  onLogout,
}: {
  email?: string;
  message?: string;
  onLogout: () => void;
}) {
  return (
    <GateScreen
      kicker="Identity verified · Server setup required"
      title="Parent access is not configured yet"
      actions={
        <button type="button" className="sr-auth-secondary" onClick={onLogout}>
          <LogOut aria-hidden="true" /> Sign out
        </button>
      }
    >
      <p>
        {email ? <>Signed in as <b>{email}</b>. </> : null}
        Your email is verified, but the secure Firebase Admin service must be configured before requests can be created or approved.
      </p>
      <div className="sr-auth-alert sr-auth-warning" role="alert">
        <AlertTriangle aria-hidden="true" />
        <span>{message || "Server-side Firebase Admin credentials are not configured in Vercel."}</span>
      </div>
      <p style={{ marginTop: 12 }}>
        After the server is configured, ordinary verified accounts can request or approve parent access here. No admin role is granted by signing in alone.
      </p>
    </GateScreen>
  );
}

export function VerifyEmailScreen({
  user,
  onResend,
  onCheck,
  onLogout,
}: {
  user: User;
  onResend: () => Promise<void>;
  onCheck: () => Promise<void>;
  onLogout: () => void;
}) {
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const [error, setError] = useState("");
  const run = async (action: () => Promise<void>, okText: string) => {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await action();
      setNotice(okText);
    } catch (e) {
      setError(friendlyFirebaseError(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <GateScreen
      kicker="EMAIL VERIFICATION REQUIRED"
      title="Verify your email before parent access"
      actions={
        <>
          <button
            type="button"
            className="sr-auth-primary"
            disabled={busy}
            onClick={() => void run(onResend, "Verification email sent. Check your inbox and spam folder.")}
          >
            {busy ? "Please wait…" : "Resend verification email"}
          </button>
          <button
            type="button"
            className="sr-auth-secondary"
            disabled={busy}
            onClick={() => void run(onCheck, "Email verified. Loading your account permissions…")}
          >
            I have verified — check again
          </button>
          <button type="button" className="sr-auth-link" disabled={busy} onClick={onLogout}>
            Sign out
          </button>
        </>
      }
    >
      <p>
        We signed you in as <b>{user.email}</b>. StrictRecords requires a verified email before you can request parent access, approve a request or view a linked account.
      </p>
      <div className="sr-auth-alert sr-auth-warning">
        <Cloud aria-hidden="true" />
        <span>Open the verification link sent by Firebase, then return here and select “I have verified — check again”.</span>
      </div>
      {notice && <div className="sr-auth-alert sr-auth-success" role="status">{notice}</div>}
      {error && <div className="sr-auth-alert sr-auth-danger" role="alert">{error}</div>}
    </GateScreen>
  );
}
