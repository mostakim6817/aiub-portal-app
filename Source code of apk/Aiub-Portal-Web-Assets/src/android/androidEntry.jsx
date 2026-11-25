// Single Android WebView entry bundle for AIUB Portal+ (excluding Auto Captcha Solver).
import './androidShim.js';
import '../content.css';
import './mobile-and-dark.css';

import '../components/shared/contentBridge.jsx';
import '../components/shared/Sidebar.jsx';
import '../components/shared/Navbar.jsx';

import '../components/home/Intro.jsx';
import '../components/home/ClassSchedule.jsx';
import '../components/home/HomeRegistration.jsx';

import '../components/content/OfferedFilters.jsx';
import '../components/content/ProfileContent.jsx';

import '../components/academic/CourseAndResults.jsx';
import '../components/academic/AcademicRegistration.jsx';
import '../components/academic/MkCurriculumn.jsx';
import '../components/academic/Financials.jsx';
import '../components/academic/DropApplication.jsx';
import '../components/academic/ExamRoutine.jsx';
import '../components/academic/OnlinePaymentHistory.jsx';

import '../components/grade/by_carriculum.jsx';
import '../components/grade/by_semester.jsx';

import '../components/credential/ChangePassword.jsx';

// Universal mobile frame safety helper for un-enhanced native portal pages & modals
(function initMobileLayoutGuards() {
  const path = window.location.pathname.toLowerCase();
  if (!path.startsWith('/student') || path.includes('/print')) return;

  const trimmedPath = path.replace(/\/+$/, '');
  const isFront =
    trimmedPath === '/student' ||
    trimmedPath === '/student/home' ||
    trimmedPath.startsWith('/student/home/index');
  document.documentElement.classList.toggle('aiub-subpage-mode', !isFront);

  // Universal slide-out drawer fallback when Sidebar.jsx is disabled or still initializing
  if (typeof window.__aiubToggleMenuDrawer !== 'function') {
    window.__aiubToggleMenuDrawer = (forceState) => {
      const sidebar = document.getElementById('navigation-bar');
      if (!sidebar || !document.body) return false;
      sidebar.classList.add('aiub-plus-sidebar');

      let shell = document.getElementById('aiub-drawer-shell');
      if (!shell) {
        shell = document.createElement('div');
        shell.id = 'aiub-drawer-shell';
        shell.className = 'aiub-drawer-shell';
        document.body.appendChild(shell);
      }
      let backdrop = document.getElementById('aiub-drawer-backdrop');
      if (!backdrop) {
        backdrop = document.createElement('div');
        backdrop.id = 'aiub-drawer-backdrop';
        backdrop.className = 'aiub-drawer-backdrop';
        backdrop.addEventListener('click', () => window.__aiubToggleMenuDrawer?.(false));
        shell.appendChild(backdrop);
      }
      if (window.innerWidth < 992 && sidebar.parentElement !== shell) {
        if (!document.getElementById('aiub-sidebar-anchor') && sidebar.parentNode) {
          const anchor = document.createElement('span');
          anchor.id = 'aiub-sidebar-anchor';
          anchor.style.display = 'none';
          sidebar.parentNode.insertBefore(anchor, sidebar);
        }
        ['hidden-xs', 'hidden-sm', 'hidden', 'collapsed', 'sidebar-offcanvas'].forEach((c) => sidebar.classList.remove(c));
        shell.appendChild(sidebar);
      }

      if (!sidebar.querySelector('.nav-profile-block, .aiub-fallback-drawer-header')) {
        const hdr = document.createElement('div');
        hdr.className = 'aiub-fallback-drawer-header';
        hdr.style.cssText = 'display:flex;align-items:center;gap:12px;padding:12px 14px;margin-bottom:10px;border-radius:10px;background:linear-gradient(135deg,#1e3a8a,#2563eb);color:#fff;font-weight:700;font-size:14px;';
        const toggleBtn = document.createElement('button');
        toggleBtn.type = 'button';
        toggleBtn.className = 'aiub-drawer-menu-toggle';
        toggleBtn.setAttribute('aria-label', 'Close navigation menu');
        toggleBtn.innerHTML =
          '<svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round"><line x1="3" y1="6" x2="21" y2="6"/><line x1="3" y1="12" x2="21" y2="12"/><line x1="3" y1="18" x2="21" y2="18"/></svg>';
        toggleBtn.style.cssText = 'width:44px;height:44px;border-radius:11px;background:rgba(255,255,255,0.16);border:1px solid rgba(255,255,255,0.28);color:#fff;display:inline-flex;align-items:center;justify-content:center;padding:0;cursor:pointer;flex-shrink:0;';
        toggleBtn.addEventListener('click', (e) => {
          e.preventDefault();
          e.stopPropagation();
          window.__aiubToggleMenuDrawer?.(false);
        });
        const label = document.createElement('span');
        label.textContent = 'Menu';
        hdr.appendChild(toggleBtn);
        hdr.appendChild(label);
        sidebar.insertBefore(hdr, sidebar.firstChild);
      }

      if (!sidebar.dataset.aiubFallbackAccBound) {
        sidebar.dataset.aiubFallbackAccBound = '1';
        sidebar.querySelectorAll('.panel-heading a').forEach((link) => {
          link.removeAttribute('data-toggle');
          link.removeAttribute('data-parent');
          link.addEventListener('click', (e) => {
            const col = link.closest('.panel')?.querySelector('.panel-collapse');
            if (!col) return;
            e.preventDefault();
            e.stopPropagation();
            const wasOpen = col.classList.contains('aiub-acc-open');
            sidebar.querySelectorAll('.panel-collapse').forEach((c) => {
              c.classList.remove('in', 'show', 'collapsing', 'aiub-acc-open');
              c.style.setProperty('display', 'none', 'important');
              c.style.setProperty('height', 'auto', 'important');
              c.style.setProperty('position', 'static', 'important');
            });
            if (!wasOpen) {
              col.classList.add('aiub-acc-open');
              col.style.setProperty('display', 'block', 'important');
              col.style.setProperty('height', 'auto', 'important');
              col.style.setProperty('position', 'static', 'important');
            }
          }, true);
        });
      }

      const currentlyOpen = sidebar.classList.contains('aiub-drawer-open');
      const shouldOpen = typeof forceState === 'boolean' ? forceState : !currentlyOpen;
      if (shouldOpen) {
        sidebar.querySelectorAll('.panel-collapse').forEach((c) => {
          c.classList.remove('in', 'show', 'collapsing', 'aiub-acc-open');
          c.style.setProperty('display', 'none', 'important');
          c.style.setProperty('height', 'auto', 'important');
          c.style.setProperty('position', 'static', 'important');
        });
      }
      sidebar.classList.toggle('aiub-drawer-open', shouldOpen);
      shell.classList.toggle('is-open', shouldOpen);
      backdrop.classList.toggle('is-open', shouldOpen);
      document.documentElement.classList.toggle('aiub-drawer-active', shouldOpen);
      sidebar.style.setProperty('display', 'block', 'important');
      if (shouldOpen) {
        sidebar.style.setProperty('visibility', 'visible', 'important');
        sidebar.style.setProperty('opacity', '1', 'important');
        sidebar.style.setProperty('transform', 'translate3d(0, 0, 0)', 'important');
        sidebar.style.setProperty('pointer-events', 'auto', 'important');
      } else {
        sidebar.style.setProperty('transform', 'translate3d(-105%, 0, 0)', 'important');
        sidebar.style.setProperty('opacity', '0', 'important');
        sidebar.style.setProperty('visibility', 'hidden', 'important');
        sidebar.style.setProperty('pointer-events', 'none', 'important');
      }
      try { window.AiubAndroidBridge?.setPullRefreshLocked?.(shouldOpen); } catch (_) {}
      try { window.AiubAndroidBridge?.setDrawerOpen?.(shouldOpen); } catch (_) {}
      return true;
    };
  }

  function cleanupHomeClutter() {
    if (!isFront) return;
    const main = document.getElementById('main-content');
    if (!main) return;
    main.querySelectorAll('.alert').forEach((alert) => {
      if (alert.classList.contains('aiub-hidden-teams-alert')) return;
      const txt = (alert.textContent || '').toLowerCase();
      const isTeams =
        txt.includes('microsoft teams') ||
        (txt.includes('user name') && txt.includes('password') && (txt.includes('one time password') || alert.querySelector('a.btn')));
      const isGenInfoWarning =
        alert.classList.contains('alert-warning') &&
        (txt.includes('general information change') ||
          txt.includes('provide your general information') ||
          txt.includes('change your general information'));
      if (isTeams || isGenInfoWarning) {
        alert.classList.add('aiub-hidden-teams-alert', 'aiub-hidden-home-item');
        alert.style.setProperty('display', 'none', 'important');
      }
    });

    main.querySelectorAll('.panel.panel-default').forEach((panel) => {
      const btns = Array.from(panel.querySelectorAll('.text-center a.btn, .text-center button'));
      if (!btns.length) return;
      let visibleCount = 0;
      btns.forEach((btn) => {
        const txt = (btn.textContent || '').toLowerCase();
        const href = (btn.getAttribute('href') || '').toLowerCase();
        const hideBtn =
          txt.includes('submit identity') ||
          txt.includes('identity information') ||
          href.includes('identity') ||
          txt.includes('covid-19') ||
          txt.includes('covid 19') ||
          txt.includes('vaccine') ||
          href.includes('vaccine');
        if (hideBtn) {
          btn.classList.add('aiub-hidden-home-item');
          btn.style.setProperty('display', 'none', 'important');
        } else if (!btn.classList.contains('aiub-hidden-home-item')) {
          visibleCount++;
        }
      });
      if (visibleCount === 0) {
        panel.classList.add('aiub-hidden-home-item');
        panel.style.setProperty('display', 'none', 'important');
      } else {
        panel.classList.remove('aiub-hidden-home-item');
        if (panel.style.display === 'none') panel.style.removeProperty('display');
      }
    });
  }

  function wrapNativeTables() {
    cleanupHomeClutter();
    const main = document.getElementById('main-content');
    if (!main) return;
    main.querySelectorAll('table').forEach((tbl) => {
      if (
        tbl.closest(
          '.aiub-native-table-scroll, .aiub-table-scroll, .aiub-finance-wrap, .aiub-payhistory-wrap, .aiub-exam-wrap, .aiub-sem-card-body, .aiub-modal-scroll, .aiub-results-box, .overflow-x-auto, .table-responsive, .grade-report, .scheduleTable, .aiub-profile-enhanced, .aiub-custom-grade-table'
        )
      ) {
        return;
      }
      if (tbl.classList.contains('footable')) return;
      const parent = tbl.parentElement;
      if (!parent) return;
      const wrap = document.createElement('div');
      wrap.className = 'aiub-native-table-scroll';
      parent.insertBefore(wrap, tbl);
      wrap.appendChild(tbl);
    });
  }

  function syncModalPullRefreshLock() {
    try {
      const hasOverlay = Boolean(
        document.querySelector('.aiub-routine-overlay, .modal.in, .modal.show, #navigation-bar.aiub-drawer-open') ||
        (document.getElementById('notifications') &&
          window.getComputedStyle(document.getElementById('notifications')).display !== 'none') ||
        (document.getElementById('aiub_custom_notices_dropdown') &&
          window.getComputedStyle(document.getElementById('aiub_custom_notices_dropdown')).display !== 'none')
      );
      window.AiubAndroidBridge?.setPullRefreshLocked?.(hasOverlay);
    } catch (_) {}
  }

  function parseCssRgb(str) {
    const m = String(str || '').match(/rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)/i);
    if (!m) return null;
    return {
      r: Math.round(Number(m[1])),
      g: Math.round(Number(m[2])),
      b: Math.round(Number(m[3])),
      a: m[4] !== undefined ? Number(m[4]) : 1,
    };
  }

  function pickDarkTone(r, g, b, labelText) {
    const t = String(labelText || '').toLowerCase().trim();
    // Semantic TSF & timetable dark palette (low-glare matte cards + refined left accent)
    if (t) {
      // Short gap / time-only chip like "10:00 -" or "12:40 -"
      if (/^\d{1,2}:\d{2}\s*[-–]?$/.test(t)) {
        return { bg: '#171e2b', fg: '#94a3b8', bd: '#263144', accent: '#475569', isCard: true };
      }
      // Project / Thesis Consultation
      if (t.includes('project') || t.includes('thesis') || t.includes('research')) {
        return { bg: '#132a20', fg: '#c7f2d9', bd: '#234d3a', accent: '#34d399', isCard: true };
      }
      // Regular Student Consultation Hours
      if (t.includes('consu') || t.includes('counsel')) {
        return { bg: '#102b2a', fg: '#b8f3eb', bd: '#1f4d4a', accent: '#2dd4bf', isCard: true };
      }
      // Admin / Office / Committee Hour
      if (t.includes('admin') || t.includes('meeting') || t.includes('office')) {
        return { bg: '#201c34', fg: '#dcd6fe', bd: '#3a325e', accent: '#a78bfa', isCard: true };
      }
      // Scheduled Lecture / Lab Course (e.g. OOP2 [T], APW [C], section brackets, TBA)
      if (/\[[a-z0-9]{1,3}\]/.test(t) || /\btba\b/.test(t) || /\b(lab|theory)\b/.test(t)) {
        return { bg: '#15253b', fg: '#dbeafe', bd: '#274060', accent: '#60a5fa', isCard: true };
      }
    }

    const max = Math.max(r, g, b);
    const min = Math.min(r, g, b);
    // Soft cream / pale yellowish tints (e.g. #fcf8e3, #fef9c3, #fefce8, lightyellow)
    if (r >= 215 && g >= 205 && b <= g - 10 && r - b >= 14 && Math.abs(r - g) <= 32) {
      return { bg: '#2c2614', fg: '#fde68a', bd: '#4a3f1d' };
    }
    if (max - min < 26) {
      return { bg: '#18202e', fg: '#e7ecf3', bd: '#283447' };
    }
    if (r >= 175 && g >= 145 && b <= 165 && r - b >= 45) {
      if (g < r * 0.72) return { bg: '#301d13', fg: '#fed7aa', bd: '#57331e', accent: '#fb923c', isCard: true };
      return { bg: '#292012', fg: '#fde68a', bd: '#4a391c', accent: '#f59e0b', isCard: true };
    }
    if (g >= r && g >= b) {
      return { bg: '#132a20', fg: '#c7f2d9', bd: '#234d3a', accent: '#34d399', isCard: true };
    }
    if (b >= r && b >= g - 15) {
      if (r > g + 20 && r > 105) return { bg: '#201c34', fg: '#dcd6fe', bd: '#3a325e', accent: '#a78bfa', isCard: true };
      return { bg: '#15253b', fg: '#dbeafe', bd: '#274060', accent: '#60a5fa', isCard: true };
    }
    if (r > g && r > b) {
      if (b > g + 25) return { bg: '#271936', fg: '#f3d0fe', bd: '#4a2b66', accent: '#e879f9', isCard: true };
      return { bg: '#2f1820', fg: '#fecdd3', bd: '#542936', accent: '#fb7185', isCard: true };
    }
    return { bg: '#18202e', fg: '#e7ecf3', bd: '#283447' };
  }

  function isTsfWorkingHourBox(el, cs, bg, hasExplicitBg) {
    if (!el || el.nodeType !== 1) return false;
    if (
      el.matches(
        'html, body, #main-content, #wrapper, .panel, .panel-body, .panel-heading, .panel-footer, ' +
          '.well, .row, .container, .container-fluid, .modal, .modal-dialog, .modal-content, .modal-body, ' +
          '.fc, .fc-toolbar, .fc-view-container, .fc-view, .fc-head, .fc-body, ' +
          '.fc-time-grid-container, .fc-time-grid, .fc-day-grid, .fc-slats, .fc-content-skeleton, ' +
          '.fc-bgevent-skeleton, .fc-highlight-skeleton, .fc-event-container, ' +
          '.fc-today, .ui-state-highlight, .fc-bgevent, .fc-nonbusiness, .fc-highlight, ' +
          '.fc-axis, .fc-widget-header, .fc-day, .fc-day-header, .fc-widget-content, ' +
          'table, thead, tbody, tfoot, tr, th'
      )
    ) {
      return false;
    }
    // Preserve exact website / Light Mode colors ONLY on actual calendar event boxes
    if (
      el.closest(
        '.fc-event, .fc-time-grid-event, .fc-v-event, .fc-h-event, ' +
          '[class*="calendar_default_event"], [class*="dhx_cal_event"]'
      )
    ) {
      return true;
    }
    // Never preserve layout wrappers or FullCalendar background layers
    if (el.classList.contains('fc-bg')) return false;
    if (el.querySelector('table, .fc-view, .fc-time-grid, .panel, .modal-content')) return false;

    const hasBg = Boolean(bg && bg.a >= 0.2);
    if (!hasBg && !hasExplicitBg) return false;
    // Reject white, light grey, and pale cream (#fcf8e3) — only preserve genuinely colored leaf schedule boxes
    if (bg && bg.r >= 225 && bg.g >= 225 && bg.b >= 205) return false;

    const inTimetable = Boolean(
      el.closest('.fc-time-grid, .fc-day-grid') ||
        (() => {
          const tbl = el.closest('table');
          if (!tbl) return false;
          const tt = (tbl.textContent || '').toLowerCase();
          return (tt.includes('8am') || tt.includes('10am')) && tt.includes('sun') && tt.includes('mon');
        })()
    );
    if (!inTimetable) return false;
    const sat = bg ? Math.max(bg.r, bg.g, bg.b) - Math.min(bg.r, bg.g, bg.b) : 0;
    return sat > 30 || cs.position === 'absolute';
  }

  function harmonizeNativeDarkColors() {
    try {
      const isDark = document.documentElement.classList.contains('apdm-dark');
      if (!isDark) {
        document.querySelectorAll('[data-aiub-dark-tone="1"], [data-aiub-dark-border="1"]').forEach((el) => {
          if (el.dataset.aiubOrigStyle !== undefined) {
            el.style.cssText = el.dataset.aiubOrigStyle;
            delete el.dataset.aiubOrigStyle;
          }
          delete el.dataset.aiubDarkTone;
          delete el.dataset.aiubDarkBorder;
        });
        document.querySelectorAll('[data-aiub-light-fg-restored="1"]').forEach((el) => {
          if (el.dataset.aiubOrigStyle !== undefined) {
            el.style.cssText = el.dataset.aiubOrigStyle;
            delete el.dataset.aiubOrigStyle;
          }
          delete el.dataset.aiubLightFgRestored;
        });
        document.querySelectorAll('[data-aiub-preserve-color]').forEach((el) => {
          el.removeAttribute('data-aiub-preserve-color');
        });
        return;
      }

      const scope = document.body || document.getElementById('main-content');
      if (!scope) return;
      const skipClosest =
        '.aiub-plus-navbar, .aiub-plus-sidebar, #aiub-drawer-shell, #aiub-filter-root, .aiub-routine-modal, ' +
        '.aiub-course-results-card, .aiub-schedule-day, .aiub-homereg-card, .aiub-cur-header, ' +
        '.aiub-sem-card, .aiub-custom-grade-table, .aiub-finance-wrap, .aiub-payhistory-wrap, ' +
        '.aiub-exam-wrap, .aiub-drop-wrap, #aiub-intro-root, .aiub-intro-alert, .aiub-intro-panel, ' +
        '.modal-backdrop, #backOpacity';

      scope.querySelectorAll('table, tr, td, th, div, span, p, li, a, label').forEach((el) => {
        if (el.closest('[data-aiub-preserve-color="1"]')) return;
        if (el.closest(skipClosest)) return;
        if (el.classList.contains('btn') || el.classList.contains('label') || el.classList.contains('badge')) return;
        if (el.tagName === 'INPUT' || el.tagName === 'SELECT' || el.tagName === 'TEXTAREA') return;

        const hasExplicitBg = Boolean(el.style.backgroundColor || el.style.background || el.getAttribute('bgcolor'));
        const cs = window.getComputedStyle(el);
        const bg = parseCssRgb(cs.backgroundColor);
        const fg = parseCssRgb(cs.color);

        // Preserve original website / light-mode colors on TSF / working-hour boxes
        if (isTsfWorkingHourBox(el, cs, bg, hasExplicitBg)) {
          if (el.dataset.aiubDarkTone === '1' && el.dataset.aiubOrigStyle !== undefined) {
            el.style.cssText = el.dataset.aiubOrigStyle;
            delete el.dataset.aiubOrigStyle;
            delete el.dataset.aiubDarkTone;
          }
          el.setAttribute('data-aiub-preserve-color', '1');
          const boxBg = bg || parseCssRgb(window.getComputedStyle(el).backgroundColor);
          const boxFg = fg || parseCssRgb(window.getComputedStyle(el).color);
          if (boxBg && boxBg.a >= 0.2 && boxFg) {
            const boxLum = (0.299 * boxBg.r + 0.587 * boxBg.g + 0.114 * boxBg.b) / 255;
            if (
              boxLum > 0.62 &&
              boxFg.r === 231 &&
              boxFg.g === 236 &&
              boxFg.b === 243 &&
              !el.style.color &&
              el.dataset.aiubLightFgRestored !== '1'
            ) {
              el.dataset.aiubOrigStyle = el.getAttribute('style') || '';
              el.dataset.aiubLightFgRestored = '1';
              el.style.setProperty('color', '#364347', 'important');
            }
          }
          return;
        }

        if (el.dataset.aiubDarkTone === '1') return;

        const isTodayHighlight = el.matches('.fc-today, .ui-state-highlight, .fc-bgevent');
        const insideTonedCard = Boolean(el.parentElement && el.parentElement.closest('[data-aiub-dark-tone="1"]'));

        if (!isTodayHighlight && bg && bg.a >= 0.25) {
          const lum = (0.299 * bg.r + 0.587 * bg.g + 0.114 * bg.b) / 255;
          const sat = Math.max(bg.r, bg.g, bg.b) - Math.min(bg.r, bg.g, bg.b);
          if (lum > 0.36 || (hasExplicitBg && sat > 45)) {
            if (insideTonedCard) {
              el.dataset.aiubOrigStyle = el.getAttribute('style') || '';
              el.dataset.aiubDarkTone = '1';
              el.style.setProperty('background', 'transparent', 'important');
              el.style.setProperty('background-color', 'transparent', 'important');
              el.style.setProperty('color', 'inherit', 'important');
              el.style.setProperty('border-color', 'transparent', 'important');
              return;
            }
            const labelText = el.tagName === 'TABLE' || el.tagName === 'TR' ? '' : (el.textContent || '');
            const tone = pickDarkTone(bg.r, bg.g, bg.b, labelText);
            el.dataset.aiubOrigStyle = el.getAttribute('style') || '';
            el.dataset.aiubDarkTone = '1';
            el.style.setProperty('background', tone.bg, 'important');
            el.style.setProperty('background-color', tone.bg, 'important');
            el.style.setProperty('color', tone.fg, 'important');
            el.style.setProperty('border-color', tone.bd, 'important');
            if (tone.isCard && tone.accent && el.tagName !== 'TABLE' && el.tagName !== 'TR') {
              el.style.setProperty('border-left', `3px solid ${tone.accent}`, 'important');
              el.style.setProperty('border-radius', '5px', 'important');
              el.style.setProperty('box-shadow', '0 1px 3px rgba(0, 0, 0, 0.28)', 'important');
            }
            return;
          }
        }

        // Soften bright white/light-grey inline border lines (e.g., TSF timetable gridlines)
        let softenedBorder = false;
        const borderSides = [
          ['borderTopColor', 'border-top-color', 'borderTopWidth'],
          ['borderRightColor', 'border-right-color', 'borderRightWidth'],
          ['borderBottomColor', 'border-bottom-color', 'borderBottomWidth'],
          ['borderLeftColor', 'border-left-color', 'borderLeftWidth'],
        ];
        borderSides.forEach(([prop, cssProp, widthProp]) => {
          const w = parseFloat(cs[widthProp] || '0');
          if (!w || w <= 0) return;
          const bc = parseCssRgb(cs[prop]);
          if (bc && bc.a >= 0.25) {
            const bLum = (0.299 * bc.r + 0.587 * bc.g + 0.114 * bc.b) / 255;
            if (bLum > 0.35 || (bc.r < 35 && bc.g < 35 && bc.b < 35)) {
              if (!softenedBorder) {
                if (el.dataset.aiubOrigStyle === undefined) {
                  el.dataset.aiubOrigStyle = el.getAttribute('style') || '';
                }
                el.dataset.aiubDarkBorder = '1';
                softenedBorder = true;
              }
              el.style.setProperty(cssProp, '#202a3b', 'important');
            }
          }
        });

        if (fg && fg.a >= 0.3) {
          const fgLum = (0.299 * fg.r + 0.587 * fg.g + 0.114 * fg.b) / 255;
          if (fgLum < 0.32 && (!bg || bg.a < 0.25 || ((0.299 * bg.r + 0.587 * bg.g + 0.114 * bg.b) / 255) < 0.36)) {
            if (!softenedBorder && el.dataset.aiubOrigStyle === undefined) {
              el.dataset.aiubOrigStyle = el.getAttribute('style') || '';
            }
            el.dataset.aiubDarkBorder = '1';
            el.style.setProperty('color', '#e7ecf3', 'important');
          }
        }
      });
    } catch (_) {}
  }

  window.__aiubRefreshDarkColors = harmonizeNativeDarkColors;

  function startGuards() {
    wrapNativeTables();
    harmonizeNativeDarkColors();
    syncModalPullRefreshLock();
    if (!window.__aiubWebHapticBound) {
      window.__aiubWebHapticBound = true;
      document.addEventListener('click', (e) => {
        const target = e.target?.closest?.('button, a.btn, .aiub-pill-btn, .list-group-item, .nav-tabs > li > a, .aiub-unified-menu-btn, .aiub-drawer-menu-toggle');
        if (!target) return;
        try { window.AiubAndroidBridge?.triggerHaptic?.('tick'); } catch (_) {}
      }, true);
    }
    if (!document.body) return;
    let timer = null;
    let needsTableScan = false;
    let darkCheckPending = false;
    const obs = new MutationObserver((mutations) => {
      if (mutations.some((m) => m.type === 'childList' && m.addedNodes.length > 0)) {
        needsTableScan = true;
        darkCheckPending = true;
      } else if (mutations.some((m) => m.type === 'attributes' && m.target === document.documentElement)) {
        darkCheckPending = true;
      }
      if (timer) clearTimeout(timer);
      timer = setTimeout(() => {
        if (needsTableScan) {
          needsTableScan = false;
          wrapNativeTables();
        }
        if (darkCheckPending) {
          darkCheckPending = false;
          harmonizeNativeDarkColors();
        }
        syncModalPullRefreshLock();
      }, 120);
    });
    obs.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'style'] });
    obs.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', startGuards, { once: true });
  } else {
    startGuards();
  }
})();

window.__aiubPlusEntryLoaded = true;
