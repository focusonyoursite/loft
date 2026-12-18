// Architectural Graphite ambient background for Loft setup windows.
class Sky {
  constructor(canvas) {
    this.canvas = canvas;
    this.height = this.target = 0;
    this.still = matchMedia("(prefers-reduced-motion: reduce)");
    document.addEventListener("visibilitychange", () => this.run());
  }
  climb(to) {
    this.height = this.target = Number.isFinite(to) ? to : 0;
    this.draw();
  }
  run() {
    if (!document.hidden) this.draw();
  }
  draw() {
    const { canvas, height: up } = this;
    const ratio = Math.min(2, devicePixelRatio) || 1;
    const width = Math.round(720 * ratio);
    if (canvas.width !== width) {
      canvas.width = width;
      canvas.height = Math.round(596 * ratio);
    }
    const c = canvas.getContext("2d");
    if (!c) return;
    c.setTransform(ratio, 0, 0, ratio, 0, 0);

    // Base Architectural Graphite surface
    const bg = c.createLinearGradient(0, 0, 0, 596);
    bg.addColorStop(0, "#15181d");
    bg.addColorStop(1, "#0d0f13");
    c.fillStyle = bg;
    c.fillRect(0, 0, 720, 596);

    // Subtle Signal Emerald ambient top glow shifting slightly with step height
    const glowY = Math.round(48 + (1 - up) * 32);
    const glow = c.createRadialGradient(360, glowY, 0, 360, glowY, 420);
    glow.addColorStop(0, "rgba(16, 185, 129, 0.11)");
    glow.addColorStop(0.55, "rgba(16, 185, 129, 0.03)");
    glow.addColorStop(1, "rgba(16, 185, 129, 0)");
    c.fillStyle = glow;
    c.fillRect(0, 0, 720, 596);

    // Faint architectural horizon lines
    c.strokeStyle = "rgba(255, 255, 255, 0.035)";
    c.lineWidth = 1;
    for (const y of [160, 320, 480]) {
      c.beginPath();
      c.moveTo(0, y + 0.5);
      c.lineTo(720, y + 0.5);
      c.stroke();
    }
  }
}
