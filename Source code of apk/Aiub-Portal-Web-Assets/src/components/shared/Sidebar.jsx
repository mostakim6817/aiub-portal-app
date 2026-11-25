(function () {
  if (window.__aiubSidebarEnhanced) return;
  const p = window.location.pathname.toLowerCase();
  if (!p.startsWith('/student') || p.includes('/print')) return;
  window.__aiubSidebarEnhanced = true;

  function escHtml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  function titleCase(str) {
    return str.toLowerCase().replace(/\b\w/g, (c) => c.toUpperCase());
  }

  function getStudentName() {
    const el = document.querySelector('.navbar-text .navbar-link small') ||
               document.querySelector('.navbar-text .navbar-link');
    if (!el) return '';
    const raw = el.textContent.trim();
    const parts = raw.split(',').map((s) => s.trim());
    if (parts.length >= 2) return titleCase(parts[1]) + ' ' + titleCase(parts[0]);
    return titleCase(raw);
  }

  // ── Tailwind CSS Conversion: Sidebar styles now use Tailwind utilities ──────────
  // This function was used to load external CSS file
  // All styles have been converted to Tailwind classes and inline styles
  // CSS file is no longer needed
  /*
  function loadCSS() {
    if (document.getElementById('aiub-sidebar-style')) return;
    const link = document.createElement('link');
    link.id = 'aiub-sidebar-style';
    link.rel = 'stylesheet';
    link.href = chrome.runtime.getURL('Shared/Sidebar.css');
    document.head.appendChild(link);
  }
  */

    function cleanup() {
    const styleEl = document.getElementById('aiub-sidebar-style');
    if (styleEl) styleEl.remove();

    const sidebar = document.getElementById('navigation-bar');
    const anchor = document.getElementById('aiub-sidebar-anchor');
    const shell = document.getElementById('aiub-drawer-shell');
    if (sidebar && anchor && anchor.parentNode) {
      if (sidebar.dataset.aiubHiddenClasses) {
        sidebar.dataset.aiubHiddenClasses.split(/\s+/).filter(Boolean).forEach((c) => sidebar.classList.add(c));
        delete sidebar.dataset.aiubHiddenClasses;
      }
      anchor.parentNode.insertBefore(sidebar, anchor);
      anchor.remove();
    }
    if (shell) shell.remove();
    const backdrop = document.getElementById('aiub-drawer-backdrop');
    if (backdrop) backdrop.remove();
    document.documentElement.classList.remove('aiub-drawer-active');
    try { window.AiubAndroidBridge?.setDrawerOpen?.(false); } catch (_) {}

    if (!sidebar) return;

    sidebar.querySelectorAll('.nav-profile-block, .nav-section-divider, .aiub-graph-nav-item, .aiub-sidebar-toggle-pill, .aiub-drawer-close-btn, .aiub-drawer-menu-toggle').forEach((el) => el.remove());
    sidebar.classList.remove('aiub-sidebar-collapsed', 'aiub-plus-sidebar', 'aiub-drawer-open');
    sidebar.style.cssText = '';

    sidebar.querySelectorAll('.aiub-active-item').forEach((a) => {
      a.classList.remove('active', 'aiub-active-item');
    });

    sidebar.querySelectorAll('.aiub-open-collapse').forEach((collapse) => {
      collapse.classList.remove('in', 'aiub-open-collapse');
    });

    sidebar.querySelectorAll('.aiub-expanded-trigger').forEach((trigger) => {
      trigger.classList.remove('aria-expanded-true', 'aiub-expanded-trigger');
      trigger.setAttribute('aria-expanded', 'false');
    });
  }

  function enhance() {
    const sidebar = document.getElementById('navigation-bar');
    if (!sidebar) return;
    
    const name = getStudentName();
    const idEl = document.querySelector('.navbar-text .navbar-link small');
    const rawId = idEl ? idEl.textContent.trim() : '';
    const idMatch = rawId.match(/(\d{2}-\d{5}-\d+)/);
    const studentId = idMatch ? idMatch[1] : '';

    sidebar.classList.add('aiub-plus-sidebar');
    sidebar.style.cssText = 'padding-top: 4px;';

    const syncHeadingVisual = (link, isExpanded) => {
      if (!link) return;
      link.setAttribute('aria-expanded', isExpanded ? 'true' : 'false');
      link.style.background = isExpanded ? 'var(--aiub-expanded-bg)' : 'transparent';
      link.style.color = isExpanded ? 'var(--aiub-heading)' : 'var(--aiub-text-sub)';
      link.classList.toggle('aria-expanded-true', isExpanded);
      link.classList.toggle('aiub-expanded-trigger', isExpanded);
      const fa = link.querySelector('.fa, .glyphicon');
      if (fa) fa.style.color = isExpanded ? 'var(--aiub-pill-icon)' : 'var(--aiub-text-muted)';
      const caret = link.querySelector('.fa-caret-down');
      if (caret) {
        caret.style.color = isExpanded ? 'var(--aiub-pill-icon)' : 'var(--aiub-text-muted)';
        caret.style.transform = isExpanded ? 'rotate(180deg)' : 'rotate(0deg)';
      }
    };

    const collapseAllPanels = () => {
      sidebar.querySelectorAll('.panel').forEach((panel) => {
        const trig = panel.querySelector('.panel-heading a');
        const col = panel.querySelector('.panel-collapse');
        if (trig) syncHeadingVisual(trig, false);
        if (col) {
          col.classList.remove('in', 'show', 'collapsing', 'aiub-acc-open');
          col.style.setProperty('display', 'none', 'important');
          col.style.setProperty('height', 'auto', 'important');
          col.style.setProperty('max-height', 'none', 'important');
          col.style.setProperty('position', 'static', 'important');
          col.style.setProperty('overflow', 'visible', 'important');
        }
      });
    };

    const panelGroup = sidebar.querySelector('.panel-group');
    if (panelGroup) {
      panelGroup.classList.add('aiub-plus-sidebar-group');
      panelGroup.style.cssText = `
        margin-bottom: 0 !important;
        border-radius: 12px !important;
        overflow: hidden !important;
        border: 1px solid var(--aiub-glass-border) !important;
        box-shadow: 0 4px 6px -1px rgba(0, 0, 0, 0.1), 0 2px 4px -1px rgba(0, 0, 0, 0.06) !important;
        background: var(--aiub-nav-bg) !important;
      `;

      panelGroup.querySelectorAll('.panel').forEach((panel, idx) => {
        panel.style.cssText = `
          display: block !important;
          position: relative !important;
          height: auto !important;
          min-height: 0 !important;
          overflow: visible !important;
          border: none !important;
          border-radius: 0 !important;
          box-shadow: none !important;
          margin-bottom: 0 !important;
          background: transparent !important;
          border-bottom: ${idx === panelGroup.children.length - 1 ? 'none' : '1px solid var(--aiub-divider)'} !important;
        `;

        const collapse = panel.querySelector('.panel-collapse');
        if (collapse) {
          collapse.classList.remove('in', 'show', 'collapsing', 'aiub-acc-open');
          collapse.style.cssText = 'border: none !important; background: transparent !important; display: none !important; height: auto !important; max-height: none !important; position: static !important; overflow: visible !important;';
          const collapseDiv = collapse.querySelector('div');
          if (collapseDiv) {
            collapseDiv.style.cssText = 'padding: 4px 8px 8px 8px !important; position: static !important; height: auto !important;';
          }
        }

        const heading = panel.querySelector('.panel-heading');
        if (heading) {
          heading.style.cssText = 'display: block !important; position: relative !important; z-index: 2 !important; background: transparent !important; border: none !important; padding: 0 !important;';
          const title = heading.querySelector('.panel-title');
          if (title) title.style.fontSize = '13px !important';

          const link = heading.querySelector('a');
          if (link) {
            // Strip Bootstrap collapse attributes so jQuery collapse never injects height:0 .collapsing overlaps
            link.removeAttribute('data-toggle');
            link.removeAttribute('data-parent');
            link.style.cssText = `
              display: flex !important;
              align-items: center !important;
              gap: 10px !important;
              padding: 12px 14px !important;
              font-size: 12.5px !important;
              font-weight: 600 !important;
              color: var(--aiub-text-sub) !important;
              text-decoration: none !important;
              border-radius: 0 !important;
              transition: background 0.2s ease, color 0.2s ease !important;
              background: transparent !important;
              position: relative !important;
              cursor: pointer !important;
            `;

            const icon = link.querySelector('.fa, .glyphicon');
            if (icon) {
              icon.style.cssText = `
                font-size: 12px !important;
                color: var(--aiub-text-muted) !important;
                width: 16px !important;
                text-align: center !important;
                flex-shrink: 0 !important;
                transition: color 0.2s ease !important;
              `;
            }

            const caret = link.querySelector('.fa-caret-down');
            if (caret) {
              caret.style.cssText = `
                margin-left: auto !important;
                font-size: 10px !important;
                color: var(--aiub-text-muted) !important;
                transition: transform 0.2s ease, color 0.2s ease !important;
                width: auto !important;
                flex-shrink: 0 !important;
              `;
            }

            syncHeadingVisual(link, false);

            if (!link.dataset.aiubAccBound) {
              link.dataset.aiubAccBound = '1';
              link.addEventListener('click', (e) => {
                if (collapse) {
                  e.preventDefault();
                  e.stopPropagation();
                  if (typeof e.stopImmediatePropagation === 'function') e.stopImmediatePropagation();
                  try { window.AiubAndroidBridge?.triggerHaptic?.('tick'); } catch (_) {}
                  const wasOpen = collapse.classList.contains('aiub-acc-open');
                  collapseAllPanels();
                  if (!wasOpen) {
                    collapse.classList.add('aiub-acc-open');
                    collapse.style.setProperty('display', 'block', 'important');
                    collapse.style.setProperty('height', 'auto', 'important');
                    collapse.style.setProperty('max-height', 'none', 'important');
                    collapse.style.setProperty('position', 'static', 'important');
                    collapse.style.setProperty('overflow', 'visible', 'important');
                    syncHeadingVisual(link, true);
                  }
                }
              }, true);
            }
          }
        }
      });
    }

    // Style .list-group-item with Tailwind 
    sidebar.querySelectorAll('.list-group-item').forEach((item) => {
      item.style.cssText = `
        border: none !important;
        border-radius: 6px !important;
        background: transparent !important;
        padding: 9px 12px !important;
        font-size: 12px !important;
        font-weight: 500 !important;
        color: var(--aiub-text-muted) !important;
        display: flex !important;
        align-items: center !important;
        gap: 8px !important;
        transition: all 0.15s cubic-bezier(0.4, 0, 0.2, 1) !important;
        text-decoration: none !important;
        line-height: 1.3 !important;
        margin: 0 !important;
        position: relative !important;
      `;

      // Hover state 
      item.addEventListener('mouseenter', function () {
        if (!this.classList.contains('active')) {
          this.style.color = 'var(--aiub-heading)';
          const glyphicon = this.querySelector('.glyphicon');
          if (glyphicon) glyphicon.style.color = 'var(--aiub-pill-icon)';
        }
      });

      item.addEventListener('mouseleave', function () {
        if (!this.classList.contains('active')) {
          this.style.color = 'var(--aiub-text-muted)';
          const glyphicon = this.querySelector('.glyphicon');
          if (glyphicon) glyphicon.style.color = 'var(--aiub-text-muted)';
        }
      });

      // Style glyphicon 
      const glyphicon = item.querySelector('.glyphicon');
      if (glyphicon) {
        glyphicon.style.cssText = `
          font-size: 11px !important;
          color: var(--aiub-text-muted) !important;
          flex-shrink: 0 !important;
          width: 14px !important;
          text-align: center !important;
          transition: color 0.15s ease !important;
        `;
      }
    });

    // ── Create or style profile block with left 3-line toggle & right-shifted crest/name ──────────
    if (!sidebar.querySelector('.nav-profile-block')) {
      const displayName = name || 'Student Portal';
      const profileDiv = document.createElement('div');
      profileDiv.className = 'nav-profile-block';
      profileDiv.style.cssText = `
        background: linear-gradient(135deg, #1e3a8a 0%, #2563eb 100%) !important;
        border-radius: 10px !important;
        padding: 12px 14px !important;
        margin-bottom: 12px !important;
        color: #fff !important;
        box-shadow: 0 4px 12px rgba(37, 99, 235, 0.25) !important;
        position: relative !important;
        overflow: hidden !important;
        display: flex !important;
        align-items: center !important;
        gap: 12px !important;
      `;

      // Left 3-line menu toggle button (keeps ☰ visible at the left edge to toggle menu closed)
      const menuToggleBtn = document.createElement('button');
      menuToggleBtn.type = 'button';
      menuToggleBtn.className = 'aiub-drawer-menu-toggle';
      menuToggleBtn.setAttribute('aria-label', 'Close navigation menu');
      menuToggleBtn.innerHTML =
        '<svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round"><line x1="3" y1="6" x2="21" y2="6"/><line x1="3" y1="12" x2="21" y2="12"/><line x1="3" y1="18" x2="21" y2="18"/></svg>';
      menuToggleBtn.style.cssText = `
        width: 44px !important;
        height: 44px !important;
        border-radius: 11px !important;
        background: rgba(255, 255, 255, 0.16) !important;
        border: 1px solid rgba(255, 255, 255, 0.28) !important;
        color: #ffffff !important;
        display: inline-flex !important;
        align-items: center !important;
        justify-content: center !important;
        padding: 0 !important;
        margin: 0 !important;
        cursor: pointer !important;
        flex-shrink: 0 !important;
        outline: none !important;
        -webkit-tap-highlight-color: transparent !important;
      `;
      profileDiv.appendChild(menuToggleBtn);

      // AIUB Logo (shifted neatly to the right beside the 3-line toggle)
      const logoImg = document.createElement('img');
      logoImg.src = chrome.runtime.getURL('logo/aiub_crest.png');
      logoImg.alt = 'AIUB';
      logoImg.style.cssText = `
        width: 34px !important;
        height: 34px !important;
        border-radius: 50% !important;
        border: 2px solid rgba(255,255,255,0.35) !important;
        object-fit: contain !important;
        background: rgba(255,255,255,0.12) !important;
        flex-shrink: 0 !important;
      `;
      profileDiv.appendChild(logoImg);

      const textWrap = document.createElement('div');
      textWrap.style.cssText = 'min-width: 0 !important; flex: 1 !important;';

      const nameDiv = document.createElement('div');
      nameDiv.className = 'nav-profile-name';
      nameDiv.style.cssText = `
        font-size: 13px !important;
        font-weight: 700 !important;
        color: #fff !important;
        margin: 0 !important;
        white-space: nowrap !important;
        overflow: hidden !important;
        text-overflow: ellipsis !important;
        line-height: 1.3 !important;
        position: relative !important;
        z-index: 1 !important;
        letter-spacing: -0.2px !important;
      `;
      nameDiv.textContent = displayName;
      textWrap.appendChild(nameDiv);

      if (studentId) {
        const idDiv = document.createElement('div');
        idDiv.className = 'nav-profile-id';
        idDiv.style.cssText = `
          font-size: 11px !important;
          color: rgba(255, 255, 255, 0.78) !important;
          font-weight: 500 !important;
          margin-top: 2px !important;
          letter-spacing: 0.4px !important;
          position: relative !important;
          z-index: 1 !important;
        `;
        idDiv.textContent = studentId;
        textWrap.appendChild(idDiv);
      }

      profileDiv.appendChild(textWrap);

      let shell = document.getElementById('aiub-drawer-shell');
      if (!shell && document.body) {
        shell = document.createElement('div');
        shell.id = 'aiub-drawer-shell';
        shell.className = 'aiub-drawer-shell';
        document.body.appendChild(shell);
      }

      let backdrop = document.getElementById('aiub-drawer-backdrop');
      if (!backdrop && (shell || document.body)) {
        backdrop = document.createElement('div');
        backdrop.id = 'aiub-drawer-backdrop';
        backdrop.className = 'aiub-drawer-backdrop';
        (shell || document.body).appendChild(backdrop);
      }

      const mountDrawerLocation = () => {
        if (!shell) return;
        if (window.innerWidth < 992) {
          if (sidebar.parentElement !== shell) {
            if (!document.getElementById('aiub-sidebar-anchor') && sidebar.parentNode) {
              const anchor = document.createElement('span');
              anchor.id = 'aiub-sidebar-anchor';
              anchor.style.display = 'none';
              sidebar.parentNode.insertBefore(anchor, sidebar);
            }
            const hiddenCls = ['hidden-xs', 'hidden-sm', 'hidden', 'collapsed', 'sidebar-offcanvas']
              .filter((c) => sidebar.classList.contains(c));
            if (hiddenCls.length) {
              sidebar.dataset.aiubHiddenClasses = hiddenCls.join(' ');
              hiddenCls.forEach((c) => sidebar.classList.remove(c));
            }
            shell.appendChild(sidebar);
          }
        } else {
          const anchor = document.getElementById('aiub-sidebar-anchor');
          if (anchor && anchor.parentNode && sidebar.parentElement === shell) {
            if (sidebar.dataset.aiubHiddenClasses) {
              sidebar.dataset.aiubHiddenClasses.split(/\s+/).filter(Boolean).forEach((c) => sidebar.classList.add(c));
              delete sidebar.dataset.aiubHiddenClasses;
            }
            anchor.parentNode.insertBefore(sidebar, anchor);
            sidebar.style.removeProperty('transform');
            sidebar.style.removeProperty('opacity');
            sidebar.style.removeProperty('visibility');
            sidebar.style.removeProperty('pointer-events');
            sidebar.style.removeProperty('position');
            sidebar.style.removeProperty('display');
          }
        }
      };

      // Keep header non-reloading on tap (avoid unintended page refresh from drawer header)
      const setDrawerOpen = (open) => {
        mountDrawerLocation();
        const shouldOpen = Boolean(open);
        sidebar.classList.remove('aiub-sidebar-collapsed', 'hidden-xs', 'hidden-sm', 'hidden', 'collapsed');
        sidebar.classList.toggle('aiub-drawer-open', shouldOpen);
        if (shell) shell.classList.toggle('is-open', shouldOpen);
        if (backdrop) backdrop.classList.toggle('is-open', shouldOpen);
        document.documentElement.classList.toggle('aiub-drawer-active', shouldOpen);

        if (window.innerWidth < 992) {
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
        }

        if (shouldOpen) {
          const notiPanel = document.getElementById('notifications');
          if (notiPanel) notiPanel.style.display = 'none';
          const customDd = document.getElementById('aiub_custom_notices_dropdown');
          if (customDd) customDd.style.display = 'none';
          // Always start menu with all sections collapsed; expand only when user clicks
          collapseAllPanels();
        }
        try { window.AiubAndroidBridge?.setPullRefreshLocked?.(shouldOpen); } catch (_) {}
        try { window.AiubAndroidBridge?.setDrawerOpen?.(shouldOpen); } catch (_) {}
      };

      mountDrawerLocation();
      window.addEventListener('resize', () => {
        if (window.innerWidth >= 992) setDrawerOpen(false);
        else mountDrawerLocation();
      });

      window.__aiubToggleMenuDrawer = (forceState) => {
        mountDrawerLocation();
        const currentlyOpen = sidebar.classList.contains('aiub-drawer-open');
        setDrawerOpen(typeof forceState === 'boolean' ? forceState : !currentlyOpen);
        return true;
      };

      menuToggleBtn.addEventListener('click', (e) => {
        e.preventDefault();
        e.stopPropagation();
        try { window.AiubAndroidBridge?.triggerHaptic?.('tick'); } catch (_) {}
        setDrawerOpen(false);
      });

      if (backdrop) {
        backdrop.addEventListener('click', () => {
          try { window.AiubAndroidBridge?.triggerHaptic?.('tick'); } catch (_) {}
          setDrawerOpen(false);
        });
      }

      // Redirect any portal offcanvas button clicks to our clean slide-out drawer
      document.querySelectorAll('[data-toggle="offcanvas"]').forEach((btn) => {
        if (btn.dataset.aiubBound) return;
        btn.dataset.aiubBound = '1';
        btn.addEventListener('click', (e) => {
          if (window.innerWidth >= 992) return;
          e.preventDefault();
          e.stopPropagation();
          window.__aiubToggleMenuDrawer?.();
        }, true);
      });

      sidebar.querySelectorAll('.list-group-item').forEach((item) => {
        item.addEventListener('click', () => {
          if (window.innerWidth < 992) setDrawerOpen(false);
        });
      });

      sidebar.insertBefore(profileDiv, sidebar.firstChild);
    }

    // Mark active item 
    const path = window.location.pathname;
    sidebar.querySelectorAll('.list-group-item').forEach((a) => {
      try {
        const href = new URL(a.href).pathname;
        if (path.startsWith(href) && href !== '/Student') {
          a.classList.add('active', 'aiub-active-item');
          a.style.background = 'linear-gradient(135deg, #2563eb 0%, #1d4ed8 100%) !important';
          a.style.color = '#fff !important';
          a.style.fontWeight = '600 !important';
          a.style.outline = 'none !important';
          a.style.boxShadow = '0 2px 8px rgba(37, 99, 235, 0.3) !important';
          const glyphicon = a.querySelector('.glyphicon');
          if (glyphicon) glyphicon.style.color = 'rgba(255, 255, 255, 0.85) !important';
        }
      } catch (_) {}
    });

    // Add section dividers 
    sidebar.querySelectorAll('.panel-group > .panel + .panel').forEach((panel) => {
      const prev = panel.previousElementSibling;
      if (!prev || !prev.classList || !prev.classList.contains('nav-section-divider')) {
        const divider = document.createElement('div');
        divider.className = 'nav-section-divider';
        divider.style.cssText = 'height: 6px !important; background: transparent !important; margin: 6px 0 !important;';
        panel.parentNode.insertBefore(divider, panel);
      }
    });
  }

  let attempts = 0;
  function tryEnhance() {
    if (document.getElementById('navigation-bar')) enhance();
    else if (++attempts < 40) setTimeout(tryEnhance, 150);
  }

  window.__aiubEnsureSidebarEnhanced = () => {
    const sb = document.getElementById('navigation-bar');
    if (sb && !sb.querySelector('.nav-profile-block')) {
      enhance();
    }
  };

  function applyEnabledState(enabled) {
    if (!enabled) {
      cleanup();
      return;
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', tryEnhance, { once: true });
    } else {
      tryEnhance();
    }
  }

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    const isEnabled = Boolean(r && r.extensionEnabled && r.featureToggles?.generalUI !== false);
    applyEnabledState(isEnabled);
  });

  chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== 'sync' || (!changes.extensionEnabled && !changes.featureToggles)) return;
    chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
      const enabled = Boolean(r && r.extensionEnabled && r.featureToggles?.generalUI !== false);
      applyEnabledState(enabled);
    });
  });
})();
