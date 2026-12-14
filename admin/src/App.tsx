import { useEffect, useState } from "react";
import { onAuthStateChanged, signOut, type User } from "firebase/auth";
import {
  Bell, CalendarDays, ClipboardCheck, Coins, FileCheck2, FileClock, Gauge, HeartPulse,
  LayoutDashboard, LogOut, MapPin, Monitor, Package, Search,
  Settings, Sparkles, Users, Youtube, type LucideIcon,
} from "lucide-react";
import { ApiError, apiConfigured, verifyAdminSession, type AdminSession } from "./api";
import {
  auth,
  completeGoogleRedirect,
  friendlyFirebaseError,
  sendAdminPasswordReset,
  sendVerificationEmail,
  refreshVerifiedUser,
  signInWithEmail,
  signInWithGoogle,
  withTimeout,
} from "./firebase";
import ParentAccessCenter from "./ParentAccessCenter";
import { AuthScreen, BootScreen, VerifyEmailScreen, GateScreen, ParentAccessNotConfigured } from "./forest/AuthScreens";
import { ForestShell, PageHeader, EmptyState } from "./forest/Shell";
import LinkedStudentDashboard from "./LinkedStudentDashboard";

type Section = {
  id: string;
  label: string;
  group: string;
  icon: LucideIcon;
  endpoint: string;
  description: string;
};

const sections: Section[] = [
  { id: "overview", label: "Overview", group: "Workspace", icon: LayoutDashboard, endpoint: "/api/admin/overview", description: "Live activity, evidence flow and connected-device health." },
  { id: "proofs", label: "Proof management", group: "Workspace", icon: FileCheck2, endpoint: "/api/admin/proofs", description: "Review original evidence, AI decisions and points-ledger linkage." },
  { id: "assistant", label: "AI assistant", group: "Workspace", icon: Sparkles, endpoint: "/api/admin/assistant", description: "Gemma conversations, model health and tool execution history." },
  { id: "points", label: "Points & rewards", group: "Management", icon: Coins, endpoint: "/api/admin/points", description: "Inspect the authoritative points ledger and adjustments." },
  { id: "marketplace", label: "Marketplace", group: "Management", icon: Package, endpoint: "/api/admin/marketplace", description: "Manage packages, prices, availability and redemption history." },
  { id: "locations", label: "Locations", group: "Management", icon: MapPin, endpoint: "/api/admin/locations", description: "Registered places, coordinates and geofence policies." },
  { id: "platforms", label: "Social & music", group: "Management", icon: Youtube, endpoint: "/api/admin/policies/platform-access", description: "Platform allow/block policies and temporary entitlements." },
  { id: "devices", label: "PC & Android", group: "Management", icon: Monitor, endpoint: "/api/admin/devices", description: "Device heartbeats, permissions, commands and sync health." },
  { id: "health", label: "Diet & health", group: "Management", icon: HeartPulse, endpoint: "/api/admin/health", description: "Food, hydration, workouts, sleep and wearable data." },
  { id: "bookings", label: "Prebooking", group: "Management", icon: CalendarDays, endpoint: "/api/admin/bookings", description: "Travel, movie, exam and activity bookings." },
  { id: "attendance", label: "Hourly attendance", group: "Management", icon: ClipboardCheck, endpoint: "/api/admin/attendance", description: "Hourly slots, attendance evidence and eligible points." },
  { id: "statistics", label: "Statistics", group: "Insights", icon: Gauge, endpoint: "/api/admin/statistics", description: "Daily, weekly and monthly performance analytics." },
  { id: "notifications", label: "Notifications", group: "Insights", icon: Bell, endpoint: "/api/admin/notifications", description: "Delivery status and important activity alerts." },
  { id: "family-access", label: "Family access", group: "Security", icon: Users, endpoint: "/api/parent-access", description: "Verified student links approved by the student. Revoking immediately stops all access." },
  { id: "audit", label: "Audit logs", group: "Security", icon: FileClock, endpoint: "/api/admin/audit", description: "Privileged actions, policy changes and decisions." },
  { id: "settings", label: "Settings", group: "Security", icon: Settings, endpoint: "/api/admin/settings", description: "Trusted administrators, roles, policies and integrations." },
];

