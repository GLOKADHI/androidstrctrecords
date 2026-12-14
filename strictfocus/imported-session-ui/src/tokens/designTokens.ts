/**
 * StrictRecords — Obsidian Sentinel Design Tokens
 * Direct extraction from Google Stitch Reference (stitch_web_proctoring_platform_frontend)
 * Engineered for prolonged low-light command center operations, high-stakes proctoring,
 * and dual-device (PC & iOS) live surveillance.
 */

export const OBSIDIAN_SENTINEL_TOKENS = {
  colors: {
    canvasBase: '#0B0F17',
    surface: '#0f131c',
    surfaceDim: '#0f131c',
    surfaceBright: '#353942',
    surfaceLowest: '#0a0e16',
    surfaceLow: '#181c24',
    surfaceContainer: '#1c2028',
    surfaceHigh: '#262a33',
    surfaceHighest: '#31353e',
    surfaceCard: '#151D29',
    surfaceElevated: '#1A2234',
    surfaceOverlay: '#1F293D',

    onSurface: '#dfe2ee',
    onSurfaceVariant: '#c2c6d6',
    outline: '#8c909f',
    outlineVariant: '#424754',
    borderPrimary: '#273447',
    borderSubtle: '#334155',

    primary: '#adc6ff',
    primaryContainer: '#4d8eff',
    onPrimary: '#002e6a',
    cyberBlue: '#3B82F6',
    cyberCyan: '#22D3EE',

    secondary: '#4edea3',
    integrityEmerald: '#10B981',
    emeraldActive: '#22C55E',

    tertiary: '#ffb95f',
    warningAmber: '#F59E0B',

    error: '#ffb4ab',
    criticalRose: '#EF4444',
  },
  typography: {
    fontSans: '"Inter", -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
    fontHeading: '"Plus Jakarta Sans", sans-serif',
    fontMono: '"JetBrains Mono", monospace',
  },
  geometry: {
    radiusSm: '0.125rem', // 2px
    radiusMd: '0.375rem', // 6px
    radiusLg: '0.5rem',   // 8px
    radiusXl: '0.75rem',  // 12px
    radiusFull: '9999px',
    headerHeight: '64px',
    secondaryStatusHeight: '44px',
    sidebarWidth: '256px',
    mobileNavHeight: '64px',
  },
} as const;

// Backwards compatibility alias for existing components
export const STRICT_TOKENS = {
  colors: {
    canvas: '#0B0F17',
    headerBg: '#0a0e16',
    panelBg: '#151D29',
    browserChromeBg: '#181c24',
    browserToolbarBg: '#1c2028',
    browserContentBg: '#0f131c',
    cardBg: '#151D29',
    cardElevated: '#1A2234',
    borderSubtle: '#273447',
    borderDefault: '#273447',
    borderStrong: '#334155',
    textPrimary: '#dfe2ee',
    textSecondary: '#c2c6d6',
    textMuted: '#8c909f',
    status: {
      activeGreen: '#22C55E',
      activeGreenBg: 'rgba(34, 197, 94, 0.15)',
      activeGreenBorder: 'rgba(34, 197, 94, 0.3)',
      warningAmber: '#F59E0B',
      warningAmberBg: 'rgba(245, 158, 11, 0.15)',
      warningAmberBorder: 'rgba(245, 158, 11, 0.3)',
      dangerRed: '#EF4444',
      dangerRedBg: 'rgba(239, 68, 68, 0.15)',
      dangerRedBorder: 'rgba(239, 68, 68, 0.3)',
      infoBlue: '#3B82F6',
      infoBlueBg: 'rgba(59, 130, 246, 0.15)',
      infoBlueBorder: 'rgba(59, 130, 246, 0.3)',
      unverifiedSlate: '#8c909f',
    },
  },
  layout: {
    headerHeightPx: 64,
    monitoringStripHeightPx: 44,
    footerHeightPx: 46,
    defaultSplitRatio: 50,
    minPaneWidthPercent: 25,
    maxPaneWidthPercent: 75,
    cameraDefaultWidth: 280,
    cameraDefaultHeight: 175,
    cameraMinWidth: 180,
    cameraMinHeight: 112,
    cameraMaxWidth: 480,
    cameraMaxHeight: 320,
  },
  typography: {
    fontSans: '"Inter", "Plus Jakarta Sans", sans-serif',
    fontMono: '"JetBrains Mono", monospace',
  },
} as const;

