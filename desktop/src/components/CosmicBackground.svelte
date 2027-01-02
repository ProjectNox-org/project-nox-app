<script lang="ts">
  import { invoke } from '@tauri-apps/api/core';

  interface Props {
    theme: 'obsidian' | 'amoled' | 'light';
    paused?: boolean;
  }

  let { theme, paused = false }: Props = $props();
  let staticCanvas: HTMLCanvasElement | undefined = $state();
  let particleCanvas: HTMLCanvasElement | undefined = $state();
  let bgStyle = $state('NOX_COSMIC');
  let animEnabled = $state(true);
  let particleDensity = $state(42);
  let customDataUrl = $state('');
  let customDimAlpha = $state(45);
  let customBlurPx = $state(0);
  let systemReduceMotion = $state(false);
  let accentTick = $state(0);

  $effect(() => {
    const mq = typeof window !== 'undefined' ? window.matchMedia?.('(prefers-reduced-motion: reduce)') : undefined;
    if (!mq) return;
    systemReduceMotion = mq.matches;
    const onChange = (e: MediaQueryListEvent) => { systemReduceMotion = e.matches; };
    mq.addEventListener?.('change', onChange);
    return () => { mq.removeEventListener?.('change', onChange); };
  });

  $effect(() => {
    const reloadBgSettings = () => {
      invoke<Record<string, string>>('get_all_app_settings').then(async (all) => {
        try { if (all['ui.backgroundStyle']) bgStyle = JSON.parse(all['ui.backgroundStyle']); } catch {}
        try { if (all['ui.backgroundAnimationsEnabled'] !== undefined) animEnabled = Boolean(JSON.parse(all['ui.backgroundAnimationsEnabled'])); } catch {}
        try { if (all['perf.particleDensity'] !== undefined) particleDensity = Number(JSON.parse(all['perf.particleDensity'])); } catch {}
        try { if (all['ui.customBgDimAlpha'] !== undefined) customDimAlpha = Math.max(0, Math.min(85, Number(JSON.parse(all['ui.customBgDimAlpha'])))); } catch {}
        try { if (all['ui.customBgBlurPx'] !== undefined) customBlurPx = Math.max(0, Math.min(16, Number(JSON.parse(all['ui.customBgBlurPx'])))); } catch {}
        try {
          const rawPrimary = all['ui.customBgPath'] ? JSON.parse(all['ui.customBgPath']) : '';
          const rawAlt = !rawPrimary && all['appearance.customBackground'] ? JSON.parse(all['appearance.customBackground']) : '';
          const p = String(rawPrimary || rawAlt || '');
          if (p) customDataUrl = await invoke<string>('load_local_image_data_url', { path: p }).catch(() => '');
          else customDataUrl = '';
        } catch {}
      }).catch(() => {});
    };
    reloadBgSettings();

    const onBg = (e: Event) => {
      const d = (e as CustomEvent).detail || {};
      if (typeof d.bgStyle === 'string') bgStyle = d.bgStyle;
      if (typeof d.animated === 'boolean') animEnabled = d.animated;
      if (typeof d.customDataUrl === 'string') customDataUrl = d.customDataUrl;
      if (typeof d.dimAlpha === 'number') customDimAlpha = Math.max(0, Math.min(85, d.dimAlpha));
      if (typeof d.blurPx === 'number') customBlurPx = Math.max(0, Math.min(16, d.blurPx));
    };
    const onPerf = (e: Event) => {
      const d = (e as CustomEvent).detail || {};
      if (d.key === 'perf.particleDensity') particleDensity = Number(d.value);
      if (d.key === 'perf.bgAnimMode') animEnabled = d.value !== 'DISABLED';
    };
    const onSyncApplied = () => { reloadBgSettings(); };
    const onThemeMutate = () => { accentTick++; };
    const observer = typeof MutationObserver !== 'undefined'
      ? new MutationObserver(onThemeMutate)
      : null;
    observer?.observe(document.documentElement, { attributes: true, attributeFilter: ['style', 'class'] });

    window.addEventListener('nox-bg-changed', onBg);
    window.addEventListener('nox-perf-changed', onPerf);
    window.addEventListener('nox-sync-applied', onSyncApplied);
    return () => {
      observer?.disconnect();
      window.removeEventListener('nox-bg-changed', onBg);
      window.removeEventListener('nox-perf-changed', onPerf);
      window.removeEventListener('nox-sync-applied', onSyncApplied);
    };
  });

  function halton(index: number, base: number): number {
    let f = 1; let r = 0; let i = index;
    while (i > 0) { f /= base; r += f * (i % base); i = Math.floor(i / base); }
    return r;
  }

  function parseCssRgb(raw: string): [number, number, number] | null {
    const value = raw.trim();
    if (!value) return null;
    if (value.startsWith('#')) {
      const hex = value.slice(1);
      if (hex.length === 3 || hex.length === 4) {
        const r = parseInt(hex[0] + hex[0], 16);
        const g = parseInt(hex[1] + hex[1], 16);
        const b = parseInt(hex[2] + hex[2], 16);
        if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) return [r, g, b];
      } else if (hex.length === 6 || hex.length === 8) {
        const r = parseInt(hex.slice(0, 2), 16);
        const g = parseInt(hex.slice(2, 4), 16);
        const b = parseInt(hex.slice(4, 6), 16);
        if (Number.isFinite(r) && Number.isFinite(g) && Number.isFinite(b)) return [r, g, b];
      }
      return null;
    }
    const rgbMatch = value.match(/rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)/i);
    if (rgbMatch) {
      return [
        Math.max(0, Math.min(255, Math.round(Number(rgbMatch[1])))),
        Math.max(0, Math.min(255, Math.round(Number(rgbMatch[2])))),
        Math.max(0, Math.min(255, Math.round(Number(rgbMatch[3])))),
      ];
    }
    return null;
  }

  function readAccentRgb(el: HTMLElement): [number, number, number] {
    const styles = getComputedStyle(el);
    return parseCssRgb(styles.getPropertyValue('--accent'))
      ?? parseCssRgb(styles.getPropertyValue('--primary'))
      ?? [147, 51, 234];
  }

  const IS_LITTLE_ENDIAN = (() => {
    const buf = new ArrayBuffer(4);
    new Uint8Array(buf)[0] = 0xaa;
    return new Uint32Array(buf)[0] === 0x000000aa;
  })();

  interface Particle {
    sx: number; sy: number; rad: number; alphaDark: number; alphaLight: number;
    spY: number; driftX: number; sway: number; phase: number; ang: number; layer: number;
  }

  const maxParticles: Particle[] = Array.from({ length: 90 }, (_, idx) => {
    const h1 = halton(idx + 5, 2);
    const h2 = halton(idx + 5, 3);
    const h3 = halton(idx + 5, 5);
    const layer = h3 < 0.38 ? 0 : h3 < 0.78 ? 1 : 2;
    return {
      sx: h1,
      sy: h2,
      layer,
      rad: layer === 0 ? 0.55 + h1 * 0.30 : layer === 1 ? 0.80 + h1 * 0.35 : 1.05 + h1 * 0.40,
      alphaDark: layer === 0 ? 0.28 + h2 * 0.22 : layer === 1 ? 0.48 + h2 * 0.24 : 0.68 + h2 * 0.24,
      alphaLight: layer === 0 ? 0.10 + h2 * 0.08 : layer === 1 ? 0.14 + h2 * 0.10 : 0.20 + h2 * 0.12,
      spY: layer === 0 ? 0.010 + h3 * 0.008 : layer === 1 ? 0.018 + h3 * 0.012 : 0.026 + h3 * 0.016,
      driftX: (h3 - 0.5) * 0.005,
      sway: (layer + 1) * 3.2,
      phase: h1 * Math.PI * 2,
      ang: 0.40 + h2 * 0.55,
    };
  });

  function createCoreSprite(rgb: string): HTMLCanvasElement {
    const size = 32;
    const off = document.createElement('canvas');
    off.width = size;
    off.height = size;
    const octx = off.getContext('2d');
    if (octx) {
      const g = octx.createRadialGradient(16, 16, 9.5, 16, 16, 14);
      g.addColorStop(0, `rgba(${rgb},1)`);
      g.addColorStop(1, `rgba(${rgb},0)`);
      octx.fillStyle = g;
      octx.fillRect(0, 0, size, size);
    }
    return off;
  }

  function createHaloSprite(rgb: string): HTMLCanvasElement {
    const size = 64;
    const off = document.createElement('canvas');
    off.width = size;
    off.height = size;
    const octx = off.getContext('2d');
    if (octx) {
      const g = octx.createRadialGradient(32, 32, 0, 32, 32, 32);
      g.addColorStop(0, `rgba(${rgb},1)`);
      g.addColorStop(0.55, `rgba(${rgb},0.48)`);
      g.addColorStop(1, `rgba(${rgb},0)`);
      octx.fillStyle = g;
      octx.fillRect(0, 0, size, size);
    }
    return off;
  }

  interface RadialSpec {
    cx: number;
    cy: number;
    r2: number;
    invR: number;
    // Premultiplied RGB + straight alpha stops (0 -> 0.5 -> 1.0 or 0 -> 1.0)
    threeStop: boolean;
    p0r: number; p0g: number; p0b: number; a0: number;
    p1r: number; p1g: number; p1b: number; a1: number;
  }

  function makeThreeStopRadial(
    cx: number, cy: number, radius: number,
    r0: number, g0: number, b0: number, a0: number,
    r1: number, g1: number, b1: number, a1: number,
  ): RadialSpec {
    return {
      cx, cy,
      r2: radius * radius,
      invR: radius > 0 ? 1 / radius : 0,
      threeStop: true,
      p0r: r0 * a0, p0g: g0 * a0, p0b: b0 * a0, a0,
      p1r: r1 * a1, p1g: g1 * a1, p1b: b1 * a1, a1,
    };
  }

  function makeTwoStopRadial(
    cx: number, cy: number, radius: number,
    r0: number, g0: number, b0: number, a0: number,
  ): RadialSpec {
    return {
      cx, cy,
      r2: radius * radius,
      invR: radius > 0 ? 1 / radius : 0,
      threeStop: false,
      p0r: r0 * a0, p0g: g0 * a0, p0b: b0 * a0, a0,
      p1r: 0, p1g: 0, p1b: 0, a1: 0,
    };
  }

  function renderCosmicStatic(
    el: HTMLCanvasElement,
    themeMode: 'obsidian' | 'amoled' | 'light',
    accentRgb: [number, number, number],
    cachedImgRef: { data: ImageData | null; w: number; h: number },
  ) {
    const ctx = el.getContext('2d', { alpha: false });
    if (!ctx) return;
    const dpr = Math.min(Math.max(window.devicePixelRatio || 1, 1), 3);
    const cssW = el.clientWidth || window.innerWidth;
    const cssH = el.clientHeight || window.innerHeight;
    const pw = Math.max(1, Math.round(cssW * dpr));
    const ph = Math.max(1, Math.round(cssH * dpr));
    if (el.width !== pw) el.width = pw;
    if (el.height !== ph) el.height = ph;

    if (!cachedImgRef.data || cachedImgRef.w !== pw || cachedImgRef.h !== ph) {
      cachedImgRef.data = ctx.createImageData(pw, ph);
      cachedImgRef.w = pw;
      cachedImgRef.h = ph;
    }
    const img = cachedImgRef.data;
    const bytes = img.data;
    const u32 = IS_LITTLE_ENDIAN ? new Uint32Array(bytes.buffer) : null;

    const isDark = themeMode !== 'light';
    const isAmoled = themeMode === 'amoled';

    // Exact Project Nox v0.4.0 NoxAppBackground.kt color stops (AD03-01: keep rich purple nebula luminosity
    // in obsidian and subtle purple nebula depth in amoled; solid NONE stays pure black for AMOLED users)
    const base = isDark
      ? isAmoled
        ? [6, 3, 14, 14, 6, 28, 7, 3, 16]    // #06030E -> #0E061C -> #070310
        : [8, 4, 18, 16, 7, 32, 9, 4, 20]    // #080412 -> #100720 -> #090414
      : [250, 248, 255, 243, 236, 255, 250, 248, 255]; // #FAF8FF -> #F3ECFF -> #FAF8FF

    // Proportional glow radii on ultrawide/16:9 monitors using geometric mean so lighting matches Android without stretched blotches
    const geoDim = Math.sqrt(pw * ph);
    const maxDim = Math.max(pw, ph);
    const minDim = Math.min(pw, ph);
    const nebulaR = Math.min(maxDim * 0.56, geoDim * 0.72);
    const sideR = Math.min(minDim * 0.78, geoDim * 0.56);

    let gTop: RadialSpec;
    let gRight: RadialSpec;
    let gBot: RadialSpec;
    let hasVig = false;
    let vigCx = 0;
    let vigCy = 0;
    let vigR2 = 0;
    let vigInvR = 0;
    const vigA = 96 / 255; // 0x60040309
    const vigPr = 4 * vigA;
    const vigPg = 3 * vigA;
    const vigPb = 9 * vigA;

    if (isDark) {
      if (isAmoled) {
        gTop = makeThreeStopRadial(pw * 0.5, ph * 0.04, nebulaR, 124, 58, 237, 56 / 255, 76, 29, 149, 26 / 255);
        gRight = makeThreeStopRadial(pw * 0.94, ph * 0.42, sideR, 147, 51, 234, 50 / 255, 88, 28, 135, 22 / 255);
        gBot = makeThreeStopRadial(pw * 0.08, ph * 0.88, sideR, 124, 58, 237, 46 / 255, 59, 7, 100, 20 / 255);
      } else {
        gTop = makeThreeStopRadial(pw * 0.5, ph * 0.04, nebulaR, 124, 58, 237, 62 / 255, 76, 29, 149, 28 / 255);
        gRight = makeThreeStopRadial(pw * 0.94, ph * 0.42, sideR, 147, 51, 234, 54 / 255, 88, 28, 135, 24 / 255);
        gBot = makeThreeStopRadial(pw * 0.08, ph * 0.88, sideR, 124, 58, 237, 50 / 255, 59, 7, 100, 22 / 255);
        hasVig = true;
        vigCx = pw * 0.5;
        vigCy = ph * 0.45;
        const vr = maxDim * 0.78;
        vigR2 = vr * vr;
        vigInvR = vr > 0 ? 1 / vr : 0;
      }
    } else {
      gTop = makeThreeStopRadial(pw * 0.5, ph * 0.04, nebulaR, 147, 51, 234, 20 / 255, 196, 181, 253, 6 / 255);
      gRight = makeTwoStopRadial(pw * 0.94, ph * 0.42, sideR, 124, 58, 237, 14 / 255);
      // Light theme bottom-left glow derives dynamically from var(--accent)
      gBot = makeTwoStopRadial(pw * 0.08, ph * 0.88, sideR, accentRgb[0], accentRgb[1], accentRgb[2], 12 / 255);
    }

    const diagDen = pw * pw + ph * ph;
    const kx = diagDen > 0 ? pw / diagDen : 0;
    const ky = diagDen > 0 ? ph / diagDen : 0;

    const b0r = base[0], b0g = base[1], b0b = base[2];
    const b1r = base[3], b1g = base[4], b1b = base[5];
    const b2r = base[6], b2g = base[7], b2b = base[8];
    const d01r = b1r - b0r, d01g = b1g - b0g, d01b = b1b - b0b;
    const d12r = b2r - b1r, d12g = b2g - b1g, d12b = b2b - b1b;

    const tCx = gTop.cx, tCy = gTop.cy, tR2 = gTop.r2, tInvR = gTop.invR;
    const t0r = gTop.p0r, t0g = gTop.p0g, t0b = gTop.p0b, t0a = gTop.a0;
    const t1r = gTop.p1r, t1g = gTop.p1g, t1b = gTop.p1b, t1a = gTop.a1;

    const rCx = gRight.cx, rCy = gRight.cy, rR2 = gRight.r2, rInvR = gRight.invR;
    const r0r = gRight.p0r, r0g = gRight.p0g, r0b = gRight.p0b, r0a = gRight.a0;
    const r1r = gRight.p1r, r1g = gRight.p1g, r1b = gRight.p1b, r1a = gRight.a1;
    const r3 = gRight.threeStop;

    const lCx = gBot.cx, lCy = gBot.cy, lR2 = gBot.r2, lInvR = gBot.invR;
    const l0r = gBot.p0r, l0g = gBot.p0g, l0b = gBot.p0b, l0a = gBot.a0;
    const l1r = gBot.p1r, l1g = gBot.p1g, l1b = gBot.p1b, l1a = gBot.a1;
    const l3 = gBot.threeStop;

    let idx = 0;
    for (let y = 0; y < ph; y++) {
      const yky = y * ky;
      const dyT = y - tCy, dyT2 = dyT * dyT;
      const dyR = y - rCy, dyR2 = dyR * dyR;
      const dyL = y - lCy, dyL2 = dyL * dyL;
      const dyV = y - vigCy, dyV2 = dyV * dyV;
      const ny = 0.00583715 * y;

      for (let x = 0; x < pw; x++) {
        let t = x * kx + yky;
        if (t < 0) t = 0; else if (t > 1) t = 1;

        let r: number, g: number, b: number;
        if (t < 0.5) {
          const u = t * 2;
          r = b0r + d01r * u;
          g = b0g + d01g * u;
          b = b0b + d01b * u;
        } else {
          const u = (t - 0.5) * 2;
          r = b1r + d12r * u;
          g = b1g + d12g * u;
          b = b1b + d12b * u;
        }

        // Top radial nebula (premultiplied source-over)
        const dxT = x - tCx;
        const dT2 = dxT * dxT + dyT2;
        if (dT2 < tR2) {
          const s = Math.sqrt(dT2) * tInvR;
          let pr: number, pg: number, pb: number, sa: number;
          if (s < 0.5) {
            const u = s * 2;
            pr = t0r + (t1r - t0r) * u;
            pg = t0g + (t1g - t0g) * u;
            pb = t0b + (t1b - t0b) * u;
            sa = t0a + (t1a - t0a) * u;
          } else {
            const u = (1 - s) * 2;
            pr = t1r * u;
            pg = t1g * u;
            pb = t1b * u;
            sa = t1a * u;
          }
          const invA = 1 - sa;
          r = r * invA + pr;
          g = g * invA + pg;
          b = b * invA + pb;
        }

        // Right-mid radial nebula
        const dxR = x - rCx;
        const dR2 = dxR * dxR + dyR2;
        if (dR2 < rR2) {
          const s = Math.sqrt(dR2) * rInvR;
          let pr: number, pg: number, pb: number, sa: number;
          if (r3) {
            if (s < 0.5) {
              const u = s * 2;
              pr = r0r + (r1r - r0r) * u;
              pg = r0g + (r1g - r0g) * u;
              pb = r0b + (r1b - r0b) * u;
              sa = r0a + (r1a - r0a) * u;
            } else {
              const u = (1 - s) * 2;
              pr = r1r * u;
              pg = r1g * u;
              pb = r1b * u;
              sa = r1a * u;
            }
          } else {
            const u = 1 - s;
            pr = r0r * u;
            pg = r0g * u;
            pb = r0b * u;
            sa = r0a * u;
          }
          const invA = 1 - sa;
          r = r * invA + pr;
          g = g * invA + pg;
          b = b * invA + pb;
        }

        // Bottom-left radial nebula
        const dxL = x - lCx;
        const dL2 = dxL * dxL + dyL2;
        if (dL2 < lR2) {
          const s = Math.sqrt(dL2) * lInvR;
          let pr: number, pg: number, pb: number, sa: number;
          if (l3) {
            if (s < 0.5) {
              const u = s * 2;
              pr = l0r + (l1r - l0r) * u;
              pg = l0g + (l1g - l0g) * u;
              pb = l0b + (l1b - l0b) * u;
              sa = l0a + (l1a - l0a) * u;
            } else {
              const u = (1 - s) * 2;
              pr = l1r * u;
              pg = l1g * u;
              pb = l1b * u;
              sa = l1a * u;
            }
          } else {
            const u = 1 - s;
            pr = l0r * u;
            pg = l0g * u;
            pb = l0b * u;
            sa = l0a * u;
          }
          const invA = 1 - sa;
          r = r * invA + pr;
          g = g * invA + pg;
          b = b * invA + pb;
        }

        // Subtle vignette (Obsidian dark mode only, matching v0.4.0)
        if (hasVig) {
          const dxV = x - vigCx;
          const dV2 = dxV * dxV + dyV2;
          const s = dV2 >= vigR2 ? 1 : Math.sqrt(dV2) * vigInvR;
          const sa = vigA * s;
          const invA = 1 - sa;
          r = r * invA + vigPr * s;
          g = g * invA + vigPg * s;
          b = b * invA + vigPb * s;
        }

        // 1-LSB Interleaved Gradient Noise (IGN) anti-banding dithering before 8-bit quantization.
        // Preserves pure #000000 AMOLED pixels (0 + n truncated to 0) while breaking 8-bit contour bands.
        let n = 0.06711056 * x + ny;
        n -= n | 0;
        n *= 52.9829189;
        n -= n | 0;

        const ri = r <= 0 ? 0 : r >= 255 ? 255 : (r + n) | 0;
        const gi = g <= 0 ? 0 : g >= 255 ? 255 : (g + n) | 0;
        const bi = b <= 0 ? 0 : b >= 255 ? 255 : (b + n) | 0;

        if (u32) {
          u32[idx++] = 0xff000000 | (bi << 16) | (gi << 8) | ri;
        } else {
          bytes[idx++] = ri;
          bytes[idx++] = gi;
          bytes[idx++] = bi;
          bytes[idx++] = 255;
        }
      }
    }

    ctx.putImageData(img, 0, 0);
  }

  const STATIC_GRAD: Record<string, string> = {
    NONE: 'var(--bg)',
    PNG_LATTICE_CITADEL: 'linear-gradient(160deg,#1e1b4b,#312e81,#000)',
    PNG_OBSIDIAN_NEBULA: 'linear-gradient(160deg,#3b0764,#1e0f34,#000)',
    PNG_GOLD_ECLIPSE: 'radial-gradient(circle at 60% 30%,#b45309,#18100a,#000)',
    PNG_AMETHYST_HORIZON: 'linear-gradient(180deg,#581c87,#0f071c)',
    PNG_MIDNIGHT_PRISM: 'linear-gradient(135deg,#0f172a,#4c1d95,#000)',
    AURORA_AMBIENT: 'linear-gradient(135deg,#064e3b,#3b0764,#000)',
    PETAL_STORM: 'linear-gradient(135deg,#4a044e,#1f0a1a,#000)',
    NEON_ORBIT: 'linear-gradient(135deg,#0c4a6e,#4c1d95,#000)',
    TRINITY_CONSTELLATION: 'radial-gradient(circle at 25% 28%,#4c1d95 0%,#0f172a 46%,#02030a 100%)',
    DEEP_SPACE_ARCHIVE: 'radial-gradient(circle at 72% 18%,#1e1b4b 0%,#09091a 52%,#000005 100%)',
    SHADOW_REALM: 'radial-gradient(circle at 50% 20%,#2e1065 0%,#090510 58%,#000 100%)',
    EVENT_HORIZON: 'radial-gradient(circle at 50% 50%,#7e22ce,#1e0a3c 45%,#000)',
    VOID_WEEPING_RED: 'radial-gradient(circle at 50% 35%,#7f1d1d,#090304 75%)',
    INK_WATER: 'linear-gradient(135deg,#1e293b,#020617)',
  };

  // ADENDO 02 §01: Hoist cosmic particle clock outside $effect so pausing/resuming
  // never resets particle positions or triggers a visual jump during scroll or navigation.
  let cosmicElapsed = 8.5;
  let cosmicFrames = 0;
  let cosmicResetCount = 0;
  let cosmicBgStyleKey = '';
  let cosmicIsPaused = false;
  let cosmicResumeFn: (() => void) | null = null;
  let cosmicStopFn: (() => void) | null = null;

  function updateCosmicTelemetry(styleKey: string, sampleX: number, sampleY: number) {
    if (typeof window === 'undefined') return;
    const w = window as any;
    let t = w.__noxAnimTelemetry;
    if (!t) {
      t = {};
      w.__noxAnimTelemetry = t;
    }
    t.bgStyle = styleKey;
    t.cosmicElapsed = cosmicElapsed;
    t.cosmicFrames = cosmicFrames;
    t.cosmicResetCount = cosmicResetCount;
    t.cosmicPaused = cosmicIsPaused;
    t.cosmicSampleX = Number(sampleX.toFixed(2));
    t.cosmicSampleY = Number(sampleY.toFixed(2));
    t.cosmicLastTs = performance.now();
  }

  let scrollPaused = $state(false);
  $effect(() => {
    if (typeof window === 'undefined') return;
    const onScrollAct = (e: Event) => {
      scrollPaused = Boolean((e as CustomEvent).detail);
    };
    window.addEventListener('nox-scroll-active', onScrollAct);
    return () => window.removeEventListener('nox-scroll-active', onScrollAct);
  });

  const isCustom = $derived((bgStyle === 'CUSTOM_PNG' || bgStyle === 'CUSTOM_GIF') && Boolean(customDataUrl));
  const useStaticCanvas = $derived(!isCustom && !STATIC_GRAD[bgStyle]);
  const particleCount = $derived(
    bgStyle === 'NONE' || bgStyle.startsWith('PNG_')
      ? 0
      : Math.max(0, Math.min(90, particleDensity)),
  );
  const useParticles = $derived(animEnabled && !systemReduceMotion && particleCount > 0);
  const pauseParticles = $derived(paused || scrollPaused || !useParticles);

  $effect(() => {
    const p = pauseParticles;
    cosmicIsPaused = p;
    if (p) cosmicStopFn?.();
    else cosmicResumeFn?.();
  });

  // Layer 1 (static): analytical v0.4.0 gradient + 1-LSB IGN dithering at native DPR (1..3).
  // Redraws strictly on resize, theme change, or light-mode --accent change.
  $effect(() => {
    const el = staticCanvas;
    const activeTheme = theme;
    void accentTick;
    if (!el || !useStaticCanvas) return;

    const cachedImgRef: { data: ImageData | null; w: number; h: number } = { data: null, w: 0, h: 0 };
    let lastAccentKey = '';
    let resizeRaf = 0;
    let resizeTimer = 0;
    let disposed = false;

    const paint = (force = false) => {
      if (disposed) return;
      const accentRgb = readAccentRgb(el);
      const accentKey = activeTheme === 'light' ? `${accentRgb[0]},${accentRgb[1]},${accentRgb[2]}` : 'dark';
      if (!force && accentKey === lastAccentKey) return;
      lastAccentKey = accentKey;
      renderCosmicStatic(el, activeTheme, accentRgb, cachedImgRef);
    };

    paint(true);

    const onResize = () => {
      if (resizeTimer) window.clearTimeout(resizeTimer);
      resizeTimer = window.setTimeout(() => {
        resizeTimer = 0;
        if (resizeRaf) cancelAnimationFrame(resizeRaf);
        resizeRaf = requestAnimationFrame(() => {
          resizeRaf = 0;
          paint(true);
        });
      }, 60);
    };

    window.addEventListener('resize', onResize, { passive: true });
    return () => {
      disposed = true;
      if (resizeTimer) window.clearTimeout(resizeTimer);
      if (resizeRaf) cancelAnimationFrame(resizeRaf);
      window.removeEventListener('resize', onResize);
    };
  });

  // Layer 2 (dynamic optional): pre-drawn offscreen star sprites animated at native VSync refresh
  // rate (60/90/120/144Hz+, zero 33ms cap). Pauses cleanly on document.hidden or reduceMotion.
  $effect(() => {
    const el = particleCanvas;
    const count = particleCount;
    const isDark = theme !== 'light';
    const styleKey = bgStyle;
    if (!el || count <= 0) {
      cosmicResumeFn = null;
      cosmicStopFn = null;
      return;
    }

    const ctx = el.getContext('2d', { alpha: true });
    if (!ctx) return;

    if (cosmicBgStyleKey && cosmicBgStyleKey !== styleKey) {
      cosmicResetCount += 1;
    }
    cosmicBgStyleKey = styleKey;

    let raf = 0;
    let disposed = false;
    let width = 1;
    let height = 1;
    let lastMs = performance.now();

    const rgb = isDark ? '255,255,255' : '107,33,168';
    const coreSprite = createCoreSprite(rgb);
    const haloSprite = createHaloSprite(rgb);

    const resize = () => {
      width = Math.max(1, el.clientWidth || window.innerWidth);
      height = Math.max(1, el.clientHeight || window.innerHeight);
      const rawDpr = window.devicePixelRatio || 1;
      const dpr = width >= 2400 ? 1 : Math.min(Math.max(rawDpr, 1), 1.5);
      const pw = Math.max(1, Math.round(width * dpr));
      const ph = Math.max(1, Math.round(height * dpr));
      if (el.width !== pw) el.width = pw;
      if (el.height !== ph) el.height = ph;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    };

    const drawFrame = (tSec: number) => {
      ctx.clearRect(0, 0, width, height);
      let halosDrawn = 0;
      for (let i = 0; i < count; i++) {
        const p = maxParticles[i];
        const y = (((p.sy + tSec * p.spY) % 1.06) - 0.03) * height;
        let rawX = (p.sx + tSec * p.driftX) % 1;
        if (rawX < 0) rawX += 1;
        const x = rawX * width + Math.sin(tSec * p.ang + p.phase) * p.sway;
        const baseA = isDark ? p.alphaDark : p.alphaLight;
        const a = Math.min(1, baseA * (0.84 + 0.16 * Math.sin(tSec * p.ang * 1.4 + p.phase)));

        if (p.layer === 2 && halosDrawn < 6) {
          halosDrawn++;
          const haloSize = p.rad * 3.8;
          const haloHalf = haloSize * 0.5;
          ctx.globalAlpha = a * 0.18;
          ctx.drawImage(haloSprite, x - haloHalf, y - haloHalf, haloSize, haloSize);
        }

        const coreSize = p.rad * (32 / 12);
        const coreHalf = coreSize * 0.5;
        ctx.globalAlpha = a;
        ctx.drawImage(coreSprite, x - coreHalf, y - coreHalf, coreSize, coreSize);
      }
      ctx.globalAlpha = 1;
      if (count > 0) {
        const p0 = maxParticles[0];
        const y0 = (((p0.sy + tSec * p0.spY) % 1.06) - 0.03) * height;
        let rx0 = (p0.sx + tSec * p0.driftX) % 1;
        if (rx0 < 0) rx0 += 1;
        updateCosmicTelemetry(styleKey, rx0 * width + Math.sin(tSec * p0.ang + p0.phase) * p0.sway, y0);
      }
    };

    const stopRaf = () => {
      if (raf !== 0) {
        cancelAnimationFrame(raf);
        raf = 0;
      }
    };

    const tick = (now: number) => {
      raf = 0;
      if (disposed || cosmicIsPaused || document.hidden) return;
      const dt = Math.min(0.1, Math.max(0, (now - lastMs) * 0.001));
      lastMs = now;
      cosmicElapsed += dt;
      cosmicFrames += 1;
      drawFrame(cosmicElapsed);
      raf = requestAnimationFrame(tick);
    };

    const scheduleTick = () => {
      if (disposed || cosmicIsPaused || document.hidden || raf !== 0) return;
      lastMs = performance.now();
      raf = requestAnimationFrame(tick);
    };

    cosmicResumeFn = scheduleTick;
    cosmicStopFn = stopRaf;

    const onVisibility = () => {
      if (document.hidden) stopRaf();
      else scheduleTick();
    };

    const onResize = () => {
      resize();
      drawFrame(cosmicElapsed);
    };

    resize();
    drawFrame(cosmicElapsed);
    scheduleTick();

    window.addEventListener('resize', onResize, { passive: true });
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      disposed = true;
      cosmicResumeFn = null;
      cosmicStopFn = null;
      stopRaf();
      window.removeEventListener('resize', onResize);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  });