const SECTION_TO_CATEGORY: Record<string, string> = {
  overview: "overview",
  proofs: "proofs",
  assistant: "chat-history",
  points: "points",
  marketplace: "coins",
  locations: "locations",
  platforms: "restrictions",
  devices: "devices",
  health: "diet",
  bookings: "bookings",
  attendance: "attendance",
  statistics: "statistics",
  notifications: "notifications",
  audit: "audit",
  settings: "profile",
};

const CATEGORY_TO_SECTION: Record<string, string> = {
  overview: "overview",
  "activity-feed": "overview",
  timeline: "overview",
  proofs: "proofs",
  "chat-history": "assistant",
  points: "points",
  coins: "marketplace",
  locations: "locations",
  restrictions: "platforms",
  "browser-monitoring": "platforms",
  devices: "devices",
  diet: "health",
  hydration: "health",
  workouts: "health",
  sleep: "health",
  bookings: "bookings",
  attendance: "attendance",
  schedules: "attendance",
  accessibility: "devices",
  notes: "overview",
  statistics: "statistics",
  notifications: "notifications",
  audit: "audit",
  profile: "settings",
};

type AuthState =
  | "AUTHENTICATING"
  | "AUTHENTICATED"
  | "VERIFYING_ADMIN"
  | "LOADING_PROFILE"
  | "LOADING_DASHBOARD"
  | "READY"
  | "ACCESS_DENIED"
  | "SERVER_NOT_CONFIGURED"
  | "NETWORK_ERROR"
  | "AUTHENTICATION_ERROR";

const AUTH_STATE_LABELS: Record<AuthState, string> = {
  AUTHENTICATING: "Preparing secure workspace…",
  AUTHENTICATED: "Signed in. Preparing session…",
  VERIFYING_ADMIN: "Verifying administrator access…",
  LOADING_PROFILE: "Loading your StrictRecords profile…",
  LOADING_DASHBOARD: "Loading dashboard…",
  READY: "",
  ACCESS_DENIED: "",
  SERVER_NOT_CONFIGURED: "",
  NETWORK_ERROR: "",
  AUTHENTICATION_ERROR: "",
};