export type SemanticStatus = 'NOMINAL' | 'WARNING' | 'CRITICAL' | 'UNVERIFIED' | 'DEMO' | 'LIVE';

export function getStatusStyle(status: SemanticStatus) {
  switch (status) {
    case 'NOMINAL':
    case 'LIVE':
      return {
        text: 'text-[#22C55E]',
        bg: 'bg-[#22C55E]/15',
        border: 'border-[#22C55E]/30',
        dot: 'bg-[#22C55E]',
      };
    case 'WARNING':
      return {
        text: 'text-[#F59E0B]',
        bg: 'bg-[#F59E0B]/15',
        border: 'border-[#F59E0B]/30',
        dot: 'bg-[#F59E0B]',
      };
    case 'CRITICAL':
      return {
        text: 'text-[#EF4444]',
        bg: 'bg-[#EF4444]/15',
        border: 'border-[#EF4444]/30',
        dot: 'bg-[#EF4444]',
      };
    case 'DEMO':
      return {
        text: 'text-[#22D3EE]',
        bg: 'bg-[#22D3EE]/15',
        border: 'border-[#22D3EE]/30',
        dot: 'bg-[#22D3EE]',
      };
    case 'UNVERIFIED':
    default:
      return {
        text: 'text-[#8c909f]',
        bg: 'bg-[#181c24]',
        border: 'border-[#273447]',
        dot: 'bg-[#8c909f]',
      };
  }
}

export interface SemanticThemePalette {
  canvasBase: string;
  surface: string;
  surfaceLowest: string;
  surfaceLow: string;
  surfaceCard: string;
  surfaceElevated: string;
  surfaceInput: string;
  borderPrimary: string;
  borderInput: string;
  textPrimary: string;
  textSecondary: string;
  textMuted: string;
  primary: string;
  onPrimary: string;
  accentEmerald: string;
  accentCyan: string;
  warningAmber: string;
  criticalRose: string;
}

export const DARK_THEME_TOKENS: SemanticThemePalette = {
  canvasBase: '#0B0F17',
  surface: '#0f131c',
  surfaceLowest: '#0a0e16',
  surfaceLow: '#181c24',
  surfaceCard: '#151D29',
  surfaceElevated: '#1A2234',
  surfaceInput: '#0B0F14',
  borderPrimary: '#273447',
  borderInput: '#647084',
  textPrimary: '#F1F5F9',
  textSecondary: '#C2C6D6',
  textMuted: '#94A3B8',
  primary: '#22C55E',
  onPrimary: '#061B0D',
  accentEmerald: '#22C55E',
  accentCyan: '#22D3EE',
  warningAmber: '#F59E0B',
  criticalRose: '#F87171',
};

export const LIGHT_THEME_TOKENS: SemanticThemePalette = {
  canvasBase: '#F4F7F4',
  surface: '#FFFFFF',
  surfaceLowest: '#EDF2EE',
  surfaceLow: '#E7EFEA',
  surfaceCard: '#FFFFFF',
  surfaceElevated: '#F0F5F2',
  surfaceInput: '#FFFFFF',
  borderPrimary: '#B8C9BF',
  borderInput: '#6E8578',
  textPrimary: '#111D17',
  textSecondary: '#3A4E43',
  textMuted: '#4A5E53',
  primary: '#116D43',
  onPrimary: '#FFFFFF',
  accentEmerald: '#116D43',
  accentCyan: '#0B657E',
  warningAmber: '#8A4B00',
  criticalRose: '#B91C1C',
};
