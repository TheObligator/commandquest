// Lets a window over the table (a <dialog> opened with showModal) be dragged out of the way to
// see the board under it. It still opens in the middle; drag it by its title or any empty part of
// it (not its buttons, fields, cards or lists). Every new window opens in the middle again, and a
// resized browser puts it back there.
import { useEffect, type RefObject } from "react";

/** Where a drag can start: the window's own padding, or its title. */
const HANDLE = ".dw-head, .dialog-head, h3, header";
/** Never a handle, even inside one: things you click, type in, hover or drag. */
const NOT_HANDLE = "button, input, textarea, select, a, label, summary, img, figure, li, [draggable='true'], [role='option'], [role='listbox'], [contenteditable]";
/** How much of the window stays on screen at the sides, and of its top at the bottom. */
const KEEP_X = 120;
const KEEP_Y = 48;

export function useDialogDrag(ref: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    el.classList.add("drag-window");
    let off = { x: 0, y: 0 };
    const place = (x: number, y: number) => {
      off = { x, y };
      el.style.translate = x || y ? `${x}px ${y}px` : "";
    };

    const down = (e: PointerEvent) => {
      if (e.button !== 0) return;
      const t = e.target as HTMLElement;
      if (t !== el) {
        const handle = t.closest(HANDLE);
        if (!handle || !el.contains(handle) || t.closest(NOT_HANDLE)) return;
      } else if (e.offsetX > el.clientWidth || e.offsetY > el.clientHeight) {
        return; // its scrollbar
      }
      e.preventDefault();
      const r = el.getBoundingClientRect();
      // Where it sits with no offset (centered), so the offset can be kept on screen.
      const left = r.left - off.x;
      const top = r.top - off.y;
      const sx = e.clientX - off.x;
      const sy = e.clientY - off.y;
      let moved = false;
      const move = (ev: PointerEvent) => {
        const x = Math.min(Math.max(ev.clientX - sx, KEEP_X - r.width - left), window.innerWidth - KEEP_X - left);
        const y = Math.min(Math.max(ev.clientY - sy, -top), window.innerHeight - KEEP_Y - top);
        if (!moved && Math.abs(x - off.x) + Math.abs(y - off.y) < 3) return;
        moved = true;
        place(x, y);
      };
      const up = () => {
        window.removeEventListener("pointermove", move);
        window.removeEventListener("pointerup", up);
        window.removeEventListener("pointercancel", up);
        el.classList.remove("dragging-window");
        // A drag let go over the backdrop isn't a click on it (some windows close on that). The
        // click, if any, comes right after this pointerup.
        if (moved) {
          const swallow = (c: MouseEvent) => c.stopPropagation();
          window.addEventListener("click", swallow, { capture: true, once: true });
          setTimeout(() => window.removeEventListener("click", swallow, { capture: true }), 0);
        }
      };
      el.classList.add("dragging-window");
      window.addEventListener("pointermove", move);
      window.addEventListener("pointerup", up);
      window.addEventListener("pointercancel", up);
    };
    const resized = () => place(0, 0);
    el.addEventListener("pointerdown", down);
    window.addEventListener("resize", resized);
    return () => {
      el.removeEventListener("pointerdown", down);
      window.removeEventListener("resize", resized);
    };
  }, [ref]);
}