export default function App() {
  const [user, setUser] = useState<User | null>(null);
  const [role, setRole] = useState<AdminSession | null>(null);
  const [authState, setAuthState] = useState<AuthState>(auth ? "AUTHENTICATING" : "READY");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [success, setSuccess] = useState("");
  const [section, setSection] = useState("overview");
  const [categoryOverride, setCategoryOverride] = useState<string | undefined>(undefined);
  const [query, setQuery] = useState("");

  const verifySessionForUser = async (current: User, isActive: () => boolean = () => true) => {
    if (!apiConfigured) {
      if (isActive()) {
        setError("Firebase sign-in succeeded, but the secure StrictRecords admin HTTPS API is not configured.");
        setAuthState("NETWORK_ERROR");
      }
      return;
    }
    if (isActive()) {
      setAuthState("VERIFYING_ADMIN");
      setError("");
    }
    try {
      const token = await withTimeout(current.getIdToken(true), 10000, "Token refresh");
      if (!isActive()) return;
      setAuthState("LOADING_PROFILE");
      const verified = await verifyAdminSession(token);
      if (!isActive()) return;
      setRole(verified);
      setAuthState("READY");
    } catch (e) {
      if (!isActive()) return;
      if (e instanceof ApiError) {
        if (e.status === 503) {
          setError(e.message || "Server-side Firebase Admin credentials are not configured in Vercel.");
          setAuthState("SERVER_NOT_CONFIGURED");
        } else if (e.isNetworkError || e.status === 0 || e.status === 408) {
          setError("Unable to connect to StrictRecords. Check your internet connection.");
          setAuthState("NETWORK_ERROR");
        } else if (e.status === 401 || e.status === 403) {
          setError("This account does not have administrator access.");
          setAuthState("ACCESS_DENIED");
        } else {
          setError("Your account was authenticated, but your profile could not be loaded.");
          setAuthState("NETWORK_ERROR");
        }
      } else {
        setError("Your account was authenticated, but your profile could not be loaded.");
        setAuthState("NETWORK_ERROR");
      }
    }
  };

  useEffect(() => {
    const firebaseAuth = auth;
    if (!firebaseAuth) {
      setAuthState("READY");
      return;
    }
    let active = true;
    const isActive = () => active;

    void completeGoogleRedirect().catch(() => {
      if (active) {
        setError("Google sign-in could not be completed. Please try again.");
        setAuthState((prev) => (prev === "AUTHENTICATING" ? "AUTHENTICATION_ERROR" : prev));
      }
    });

    const unsubscribe = onAuthStateChanged(
      firebaseAuth,
      async (current) => {
        if (!active) return;
        setUser(current);
        setRole(null);
        setSuccess("");
        if (!current) {
          setAuthState("READY");
          return;
        }
        setAuthState("AUTHENTICATED");
        await verifySessionForUser(current, isActive);
      },
      (e) => {
        if (active) {
          setError(friendlyFirebaseError(e) || "Google sign-in could not be completed. Please try again.");
          setAuthState("AUTHENTICATION_ERROR");
        }
      },
    );

    return () => {
      active = false;
      unsubscribe();
    };
  }, []);

  const active = sections.find((s) => s.id === section) ?? sections[0];

  const emailLogin = async (email: string, password: string) => {
    if (!auth) return;
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await signInWithEmail(email, password);
    } catch (e) {
      setError(friendlyFirebaseError(e));
    } finally {
      setBusy(false);
    }
  };

  const googleLogin = async () => {
    if (!auth) return;
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await signInWithGoogle();
    } catch (e) {
      setError(friendlyFirebaseError(e));
    } finally {
      setBusy(false);
    }
  };

  const resetPassword = async (email: string) => {
    if (!auth) return;
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await sendAdminPasswordReset(email);
      setSuccess("If this email belongs to a Firebase account, a password reset link has been sent.");
    } catch (e) {
      setError(friendlyFirebaseError(e));
    } finally {
      setBusy(false);
    }
  };

  const logout = async () => {
    if (auth) await signOut(auth);
    setUser(null);
    setRole(null);
    setError("");
    setAuthState("READY");
  };

  const isLoadingAuthState =
    authState === "AUTHENTICATING" ||
    authState === "AUTHENTICATED" ||
    authState === "VERIFYING_ADMIN" ||
    authState === "LOADING_PROFILE" ||
    authState === "LOADING_DASHBOARD";

  if (isLoadingAuthState) return <BootScreen label={AUTH_STATE_LABELS[authState]} />;
  if (!user) return <AuthScreen error={error} busy={busy} success={success} onEmail={emailLogin} onGoogle={googleLogin} onReset={resetPassword} />;
  if (!user.emailVerified) {
    return (
      <VerifyEmailScreen
        user={user}
        onResend={() => sendVerificationEmail(user)}
        onCheck={async () => {
          const verified = await refreshVerifiedUser(user);
          if (!verified) {
            throw new Error("Firebase still reports this email as unverified. Open the latest verification email and try again.");
          }
          const next = await verifyAdminSession(await withTimeout(user.getIdToken(true), 10000, "Token refresh"));
          setRole(next);
          setAuthState("READY");
        }}
        onLogout={logout}
      />
    );
  }
  if (authState === "SERVER_NOT_CONFIGURED") {
    return <ParentAccessNotConfigured email={user.email || undefined} message={error} onLogout={logout} />;
  }
  if (!role || authState === "ACCESS_DENIED" || authState === "NETWORK_ERROR") {
    return (
      <GateScreen
        kicker={authState === "ACCESS_DENIED" ? "ACCESS DENIED" : "CONNECTION OR PROFILE ERROR"}
        title={authState === "ACCESS_DENIED" ? "Administrator access required" : "Could not load your session"}
        actions={
          <div style={{ display: "flex", gap: 10, flexWrap: "wrap" }}>
            <button type="button" className="sr-auth-primary" style={{ width: "auto", padding: "0 18px" }} onClick={() => void verifySessionForUser(user)}>
              Retry
            </button>
            <button type="button" className="sr-auth-secondary" style={{ width: "auto", padding: "0 18px" }} onClick={logout}>
              <LogOut aria-hidden /> Sign out
            </button>
          </div>
        }
      >
        <p>Signed in as <b>{user.email}</b>.</p>
        <p>{error || "Your account was authenticated, but your profile could not be loaded."}</p>
      </GateScreen>
    );
  }

  const linkedChild = role.linkedChildren?.[0] || null;
  if (role.role === "USER" || (role.role === "PARENT" && !linkedChild)) {
    const refreshSession = async () => {
      const token = await user.getIdToken(true);
      setRole(await verifyAdminSession(token));
    };
    return <ParentAccessCenter user={user} session={role} onRefreshSession={refreshSession} onLogout={logout} />;
  }

  if (!apiConfigured) {
    return (
      <GateScreen
        kicker="BACKEND NOT CONNECTED"
        title="Secure connection required"
        actions={
          <button type="button" className="sr-auth-secondary" onClick={logout}>
            <LogOut aria-hidden /> Sign out
          </button>
        }
      >
        <p>Firebase authenticated your identity, but the secure StrictRecords API endpoint is not configured.</p>
      </GateScreen>
    );
  }

  const selectSection = (nextSectionId: string) => {
    setSection(nextSectionId);
    setCategoryOverride(SECTION_TO_CATEGORY[nextSectionId] || nextSectionId);
    setQuery("");
  };

  const handleDashboardCategoryChange = (nextCategory: string) => {
    setCategoryOverride(nextCategory);
    const matchedSection = CATEGORY_TO_SECTION[nextCategory];
    if (matchedSection && matchedSection !== section) {
      setSection(matchedSection);
    }
  };

  const matches = query.trim()
    ? sections.filter((s) => s.label.toLowerCase().includes(query.trim().toLowerCase())).slice(0, 6)
    : [];

  const submitSearch = () => {
    if (matches.length > 0) {
      selectSection(matches[0].id);
    }
  };

  const acct = role.accountType || "PARENT";
  const roleLabel =
    acct.toUpperCase() === role.role.toUpperCase()
      ? `${role.role} · Authorized`
      : `${acct} · ${role.role} · Authorized`;

  const body =
    section === "family-access" ? (
      <ParentAccessCenter
        embedded
        user={user}
        session={role}
        onRefreshSession={async () => {
          const token = await user.getIdToken(true);
          setRole(await verifyAdminSession(token));
        }}
        onLogout={logout}
      />
    ) : linkedChild ? (
      <LinkedStudentDashboard
        user={user}
        linkedChild={linkedChild}
        categoryOverride={categoryOverride || SECTION_TO_CATEGORY[section] || section}
        onCategoryChange={handleDashboardCategoryChange}
      />
    ) : (
      <EmptyState
        title={`Student consent required (${role.studentAccountEmail || "linked student"})`}
        text="Global owner verification does not expose child-owned records until the student explicitly approves Parent Access in Family access."
        action={
          <button type="button" className="sr-btn sr-btn-primary" onClick={() => selectSection("family-access")}>
            Open Family access
          </button>
        }
      />
    );

  const todayIst = new Date().toLocaleDateString("en-IN", {
    timeZone: "Asia/Kolkata",
    day: "2-digit",
    month: "short",
    year: "numeric",
  });

  return (
    <ForestShell
      sections={sections}
      activeId={section}
      onSelect={selectSection}
      adminName={user.displayName || user.email || "Administrator"}
      adminEmail={user.email || ""}
      roleLabel={roleLabel}
      sessionVerified={authState === "READY" && Boolean(role)}
      onSignOut={logout}
      onNotifications={() => selectSection("notifications")}
      onSettings={() => selectSection("settings")}
    >
      <PageHeader
        eyebrow={`STRICTRECORDS / ${active.group.toUpperCase()}`}
        title={active.label}
        subtitle={active.description}
        search={
          <div className="sr-search-box">
            <Search size={14} className="sr-search-icon" aria-hidden />
            <input
              className="sr-input"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") submitSearch();
              }}
              placeholder="Find a section"
              aria-label="Find a section"
            />
            {matches.length > 0 && (
              <div className="sr-search-dropdown" role="listbox" aria-label="Matching sections">
                {matches.map((m) => (
                  <button key={m.id} type="button" role="option" onClick={() => selectSection(m.id)}>
                    <span>{m.label}</span>
                    <span className="sr-meta">{m.group}</span>
                  </button>
                ))}
              </div>
            )}
          </div>
        }
        dateChip={todayIst}
      />
      {body}
    </ForestShell>
  );
}
