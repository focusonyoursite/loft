// The bar at rest. It only grows when there is something to show.
const compact = { width: 240, height: 42 };

// Keep the bar's top center as its anchor. A panel that grows near a
// display edge may have to shift, but closing it should undo that shift.
// Dragging either size establishes a new anchor on the current display.
const clampScale = (value) =>
  Math.min(1.6, Math.max(0.75, Number.isFinite(value) ? value : 1));

class BarBounds {
  // At fractional scale Electron can report a larger size than we set.
  fit(screen, current, size = this.last ?? current, options = {}) {
    const { allowTaskbar = false, scale = 1 } = options;
    const { bounds, workArea } = screen.getDisplayMatching(current);
    // Electron can return a display even when the bar's screen is gone.
    if (
      current.x + current.width <= bounds.x ||
      current.y + current.height <= bounds.y ||
      current.x >= bounds.x + bounds.width ||
      current.y >= bounds.y + bounds.height
    )
      return this.place(screen.getPrimaryDisplay().workArea, null, size, {
        allowTaskbar,
        scale,
      });
    const anchorTop = this.last ? this.top : current.y;
    const barH = Math.round(compact.height * clampScale(scale));
    const inTaskbar =
      anchorTop < workArea.y ||
      anchorTop + barH > workArea.y + workArea.height ||
      current.x < workArea.x ||
      current.x + Math.round(compact.width * clampScale(scale)) >
        workArea.x + workArea.width;
    const area = allowTaskbar && inTaskbar ? bounds : workArea;
    return this.place(area, current, size, {
      allowTaskbar: allowTaskbar && inTaskbar,
      scale,
    });
  }

  // Where the bar hangs, for a sheet that should line up with it.
  anchor() {
    return this.last && { center: this.center, top: this.last.y };
  }

  place(area, current, size = compact, options = {}) {
    const allowTaskbar = Boolean(options?.allowTaskbar);
    const scale = clampScale(options?.scale);
    const within = (value, low, high) =>
      Math.min(high, Math.max(low, Math.ceil(value)));
    const minW = Math.round(180 * scale);
    const maxW = Math.min(area.width, Math.round(560 * scale));
    const minH = Math.round(compact.height * scale);
    const maxH = Math.max(minH, area.height - (allowTaskbar ? 8 : 24));
    const width = within(
      size.width,
      Math.min(minW, maxW),
      options && Object.hasOwn(options, "scale")
        ? maxW
        : Math.min(area.width, 480),
    );
    const height = within(size.height, Math.min(minH, maxH), maxH);
    if (!current) {
      this.center = area.x + area.width / 2;
      this.top = area.y + 7;
    } else if (current.x !== this.last?.x || current.y !== this.last?.y) {
      this.center = current.x + (this.last?.width ?? current.width) / 2;
      this.top = current.y;
    }
    const x = Math.max(
      area.x,
      Math.min(
        Math.round(this.center - width / 2),
        area.x + area.width - width,
      ),
    );
    const y = Math.max(
      area.y,
      Math.min(this.top, area.y + area.height - height),
    );
    this.last = { x, y, width, height };
    return this.last;
  }
}
module.exports = { compact, clampScale, BarBounds };
