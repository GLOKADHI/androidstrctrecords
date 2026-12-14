import React, { useState, useEffect, useRef, useCallback } from 'react';
import {
  FileText,
  Save,
  Plus,
  Search,
  Undo2,
  Redo2,
  Minimize2,
  Maximize2,
  CheckCircle2,
  Cloud,
  CloudOff,
  Camera,
  Heading2,
  List,
  ListOrdered,
  Code2,
} from 'lucide-react';
import { useStrictSession } from '../../providers/StrictSessionContext';

export interface StrictNotepadState {
  note_id: string;
  session_id: string;
  user_id: string;
  device_id: string;
  hourly_slot_id: string;
  title: string;
  subject: string;
  content_md: string;
  include_in_evidence: boolean;
  sync_status: 'SAVING' | 'SAVED_LOCALLY' | 'SYNC_PENDING' | 'SYNCED';
  last_autosaved_at: string;
  updated_at: string;
  sha256_hash?: string;
}

interface StrictSessionNotepadPanelProps {
  compact?: boolean;
  onClose?: () => void;
}

const DRAFT_STORAGE_KEY = 'strictrecords.strict_session.notepad.v1';

async function computeSha256Hex(text: string): Promise<string> {
  try {
    if (typeof crypto !== 'undefined' && crypto.subtle) {
      const encoded = new TextEncoder().encode(text);
      const digest = await crypto.subtle.digest('SHA-256', encoded);
      return Array.from(new Uint8Array(digest))
        .map((b) => b.toString(16).padStart(2, '0'))
        .join('');
    }
  } catch {
    // ignore fallback
  }
  return '';
}

function getCurrentHourlySlot(): string {
  const now = new Date();
  const h = now.getHours();
  const next = (h + 1) % 24;
  return `slot_${String(h).padStart(2, '0')}:00-${String(next).padStart(2, '0')}:00`;
}

function getApiBases(): string[] {
  if (typeof window === 'undefined') return ['http://127.0.0.1:8765'];
  const origin = window.location.origin || '';
  if (origin.includes('127.0.0.1') || origin.includes('localhost')) {
    return [origin, 'http://127.0.0.1:8765'];
  }
  return ['http://127.0.0.1:8765'];
}