</script>

{#if isCustom}
  <div class="nox-custom-bg-base" aria-hidden="true"></div>
  <img
    src={customDataUrl}
    alt=""
    class="nox-custom-bg-img"
    style={customBlurPx > 0 ? `filter:blur(${customBlurPx}px);transform:scale(1.04) translateZ(0);` : ''}
    decoding="async"
    aria-hidden="true"
  />
  {#if customDimAlpha > 0}
    <div
      class="nox-custom-scrim"
      class:light={theme === 'light'}
      style={`background:${theme === 'light' ? `rgba(255,255,255,${customDimAlpha / 100})` : `rgba(0,0,0,${customDimAlpha / 100})`};`}
      aria-hidden="true"
    ></div>
  {/if}
{:else if STATIC_GRAD[bgStyle]}
  <div class="nox-custom-bg" style={`background:${STATIC_GRAD[bgStyle]}`} aria-hidden="true"></div>
{:else}
  <canvas bind:this={staticCanvas} class="nox-cosmic-canvas nox-cosmic-static" aria-hidden="true"></canvas>
{/if}
{#if particleCount > 0}
  <canvas bind:this={particleCanvas} class="nox-cosmic-canvas nox-cosmic-particles" aria-hidden="true"></canvas>
{/if}

<style>
  .nox-custom-bg { position: fixed; inset: 0; background-size: cover; background-position: center; pointer-events: none; z-index: -2; contain: strict; transform: translateZ(0); }
  .nox-custom-bg-base { position: fixed; inset: 0; background: var(--bg); pointer-events: none; z-index: -3; contain: strict; }
  .nox-custom-bg-img { position: fixed; inset: 0; width: 100%; height: 100%; object-fit: cover; object-position: center; pointer-events: none; z-index: -2; contain: strict; transform: translateZ(0); will-change: transform; }
  .nox-custom-scrim { position: fixed; inset: 0; background: rgba(0, 0, 0, 0.45); pointer-events: none; z-index: -2; contain: strict; transform: translateZ(0); }
  .nox-custom-scrim.light { background: rgba(255, 255, 255, 0.45); }
  .nox-cosmic-canvas { position: fixed; inset: 0; width: 100%; height: 100%; pointer-events: none; z-index: -2; contain: strict; transform: translateZ(0); }
</style>
