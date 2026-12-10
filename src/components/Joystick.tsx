import { useRef } from "react";

export interface JoyVec {
  x: number; // -1 left .. +1 right
  y: number; // -1 up .. +1 down (screen coords)
}

interface Props {
  label: string;
  value: JoyVec;
  onChange: (v: JoyVec) => void;
  accent?: string;
}

const RADIUS = 44;

/** Big friendly thumb stick: pointer capture, springs back to centre. */
export function Joystick({ label, value, onChange, accent = "#B5C0CE" }: Props) {
  const baseRef = useRef<HTMLDivElement>(null);
  const activeId = useRef<number | null>(null);

  const updateFromEvent = (e: React.PointerEvent) => {
    const el = baseRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    let dx = e.clientX - (r.left + r.width / 2);
    let dy = e.clientY - (r.top + r.height / 2);
    const len = Math.hypot(dx, dy);
    if (len > RADIUS) {
      dx = (dx / len) * RADIUS;
      dy = (dy / len) * RADIUS;
    }
    onChange({ x: dx / RADIUS, y: dy / RADIUS });
  };

  const release = (e: React.PointerEvent) => {
    if (activeId.current !== null) {
      try {
        (e.target as HTMLElement).releasePointerCapture(activeId.current);
      } catch {
        /* already released */
      }
    }
    activeId.current = null;
    onChange({ x: 0, y: 0 });
  };

  return (
    <div className="joy-wrap">
      <div
        ref={baseRef}
        className="joy-base"
        role="application"
        aria-label={label}
        onPointerDown={(e) => {
          activeId.current = e.pointerId;
          (e.target as HTMLElement).setPointerCapture(e.pointerId);
          updateFromEvent(e);
        }}
        onPointerMove={(e) => {
          if (activeId.current === e.pointerId) updateFromEvent(e);
        }}
        onPointerUp={release}
        onPointerCancel={release}
        onContextMenu={(e) => e.preventDefault()}
      >
        <div className="joy-cross-h" />
        <div className="joy-cross-v" />
        <div
          className="joy-knob"
          style={{
            transform: `translate(calc(-50% + ${value.x * RADIUS}px), calc(-50% + ${value.y * RADIUS}px))`,
            borderColor: accent,
          }}
        />
      </div>
      <div className="joy-label">{label}</div>
    </div>
  );
}