export const StrictSessionNotepadPanel: React.FC<StrictSessionNotepadPanelProps> = ({
  compact = false,
  onClose,
}) => {
  const { state: sessionState } = useStrictSession();
  const sessionId = sessionState.meta?.sessionId || 'session_default';
  const sessionTopic = sessionState.browserRestrictions?.focusLabel || 'General Study';
  const currentSlot = getCurrentHourlySlot();

  const [noteId, setNoteId] = useState<string>(`note_${sessionId}`);
  const [title, setTitle] = useState<string>('Study Notes');
  const [subject, setSubject] = useState<string>(sessionTopic);
  const [content, setContent] = useState<string>('');
  const [includeInEvidence, setIncludeInEvidence] = useState<boolean>(true);
  const [syncStatus, setSyncStatus] = useState<'SAVING' | 'SAVED_LOCALLY' | 'SYNC_PENDING' | 'SYNCED'>('SAVED_LOCALLY');
  const [lastAutosavedAt, setLastAutosavedAt] = useState<string>('');
  const [sha256Hash, setSha256Hash] = useState<string>('');
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [searchMatchInfo, setSearchMatchInfo] = useState<string>('');
  const [isMinimized, setIsMinimized] = useState<boolean>(false);
  const [snapshotStatus, setSnapshotStatus] = useState<string>('');
  const [notesList, setNotesList] = useState<Array<{ note_id: string; title: string; updated_at?: string }>>([]);

  const [undoStack, setUndoStack] = useState<string[]>([]);
  const [redoStack, setRedoStack] = useState<string[]>([]);
  const editorRef = useRef<HTMLTextAreaElement | null>(null);
  const saveTimerRef = useRef<number | null>(null);

  const wordCount = content.trim() ? content.trim().split(/\s+/).length : 0;
  const charCount = content.length;

  const persistLocalDraft = useCallback(
    (next: Partial<StrictNotepadState>) => {
      try {
        const nowStr = new Date().toLocaleTimeString();
        const existingRaw = localStorage.getItem(DRAFT_STORAGE_KEY);
        const existing = existingRaw ? JSON.parse(existingRaw) : {};
        const merged: StrictNotepadState = {
          note_id: next.note_id ?? noteId,
          session_id: sessionId,
          user_id: 'user_lok',
          device_id: 'windows_pc',
          hourly_slot_id: currentSlot,
          title: next.title ?? title,
          subject: next.subject ?? subject,
          content_md: next.content_md ?? content,
          include_in_evidence: next.include_in_evidence ?? includeInEvidence,
          sync_status: next.sync_status ?? 'SAVED_LOCALLY',
          last_autosaved_at: nowStr,
          updated_at: new Date().toISOString(),
          sha256_hash: next.sha256_hash ?? sha256Hash,
        };
        localStorage.setItem(DRAFT_STORAGE_KEY, JSON.stringify({ ...existing, [sessionId]: merged }));
        setLastAutosavedAt(nowStr);
      } catch {
        // Ignore storage quota errors cleanly
      }
    },
    [noteId, sessionId, currentSlot, title, subject, content, includeInEvidence, sha256Hash]
  );

  const syncNoteToBackend = useCallback(
    async (explicitSave = false) => {
      setSyncStatus('SAVING');
      const digest = await computeSha256Hex(content);
      if (digest) setSha256Hash(digest);
      persistLocalDraft({ sync_status: 'SAVED_LOCALLY', sha256_hash: digest });

      const payload = {
        note_id: noteId,
        session_id: sessionId,
        user_id: 'user_lok',
        device_id: 'windows_pc',
        hourly_slot_id: currentSlot,
        title,
        subject,
        content_md: content,
        include_in_evidence: includeInEvidence ? 1 : 0,
      };

      for (const base of getApiBases()) {
        try {
          const resp = await fetch(`${base}/api/strict_session/notepad/save`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload),
          });
          if (resp.ok) {
            const data = await resp.json();
            if (data?.success && data?.status === 'SYNCED') {
              setSyncStatus('SYNCED');
              if (data.sha256_hash) setSha256Hash(data.sha256_hash);
              persistLocalDraft({ sync_status: 'SYNCED', sha256_hash: data.sha256_hash || digest });
              if (explicitSave) setSnapshotStatus('Saved & synced with backend');
              return true;
            }
          }
        } catch {
          // fall through to next base or pending state
        }
      }
      setSyncStatus('SYNC_PENDING');
      persistLocalDraft({ sync_status: 'SYNC_PENDING', sha256_hash: digest });
      return false;
    },
    [content, currentSlot, includeInEvidence, noteId, persistLocalDraft, sessionId, subject, title]
  );

  // Restore local draft first (zero data loss on restart/crash), then fetch active note from backend
  useEffect(() => {
    let cancelled = false;
    try {
      const raw = localStorage.getItem(DRAFT_STORAGE_KEY);
      if (raw) {
        const parsed = JSON.parse(raw);
        const draft: StrictNotepadState | undefined = parsed?.[sessionId];
        if (draft) {
          setNoteId(draft.note_id || `note_${sessionId}`);
          setTitle(draft.title || 'Study Notes');
          setSubject(draft.subject || sessionTopic);
          setContent(draft.content_md || '');
          setIncludeInEvidence(draft.include_in_evidence ?? true);
          setSyncStatus(draft.sync_status === 'SYNCED' ? 'SYNCED' : 'SAVED_LOCALLY');
          setLastAutosavedAt(draft.last_autosaved_at || '');
        }
      }
    } catch {
      // ignore local parse issues
    }

    (async () => {
      for (const base of getApiBases()) {
        try {
          const resp = await fetch(
            `${base}/api/strict_session/notepad/active?session_id=${encodeURIComponent(sessionId)}`
          );
          if (resp.ok && !cancelled) {
            const data = await resp.json();
            if (data?.success && data?.note) {
              const serverNote = data.note;
              setNoteId(serverNote.note_id || `note_${sessionId}`);
              setTitle(serverNote.title || 'Study Notes');
              setSubject(serverNote.subject || 'General Study');
              setContent((prev) => (prev.trim().length > 0 ? prev : serverNote.content_md || ''));
              setIncludeInEvidence(Boolean(serverNote.include_in_evidence ?? 1));
              setSha256Hash(data.sha256_hash || '');
              setSyncStatus(serverNote.sync_status === 'SYNCED' ? 'SYNCED' : 'SAVED_LOCALLY');
            }
          }
          const listResp = await fetch(
            `${base}/api/strict_session/notepad/list?session_id=${encodeURIComponent(sessionId)}`
          );
          if (listResp.ok && !cancelled) {
            const listData = await listResp.json();
            if (Array.isArray(listData?.notes)) {
              setNotesList(listData.notes);
            }
          }
          break;
        } catch {
          // offline mode preserved locally
        }
      }
    })();

    return () => {
      cancelled = true;
    };
  }, [sessionId, sessionTopic]);

  // Autosave on typing inactivity + unload guard
  useEffect(() => {
    if (saveTimerRef.current) {
      window.clearTimeout(saveTimerRef.current);
    }
    saveTimerRef.current = window.setTimeout(() => {
      syncNoteToBackend(false);
    }, 1200);
    return () => {
      if (saveTimerRef.current) window.clearTimeout(saveTimerRef.current);
    };
  }, [content, title, subject, includeInEvidence, syncNoteToBackend]);

  useEffect(() => {
    const handleUnload = () => {
      persistLocalDraft({ sync_status: syncStatus === 'SYNCED' ? 'SYNCED' : 'SYNC_PENDING' });
    };
    window.addEventListener('beforeunload', handleUnload);
    return () => window.removeEventListener('beforeunload', handleUnload);
  }, [persistLocalDraft, syncStatus]);

  const updateContentWithHistory = (nextVal: string) => {
    setUndoStack((prev) => [...prev.slice(-39), content]);
    setRedoStack([]);
    setContent(nextVal);
    setSyncStatus('SAVING');
    persistLocalDraft({ content_md: nextVal, sync_status: 'SAVING' });
  };

  const handleUndo = () => {
    if (undoStack.length === 0) return;
    const prev = undoStack[undoStack.length - 1];
    setUndoStack((s) => s.slice(0, -1));
    setRedoStack((r) => [...r, content]);
    setContent(prev);
  };

  const handleRedo = () => {
    if (redoStack.length === 0) return;
    const next = redoStack[redoStack.length - 1];
    setRedoStack((r) => r.slice(0, -1));
    setUndoStack((u) => [...u, content]);
    setContent(next);
  };

  const insertSnippet = (snippet: string) => {
    const el = editorRef.current;
    if (!el) {
      updateContentWithHistory(`${content}${snippet}`);
      return;
    }
    const start = el.selectionStart ?? content.length;
    const end = el.selectionEnd ?? content.length;
    const updated = content.slice(0, start) + snippet + content.slice(end);
    updateContentWithHistory(updated);
    window.setTimeout(() => {
      el.focus();
      el.selectionStart = el.selectionEnd = start + snippet.length;
    }, 0);
  };

  const handleSearchNotes = () => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) {
      setSearchMatchInfo('');
      return;
    }
    const lower = content.toLowerCase();
    const matches = lower.split(q).length - 1;
    const idx = lower.indexOf(q);
    if (idx >= 0 && editorRef.current) {
      editorRef.current.focus();
      editorRef.current.setSelectionRange(idx, idx + q.length);
      setSearchMatchInfo(`${matches} match${matches === 1 ? '' : 'es'}`);
    } else {
      setSearchMatchInfo('0 matches');
    }
  };

  const handleAttachSnapshot = async () => {
    setSnapshotStatus('Creating immutable snapshot...');
    await syncNoteToBackend(false);
    for (const base of getApiBases()) {
      try {
        const resp = await fetch(`${base}/api/strict_session/notepad/snapshot`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            note_id: noteId,
            session_id: sessionId,
            hourly_slot_id: currentSlot,
            title,
            subject,
            content_md: content,
            include_in_evidence: includeInEvidence ? 1 : 0,
          }),
        });
        if (resp.ok) {
          const data = await resp.json();
          if (data?.success) {
            const evalStatus = data?.evaluation?.evaluation_status || 'EVALUATED';
            setSnapshotStatus(`Snapshot attached (${evalStatus})`);
            return;
          }
        }
      } catch {
        // try next
      }
    }
    setSnapshotStatus('Backend offline — local draft preserved for retry');
  };

  const handleNewNote = () => {
    const freshId = `note_${Date.now().toString(36)}`;
    setNoteId(freshId);
    setTitle('New Study Note');
    setContent('');
    setUndoStack([]);
    setRedoStack([]);
    setSnapshotStatus('Started new note');
  };

  const handleRenameNote = () => {
    const nextTitle = window.prompt('Rename study note:', title);
    if (nextTitle && nextTitle.trim()) {
      setTitle(nextTitle.trim());
    }
  };

  const statusBadge = (() => {
    switch (syncStatus) {
      case 'SAVING':
        return { label: 'Saving...', color: 'text-amber-300 border-amber-500/40 bg-amber-500/10', Icon: Cloud };
      case 'SYNCED':
        return { label: 'Synced', color: 'text-emerald-300 border-emerald-500/40 bg-emerald-500/10', Icon: CheckCircle2 };
      case 'SYNC_PENDING':
        return { label: 'Sync pending', color: 'text-orange-300 border-orange-500/40 bg-orange-500/10', Icon: CloudOff };
      default:
        return { label: 'Saved locally', color: 'text-cyan-300 border-cyan-500/40 bg-cyan-500/10', Icon: Save };
    }
  })();

  return (
    <div className="bg-[#151D29] border border-[#273447] rounded-xl shadow-xl flex flex-col overflow-hidden select-text">
      {/* Header Bar */}
      <div className="px-4 py-2.5 bg-[#0f1520] border-b border-[#273447] flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <FileText className="w-4 h-4 text-cyan-400" />
          <span className="font-heading font-bold text-[13px] text-white">STRICT SESSION → NOTEPAD</span>
          <span className="px-2 py-0.5 rounded bg-[#182232] border border-[#273447] font-mono text-[10px] text-slate-300">
            Session: {sessionId}
          </span>
          <span className="px-2 py-0.5 rounded bg-[#182232] border border-[#273447] font-mono text-[10px] text-cyan-300">
            Slot: {currentSlot}
          </span>
        </div>

        <div className="flex items-center gap-2">
          <span className={`px-2 py-0.5 rounded border font-mono text-[10px] flex items-center gap-1 ${statusBadge.color}`}>
            <statusBadge.Icon className="w-3 h-3" />
            {statusBadge.label}
          </span>
          <button
            type="button"
            onClick={() => setIsMinimized(!isMinimized)}
            className="p-1.5 rounded-lg bg-[#182232] text-slate-300 hover:text-white border border-[#273447]"
            title={isMinimized ? 'Expand Notepad' : 'Minimize Notepad'}
          >
            {isMinimized ? <Maximize2 className="w-3.5 h-3.5" /> : <Minimize2 className="w-3.5 h-3.5" />}
          </button>
          {onClose && (
            <button
              type="button"
              onClick={() => {
                persistLocalDraft({ sync_status: syncStatus === 'SYNCED' ? 'SYNCED' : 'SYNC_PENDING' });
                onClose();
              }}
              className="px-2.5 py-1 rounded-lg bg-[#182232] text-slate-300 hover:text-white border border-[#273447] text-[11px] font-mono"
            >
              Close
            </button>
          )}
        </div>
      </div>

      {!isMinimized && (
        <div className="p-4 flex flex-col gap-3">
          {/* Metadata Row */}
          <div className="grid grid-cols-1 md:grid-cols-3 gap-2.5">
            <div className="flex flex-col gap-1">
              <label className="text-[10px] font-mono uppercase text-slate-400">Document Title</label>
              <div className="flex gap-1.5">
                <input
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  className="flex-1 bg-[#0B0F17] border border-[#273447] rounded-lg px-2.5 py-1.5 text-[12px] text-white focus:outline-none focus:border-cyan-500"
                />
                <button
                  type="button"
                  onClick={handleRenameNote}
                  className="px-2 py-1 rounded-lg bg-[#182232] border border-[#273447] text-[11px] text-slate-300 hover:text-white"
                >
                  Rename
                </button>
              </div>
            </div>

            <div className="flex flex-col gap-1">
              <label className="text-[10px] font-mono uppercase text-slate-400">Subject / Topic</label>
              <input
                value={subject}
                onChange={(e) => setSubject(e.target.value)}
                className="bg-[#0B0F17] border border-[#273447] rounded-lg px-2.5 py-1.5 text-[12px] text-white focus:outline-none focus:border-cyan-500"
              />
            </div>

            <div className="flex flex-col gap-1">
              <label className="text-[10px] font-mono uppercase text-slate-400">Find in Notes</label>
              <div className="flex gap-1.5">
                <input
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  onKeyDown={(e) => e.key === 'Enter' && handleSearchNotes()}
                  placeholder="Search text..."
                  className="flex-1 bg-[#0B0F17] border border-[#273447] rounded-lg px-2.5 py-1.5 text-[12px] text-white focus:outline-none focus:border-cyan-500"
                />
                <button
                  type="button"
                  onClick={handleSearchNotes}
                  className="px-2.5 py-1 rounded-lg bg-[#182232] border border-[#273447] text-slate-300 hover:text-white"
                  title="Search"
                >
                  <Search className="w-3.5 h-3.5" />
                </button>
              </div>
              {searchMatchInfo && <span className="text-[10px] font-mono text-cyan-300">{searchMatchInfo}</span>}
            </div>
          </div>

          {/* Formatting & Actions Toolbar */}
          <div className="flex flex-wrap items-center justify-between gap-2 bg-[#0B0F17] border border-[#273447] rounded-lg px-2.5 py-1.5">
            <div className="flex flex-wrap items-center gap-1">
              <button type="button" onClick={() => insertSnippet('\n## Heading\n')} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 text-[11px] flex items-center gap-1">
                <Heading2 className="w-3.5 h-3.5" /> H2
              </button>
              <button type="button" onClick={() => insertSnippet('\n- ')} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 text-[11px] flex items-center gap-1">
                <List className="w-3.5 h-3.5" /> Bullet
              </button>
              <button type="button" onClick={() => insertSnippet('\n1. ')} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 text-[11px] flex items-center gap-1">
                <ListOrdered className="w-3.5 h-3.5" /> Numbered
              </button>
              <button type="button" onClick={() => insertSnippet('\n```\n\n```\n')} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 text-[11px] flex items-center gap-1">
                <Code2 className="w-3.5 h-3.5" /> Code
              </button>
              <span className="w-px h-4 bg-[#273447] mx-1" />
              <button type="button" onClick={handleUndo} disabled={undoStack.length === 0} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 disabled:opacity-40 text-[11px] flex items-center gap-1">
                <Undo2 className="w-3.5 h-3.5" /> Undo
              </button>
              <button type="button" onClick={handleRedo} disabled={redoStack.length === 0} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 disabled:opacity-40 text-[11px] flex items-center gap-1">
                <Redo2 className="w-3.5 h-3.5" /> Redo
              </button>
              <span className="w-px h-4 bg-[#273447] mx-1" />
              <button type="button" onClick={handleNewNote} className="px-2 py-1 rounded hover:bg-[#182232] text-slate-300 text-[11px] flex items-center gap-1">
                <Plus className="w-3.5 h-3.5" /> New Note
              </button>
            </div>

            <div className="flex items-center gap-2">
              {notesList.length > 1 && (
                <select
                  value={noteId}
                  onChange={(e) => setNoteId(e.target.value)}
                  className="bg-[#182232] border border-[#273447] rounded px-2 py-1 text-[11px] text-slate-200"
                >
                  {notesList.map((n) => (
                    <option key={n.note_id} value={n.note_id}>
                      {n.title || n.note_id}
                    </option>
                  ))}
                </select>
              )}
              <button
                type="button"
                onClick={() => syncNoteToBackend(true)}
                className="px-2.5 py-1 rounded bg-cyan-500/20 border border-cyan-500/40 text-cyan-300 hover:bg-cyan-500/30 text-[11px] font-mono font-semibold flex items-center gap-1"
              >
                <Save className="w-3.5 h-3.5" /> Save
              </button>
            </div>
          </div>

          {/* Study Notes Editor */}
          <textarea
            ref={editorRef}
            value={content}
            onChange={(e) => updateContentWithHistory(e.target.value)}
            placeholder="Write formulas, study reasoning, problem-solving steps, and structured summaries here..."
            rows={compact ? 10 : 18}
            className="w-full bg-[#0B0F17] border border-[#273447] rounded-lg p-3 font-mono text-[13px] leading-relaxed text-slate-100 focus:outline-none focus:border-cyan-500 resize-y"
          />

          {/* Footer: Metrics + Evidence Attachment */}
          <div className="flex flex-wrap items-center justify-between gap-3 pt-1 border-t border-[#273447]/60 text-[11px]">
            <div className="flex flex-wrap items-center gap-3 font-mono text-slate-400">
              <span>{wordCount} words</span>
              <span>{charCount} chars</span>
              <span>Last autosaved: {lastAutosavedAt || 'Not yet'}</span>
              {sha256Hash && <span title={sha256Hash}>SHA-256: {sha256Hash.slice(0, 10)}…</span>}
            </div>

            <div className="flex flex-wrap items-center gap-3">
              <label className="flex items-center gap-1.5 text-slate-200 cursor-pointer">
                <input
                  type="checkbox"
                  checked={includeInEvidence}
                  onChange={(e) => setIncludeInEvidence(e.target.checked)}
                  className="accent-emerald-500"
                />
                <span className="font-mono text-[11px]">INCLUDE NOTEPAD IN HOURLY EVIDENCE</span>
              </label>

              <button
                type="button"
                onClick={handleAttachSnapshot}
                className="px-3 py-1.5 rounded-lg bg-emerald-500/20 border border-emerald-500/40 text-emerald-300 hover:bg-emerald-500/30 font-mono text-[11px] font-bold flex items-center gap-1.5"
              >
                <Camera className="w-3.5 h-3.5" />
                Attach to Evidence
              </button>
            </div>
          </div>

          {snapshotStatus && (
            <div className="text-[11px] font-mono text-emerald-300 bg-emerald-500/10 border border-emerald-500/30 rounded-lg px-3 py-1.5">
              {snapshotStatus}
            </div>
          )}
        </div>
      )}
    </div>
  );
};
