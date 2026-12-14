import { Fragment, useId, useState, type ReactNode } from "react";
import { AlertTriangle, RefreshCw } from "lucide-react";
import "./tokens.css";
import "./shell.css";
import { EmptyState, StatusPill, type StatusTone } from "./Shell";

export type Column<T> = {
  key: string;
  header: string;
  render: (row: T) => ReactNode;
  className?: string;
};

export type DataTableProps<T> = {
  columns: Column<T>[];
  rows: T[];
  caption?: string;
  loading?: boolean;
  error?: string | null;
  emptyTitle?: string;
  emptyText?: string;
  onRetry?: () => void;
  rowKey: (row: T, index: number) => string;
  renderExpanded?: (row: T) => ReactNode;
};

export type DefaultRow = {
  id?: string;
  collection: string;
  kind?: string;
  time?: string;
  status?: string;
  tone?: StatusTone;
  details?: string;
  metaChips?: string[];
};

export function defaultColumns(onExpand?: (r: DefaultRow) => void): Column<DefaultRow>[] {
  return [
    {
      key: "collection",
      header: "Collection / Kind",
      render: (r) => (
        <>
          <b>{r.collection}</b>
          {r.kind ? <div style={{ fontSize: "10.5px", color: "var(--sr-text-muted)" }}>{r.kind}</div> : null}
        </>
      ),
    },
    { key: "time", header: "Date / Time", render: (r) => r.time || "—" },
    {
      key: "status",
      header: "Status",
      render: (r) => (r.status ? <StatusPill tone={r.tone}>{r.status}</StatusPill> : "—"),
    },
    {
      key: "details",
      header: "Details",
      render: (r) => (
        <div className="sr-cell-details" title={r.details}>
          <div className="sr-cell-title">{r.details || "—"}</div>
          {r.metaChips && r.metaChips.length > 0 && (
            <div className="sr-cell-chips">
              {r.metaChips.map((chip, idx) => (
                <span key={`${chip}_${idx}`}>{chip}</span>
              ))}
            </div>
          )}
        </div>
      ),
    },
    {
      key: "actions",
      header: "Actions",
      render: (r) => (
        <button type="button" className="sr-link" onClick={() => onExpand?.(r)}>
          View
        </button>
      ),
    },
  ];
}

export function DataTable<T>(p: DataTableProps<T>) {
  const [open, setOpen] = useState<string | null>(null);
  const captionId = useId();
  const span = p.columns.length;

  if (p.error) {
    return (
      <div className="sr-table-wrap">
        <EmptyState
          icon={AlertTriangle}
          title="Could not load data"
          text={p.error}
          action={
            p.onRetry ? (
              <button type="button" className="sr-btn" onClick={p.onRetry}>
                <RefreshCw size={14} aria-hidden /> Retry
              </button>
            ) : undefined
          }
        />
      </div>
    );
  }

  if (!p.loading && p.rows.length === 0) {
    return (
      <div className="sr-table-wrap">
        <EmptyState title={p.emptyTitle ?? "Nothing here yet"} text={p.emptyText} />
      </div>
    );
  }

  return (
    <div
      className="sr-table-wrap"
      tabIndex={0}
      role="region"
      aria-labelledby={captionId}
      aria-busy={p.loading || undefined}
    >
      <table className="sr-table">
        <caption id={captionId} className="sr-sr-only">
          {p.caption || "Synchronized records"}
        </caption>
        <thead>
          <tr>
            {p.columns.map((c) => (
              <th key={c.key} scope="col">
                {c.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {p.loading
            ? Array.from({ length: 5 }, (_, i) => (
                <tr key={i}>
                  {p.columns.map((c) => (
                    <td key={c.key}>
                      <div className="sr-skel" style={{ width: `${50 + ((i * 13) % 40)}%` }} />
                    </td>
                  ))}
                </tr>
              ))
            : p.rows.map((r, i) => {
                const k = p.rowKey(r, i);
                const isOpen = open === k;
                return (
                  <Fragment key={k}>
                    <tr>
                      {p.columns.map((c, ci) => (
                        <td key={c.key} className={c.className}>
                          <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                            {c.render(r)}
                            {p.renderExpanded && ci === span - 1 && (
                              <button
                                type="button"
                                className="sr-link"
                                aria-expanded={isOpen}
                                onClick={() => setOpen(isOpen ? null : k)}
                              >
                                {isOpen ? "Collapse" : "Details"}
                              </button>
                            )}
                          </div>
                        </td>
                      ))}
                    </tr>
                    {isOpen && p.renderExpanded && (
                      <tr className="sr-expanded">
                        <td colSpan={span}>{p.renderExpanded(r)}</td>
                      </tr>
                    )}
                  </Fragment>
                );
              })}
        </tbody>
      </table>
    </div>
  );
}
