import { useEffect, useId, useRef, type ReactNode } from "react";
import { X } from "lucide-react";

export type ModalDialogProps = {
  open: boolean;
  eyebrow?: string;
  title: string;
  subtitle?: string;
  onClose: () => void;
  children: ReactNode;
  actions?: ReactNode;
  maxWidth?: number;
};

export function ModalDialog({
  open,
  eyebrow,
  title,
  subtitle,
  onClose,
  children,
  actions,
  maxWidth = 480,
}: ModalDialogProps) {
  const ref = useRef<HTMLDialogElement | null>(null);
  const titleId = useId();
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;

    if (open && !dialog.open) {
      dialog.showModal();
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open]);

  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;

    let pressedOutside = false;
    const isOutside = (e: PointerEvent) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };

    const handlePointerDown = (e: PointerEvent) => {
      pressedOutside = isOutside(e);
    };
    const handlePointerUp = (e: PointerEvent) => {
      if (pressedOutside && isOutside(e)) {
        dialog.close("dismiss");
      }
      pressedOutside = false;
    };
    const handleClose = () => {
      dialog.returnValue = "";
      onCloseRef.current();
    };

    dialog.addEventListener("pointerdown", handlePointerDown);
    dialog.addEventListener("pointerup", handlePointerUp);
    dialog.addEventListener("close", handleClose);
    return () => {
      dialog.removeEventListener("pointerdown", handlePointerDown);
      dialog.removeEventListener("pointerup", handlePointerUp);
      dialog.removeEventListener("close", handleClose);
    };
  }, []);

  return (
    <dialog
      ref={ref}
      className="sr-dialog"
      aria-labelledby={titleId}
      style={{ maxWidth }}
    >
      <div className="sr-dialog-head">
        <div>
          {eyebrow && <div className="sr-eyebrow">{eyebrow}</div>}
          <h1 id={titleId} className="sr-dialog-title">{title}</h1>
          {subtitle && <p className="sr-dialog-sub">{subtitle}</p>}
        </div>
        <button
          type="button"
          className="sr-btn sr-icon-btn"
          aria-label="Close dialog"
          onClick={() => ref.current?.close("close")}
        >
          <X size={15} aria-hidden />
        </button>
      </div>
      <div className="sr-dialog-body">{children}</div>
      {actions && <div className="sr-dialog-actions">{actions}</div>}
    </dialog>
  );
}
