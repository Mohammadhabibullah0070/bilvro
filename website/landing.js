/* Bilvro Landing Page interactions only (never loaded on /send) */
(() => {
  const html = document.documentElement;
  const reducedMotionQuery = window.matchMedia("(prefers-reduced-motion: reduce)");

  // 1. Theme toggle (preserves existing localStorage key)
  const saved = localStorage.getItem("lanxfer-theme");
  if (saved === "light" || saved === "dark") {
    html.setAttribute("data-theme", saved);
  }
  const themeBtn = document.getElementById("theme-toggle");
  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const next = html.getAttribute("data-theme") === "dark" ? "light" : "dark";
      html.setAttribute("data-theme", next);
      localStorage.setItem("lanxfer-theme", next);
    });
  }

  // 2. Scrolled navbar polish
  const nav = document.querySelector(".site-nav");
  if (nav) {
    const syncNav = () => nav.classList.toggle("is-scrolled", window.scrollY > 20);
    syncNav();
    window.addEventListener("scroll", syncNav, { passive: true });
  }

  // 3. Interactive 3-mode hero preview switcher
  const pills = Array.from(document.querySelectorAll(".mode-pill"));
  const panes = Array.from(document.querySelectorAll(".preview-pane"));

  const activateMode = (mode) => {
    pills.forEach((p) => {
      p.setAttribute("aria-pressed", String(p.dataset.mode === mode));
    });
    panes.forEach((pane) => {
      pane.classList.toggle("is-active", pane.dataset.pane === mode);
    });
  };

  pills.forEach((pill, idx) => {
    pill.addEventListener("click", () => activateMode(pill.dataset.mode));
    pill.addEventListener("keydown", (e) => {
      if (e.key === "ArrowRight" || e.key === "ArrowLeft") {
        e.preventDefault();
        const dir = e.key === "ArrowRight" ? 1 : -1;
        const next = pills[(idx + dir + pills.length) % pills.length];
        activateMode(next.dataset.mode);
        next.focus();
      }
    });
  });

  // 4. Progressive-enhancement scroll reveals
  const revealTargets = Array.from(document.querySelectorAll(".step-card, .bento-card, .install-card"));
  if ("IntersectionObserver" in window && !reducedMotionQuery.matches) {
    revealTargets.forEach((el, i) => {
      el.classList.add("js-reveal");
      el.style.transitionDelay = `${(i % 3) * 55}ms`;
    });
    const io = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) {
            entry.target.classList.add("is-visible");
            io.unobserve(entry.target);
          }
        });
      },
      { threshold: 0.14, rootMargin: "0px 0px -32px 0px" }
    );
    revealTargets.forEach((el) => io.observe(el));
  }

  // 5. Fine-pointer spotlight on cards (disabled on touch & reduced motion)
  const fineHover = window.matchMedia("(hover: hover) and (pointer: fine)");
  if (fineHover.matches && !reducedMotionQuery.matches) {
    const cards = Array.from(document.querySelectorAll(".bento-card, .step-card"));
    cards.forEach((card) => {
      let pending = false;
      let mx = 0;
      let my = 0;
      card.addEventListener("pointermove", (e) => {
        const rect = card.getBoundingClientRect();
        mx = e.clientX - rect.left;
        my = e.clientY - rect.top;
        if (!pending) {
          pending = true;
          requestAnimationFrame(() => {
            card.style.setProperty("--mx", `${mx}px`);
            card.style.setProperty("--my", `${my}px`);
            pending = false;
          });
        }
      });
    });
  }

  // 6. Synchronized live demo transfer simulation (illustrative only)
  const overallBar = document.getElementById("demo-overall-bar");
  const overallMeta = document.getElementById("demo-overall-meta");
  const file1Bar = document.getElementById("demo-file1-bar");
  const file1Wrap = document.getElementById("demo-file1-wrap");
  const file1Status = document.getElementById("demo-file1-status");
  const file2Bar = document.getElementById("demo-file2-bar");
  const file2Wrap = document.getElementById("demo-file2-wrap");
  const file2Status = document.getElementById("demo-file2-status");

  if (!overallBar || !file1Bar || !file2Bar) return;

  const CYCLE_MS = 12000;
  const FILE1_END = 0.36;
  const FILE2_END = 0.86;
  let rafId = null;
  let lastTs = null;
  let elapsed = 0.42 * CYCLE_MS;
  let lastTextUpdate = -1;

  const fmtEta = (sec) => {
    const s = Math.max(0, Math.round(sec));
    if (s >= 60) {
      const m = Math.floor(s / 60);
      const r = s % 60;
      return r > 0 ? `${m}m ${r}s left` : `${m}m left`;
    }
    return `${s}s left`;
  };

  const renderFrame = (t, forceText) => {
    const overall = Math.min(1, t / FILE2_END);
    const f1 = Math.min(1, t / FILE1_END);
    const f2 = t <= FILE1_END ? 0 : Math.min(1, (t - FILE1_END) / (FILE2_END - FILE1_END));

    overallBar.style.transform = `scaleX(${overall.toFixed(4)})`;
    overallBar.parentElement.classList.toggle("is-done", overall >= 1);
    file1Bar.style.transform = `scaleX(${f1.toFixed(4)})`;
    file1Wrap.classList.toggle("is-done", f1 >= 1);
    file2Bar.style.transform = `scaleX(${f2.toFixed(4)})`;
    file2Wrap.classList.toggle("is-done", f2 >= 1);

    const bucket = Math.floor(t * 25);
    if (!forceText && bucket === lastTextUpdate) return;
    lastTextUpdate = bucket;

    if (overall >= 1) {
      overallMeta.textContent = "Complete • 2 of 2 files";
    } else {
      const speed = (14.2 + Math.sin(t * Math.PI * 6) * 2.1).toFixed(1);
      const remainSec = (1 - overall) * 240;
      overallMeta.textContent = `${speed} MiB/s • ${fmtEta(remainSec)}`;
    }

    if (f1 >= 1) {
      file1Status.textContent = "Done ✓";
      file1Status.className = "mock-status is-done";
    } else {
      const sent = (f1 * 1.12).toFixed(2);
      file1Status.textContent = `${sent} / 1.12 GiB`;
      file1Status.className = "mock-status is-active";
    }

    if (f2 >= 1) {
      file2Status.textContent = "Done ✓";
      file2Status.className = "mock-status is-done";
    } else if (f2 > 0) {
      const sent = (f2 * 2.4).toFixed(2);
      file2Status.textContent = `${sent} / 2.40 GiB`;
      file2Status.className = "mock-status is-active";
    } else {
      file2Status.textContent = "Queued • 2.40 GiB";
      file2Status.className = "mock-status";
    }
  };

  const stopLoop = () => {
    if (rafId !== null) {
      cancelAnimationFrame(rafId);
      rafId = null;
    }
    lastTs = null;
  };

  const tick = (ts) => {
    if (document.hidden || reducedMotionQuery.matches) {
      stopLoop();
      return;
    }
    if (lastTs === null) lastTs = ts;
    elapsed = (elapsed + (ts - lastTs)) % CYCLE_MS;
    lastTs = ts;
    renderFrame(elapsed / CYCLE_MS, false);
    rafId = requestAnimationFrame(tick);
  };

  const startLoop = () => {
    stopLoop();
    if (reducedMotionQuery.matches) {
      // Static crisp mid-transfer state for reduced motion
      renderFrame(0.56, true);
      return;
    }
    if (!document.hidden) {
      rafId = requestAnimationFrame(tick);
    }
  };

  document.addEventListener("visibilitychange", () => {
    if (document.hidden) stopLoop();
    else startLoop();
  });

  if (typeof reducedMotionQuery.addEventListener === "function") {
    reducedMotionQuery.addEventListener("change", startLoop);
  }

  renderFrame(elapsed / CYCLE_MS, true);
  startLoop();
})();
