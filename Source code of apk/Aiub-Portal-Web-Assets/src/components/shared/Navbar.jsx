import {
  scrapeNotices,
  loadCachedNotices,
  loadNoticeState,
  computeNoticeMetrics,
  markNoticeRead,
  markAllNoticesRead,
  clearNoticesFromPanel,
  syncBadgeToAndroid,
} from '../../utils/notices';

const AIUB_NOTICES_URL = 'https://www.aiub.edu/category/notices';

function isFrontPagePath(pathname) {
  const lp = String(pathname || '').toLowerCase().replace(/\/+$/, '');
  return lp === '/student' || lp === '/student/home' || lp.startsWith('/student/home/index');
}

function escText(str) {
  return String(str ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

(function () {
  if (window.__aiubNavbarEnhanced) return;
  const p = window.location.pathname.toLowerCase();
  if (!p.startsWith('/student') || p.includes('/print')) return;

  if (!isFrontPagePath(p)) {
    document.documentElement.classList.add('aiub-subpage-mode');
  } else {
    document.documentElement.classList.remove('aiub-subpage-mode');
  }

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    if (!r.extensionEnabled || r.featureToggles?.['generalUI'] === false) return;

    let attempts = 0;
    function tryEnhance() {
      const topbar = document.querySelector('.topbar-container');
      if (!topbar) { if (++attempts < 40) setTimeout(tryEnhance, 200); return; }
      if (window.__aiubNavbarEnhanced) return;
      window.__aiubNavbarEnhanced = true;
      enhance(topbar);
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', tryEnhance);
    } else {
      tryEnhance();
    }
  });

  function hideLegacyPortalMenuTriggers(topbar, navbar) {
    const candidates = document.querySelectorAll(
      '[data-toggle="offcanvas"], .sidebar-toggle, #sidebar-toggle, #menu-toggle, .fa-bars, .glyphicon-menu-hamburger, .glyphicon-align-justify'
    );
    candidates.forEach((el) => {
      if (topbar.contains(el)) return;
      if (el.classList?.contains('aiub-unified-menu-btn')) return;
      const mainEl = document.getElementById('main-content');
      const sidebarEl = document.getElementById('navigation-bar');
      const drawerShell = document.getElementById('aiub-drawer-shell');
      if (mainEl && mainEl.contains(el)) return;
      if (sidebarEl && sidebarEl.contains(el)) return;
      if (drawerShell && drawerShell.contains(el)) return;
      const clickable = el.closest('button, a') || el;
      // Hide any dedicated standalone row wrapper above navbar (like the top white bar with ☰)
      let rowWrapper = clickable.parentElement;
      if (
        rowWrapper &&
        rowWrapper !== document.body &&
        rowWrapper !== navbar &&
        !rowWrapper.contains(mainEl) &&
        (!sidebarEl || !rowWrapper.contains(sidebarEl)) &&
        rowWrapper.querySelectorAll('a, button, input, table').length <= 2
      ) {
        rowWrapper.classList.add('aiub-portal-legacy-toggle-row');
      } else {
        clickable.classList.add('aiub-portal-legacy-toggle-row');
      }
    });
  }

  function collapseTopSpaceAboveNavbar(navbar) {
    if (!navbar || window.innerWidth >= 992) return;
    const isSub = document.documentElement.classList.contains('aiub-subpage-mode');
    if (isSub) return;

    // Zero top margin/padding on html, body, and every ancestor wrapping the navbar
    let anc = navbar.parentElement;
    while (anc) {
      anc.style.setProperty('margin-top', '0', 'important');
      anc.style.setProperty('padding-top', '0', 'important');
      anc.style.setProperty('border-top-width', '0', 'important');
      if (anc === document.documentElement) break;
      anc = anc.parentElement;
    }

    // Hide any empty spacers, <br>, or legacy top bars sitting before the navbar or its wrappers
    const mainEl = document.getElementById('main-content');
    const sidebarEl = document.getElementById('navigation-bar');
    const drawerShell = document.getElementById('aiub-drawer-shell');
    let cur = navbar;
    while (cur && cur !== document.body && cur !== document.documentElement) {
      let prev = cur.previousSibling;
      while (prev) {
        const nextPrev = prev.previousSibling;
        if (prev.nodeType === 3) {
          if (!prev.textContent || !prev.textContent.trim()) prev.textContent = '';
        } else if (prev.nodeType === 1) {
          const tag = prev.tagName;
          const keep =
            tag === 'SCRIPT' ||
            tag === 'STYLE' ||
            tag === 'LINK' ||
            tag === 'META' ||
            prev === drawerShell ||
            prev === mainEl ||
            prev === sidebarEl ||
            (mainEl && prev.contains(mainEl)) ||
            (sidebarEl && prev.contains(sidebarEl)) ||
            Boolean(prev.querySelector && prev.querySelector('#main-content, form, .alert'));
          if (!keep) {
            prev.classList?.add('aiub-portal-legacy-toggle-row');
            prev.style.setProperty('display', 'none', 'important');
            prev.style.setProperty('height', '0', 'important');
            prev.style.setProperty('min-height', '0', 'important');
            prev.style.setProperty('margin', '0', 'important');
            prev.style.setProperty('padding', '0', 'important');
          }
        }
        prev = nextPrev;
      }
      cur = cur.parentElement;
    }

    // Hide any empty/spacer siblings inside navbar before .topbar-container
    const topbarEl = navbar.querySelector('.topbar-container');
    if (topbarEl) {
      topbarEl.style.setProperty('margin-top', '0', 'important');
      topbarEl.style.setProperty('padding-top', '0', 'important');
      let ch = topbarEl.previousSibling;
      while (ch) {
        if (ch.nodeType === 3 && (!ch.textContent || !ch.textContent.trim())) {
          ch.textContent = '';
        } else if (ch.nodeType === 1 && !ch.classList?.contains('aiub-unified-menu-btn')) {
          ch.style.setProperty('display', 'none', 'important');
          ch.style.setProperty('height', '0', 'important');
          ch.style.setProperty('margin', '0', 'important');
          ch.style.setProperty('padding', '0', 'important');
        }
        ch = ch.previousSibling;
      }
    }
  }

  function enhance(topbar) {
    // Outer navbar 
    const navbar = topbar.closest('nav') || topbar.closest('.navbar') || topbar.parentElement;
    hideLegacyPortalMenuTriggers(topbar, navbar);
    if (navbar) {
      navbar.classList.add('aiub-plus-navbar');
      const isCompact = window.innerWidth < 768;
      navbar.style.cssText = `
        background: var(--aiub-nav-bg) !important;
        border: none !important;
        border-bottom: 2px solid var(--aiub-nav-border) !important;
        box-shadow: 0 2px 8px rgba(26,115,200,0.10) !important;
        padding: 0 !important;
        margin-top: 0 !important;
        margin-bottom: ${isCompact ? '6px' : '10px'} !important;
        position: relative !important;
        top: 0 !important;
        overflow: visible !important;
        display: flex;
        align-items: center;
      `;
      collapseTopSpaceAboveNavbar(navbar);
      requestAnimationFrame(() => collapseTopSpaceAboveNavbar(navbar));
      setTimeout(() => collapseTopSpaceAboveNavbar(navbar), 140);
      setTimeout(() => collapseTopSpaceAboveNavbar(navbar), 480);
    }

    // Topbar — preserve original Bootstrap layout, only style 
    topbar.classList.add('aiub-plus-topbar');
    topbar.style.cssText = `
      background: transparent !important;
      padding: 0 !important;
      width: 100% !important;
      box-sizing: border-box !important;
      display: flex;
      align-items: center;
      justify-content: space-between;
      overflow: visible !important;
    `;

    // Navbar header (unified mobile drawer trigger + brand) 
    const navHeader = topbar.querySelector('.navbar-header');
    if (navHeader) {
      navHeader.style.cssText = `
        display: flex;
        align-items: center;
        margin-right: 0 !important;
        overflow: visible !important;
        flex-shrink: 0;
        min-width: 0;
      `;

      if (!navHeader.querySelector('.aiub-unified-menu-btn')) {
        const menuBtn = document.createElement('button');
        menuBtn.type = 'button';
        menuBtn.className = 'aiub-unified-menu-btn';
        menuBtn.setAttribute('aria-label', 'Open navigation menu');
        menuBtn.innerHTML =
          '<svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round"><line x1="3" y1="6" x2="21" y2="6"/><line x1="3" y1="12" x2="21" y2="12"/><line x1="3" y1="18" x2="21" y2="18"/></svg>';
        menuBtn.addEventListener('click', (e) => {
          e.preventDefault();
          e.stopPropagation();
          window.__aiubEnsureSidebarEnhanced?.();
          window.__aiubToggleMenuDrawer?.();
        });
        navHeader.insertBefore(menuBtn, navHeader.firstChild);
      }
    }

    // Brand — keep original logo on desktop, hide small mobile brand crest cleanly on < 992px
    const brand = topbar.querySelector('.navbar-brand');
    if (brand) {
      brand.classList.add('aiub-plus-brand');
      brand.setAttribute('href', '/Student/Home/Index/5');
      brand.setAttribute('title', 'Go to Portal Home');
      const existing = brand.querySelector('.aiub-logo-text');
      if (existing) existing.remove();

      if (!brand.dataset.aiubHomeBound) {
        brand.dataset.aiubHomeBound = '1';
        brand.addEventListener('click', (e) => {
          e.preventDefault();
          e.stopPropagation();
          window.location.href = '/Student/Home/Index/5';
        });
      }

      if (window.innerWidth < 992) {
        brand.classList.add('aiub-hide-mobile-brand');
        brand.classList.remove('aiub-has-mobile-logo');
        brand.querySelectorAll('.aiub-mobile-brand-img').forEach((el) => el.remove());
        brand.style.setProperty('display', 'none', 'important');
      } else {
        brand.classList.remove('aiub-hide-mobile-brand');
        brand.style.cssText = `
          display: flex;
          align-items: center;
          justify-content: flex-start;
          padding: 5px 10px;
          line-height: 1 !important;
          text-decoration: none !important;
          overflow: hidden !important;
          box-sizing: border-box !important;
          flex-shrink: 0;
          min-width: 0;
        `;

        brand.querySelectorAll('img').forEach(img => {
          img.style.cssText = `
            max-height: 60px;
            height: auto;
            width: auto;
            display: block !important;
            object-fit: contain !important;
          `;
        });
      }
    }

    // Mobile toggle 
    const toggle = topbar.querySelector('.navbar-toggle');
    if (toggle) {
      toggle.style.setProperty('display', 'none', 'important');
    }

    // Collapse container 
    const collapse = topbar.querySelector('.navbar-collapse');
    if (collapse) {
      collapse.style.cssText = `
        padding: 0 4px 0 0;
        background: transparent !important;
        border: none !important;
        box-shadow: none !important;
        display: flex;
        align-items: center;
        justify-content: flex-end;
        margin-left: auto;
        flex-shrink: 0;
        min-width: 0;
      `;
    }

    // Classify nav lists: desktop quick-nav vs right-side actions
    const allLists = Array.from(topbar.querySelectorAll('.navbar-collapse .navbar-nav'));
    let logoutLi = null;

    allLists.forEach(ul => {
      const hasActions = Boolean(
        ul.querySelector('#noti_Button, a[href*="Logout"], li.dropdown, .aiub-plus-notices-li')
      );
      if (!hasActions) {
        ul.classList.add('aiub-plus-quicknav');
        ul.style.cssText = `
          margin: 0 !important;
          padding: 0 !important;
          list-style: none !important;
        `;
        ul.querySelectorAll('li').forEach(li => {
          li.style.cssText = 'float: left; display: flex; align-items: center; position: relative;';
          const a = li.querySelector('a');
          if (a) styleNavLink(a);
        });
        return;
      }

      ul.classList.add('aiub-plus-actions');
      ul.querySelectorAll('li').forEach(li => {
        const a = li.querySelector('a[href*="Logout"]');
        if (a) logoutLi = li;
      });
      ul.style.cssText = `
        margin: 0 !important;
        padding: 0 !important;
        list-style: none !important;
        display: flex;
        align-items: center;
        float: none !important;
      `;
      ul.querySelectorAll('li').forEach(li => {
        if (li === logoutLi) return;
        li.style.cssText = `
          display: flex;
          align-items: center;
          position: relative;
          float: none !important;
        `;
      });
    });

    if (logoutLi) {
      logoutLi.style.cssText = `
        display: flex;
        align-items: center;
        position: relative;
        float: none !important;
        margin-left: auto !important;
      `;
    }

    const welcomeP = topbar.querySelector('.navbar-text');
    if (welcomeP) {
      welcomeP.classList.add('aiub-plus-welcome');
      welcomeP.style.cssText = `
        align-items: center;
        float: none !important;
        margin: 0 !important;
        padding: 0 10px !important;
        color: var(--aiub-text-body) !important;
        font-size: 14px !important;
        font-family: system-ui,-apple-system,sans-serif !important;
        font-weight: 500 !important;
        white-space: nowrap !important;
        line-height: 1 !important;
      `;

      // Remove previously injected welcome label
      const existingLabel = welcomeP.querySelector('.aiub-welcome-label');
      if (existingLabel) existingLabel.remove();

      // Restore "Welcome" text node
      Array.from(welcomeP.childNodes).forEach(node => {
        if (node.nodeType === Node.TEXT_NODE && node.textContent.trim() === '') {
          node.textContent = 'Welcome ';
        }
      });

      const nameLink = welcomeP.querySelector('.navbar-link');
      if (nameLink) {
        nameLink.style.cssText = `
          color: var(--aiub-link) !important;
          font-weight: 700 !important;
          font-size: 14px !important;
          text-decoration: none !important;
          font-family: system-ui,-apple-system,sans-serif !important;
          text-transform: uppercase !important;
          margin-left: 6px !important;
        `;
        const small = nameLink.querySelector('small');
        if (small) {
          small.style.cssText = `
            font-size: 14px !important;
            font-weight: 700 !important;
            color: var(--aiub-link) !important;
            text-transform: uppercase !important;
          `;
        }
        nameLink.addEventListener('mouseenter', () => { nameLink.style.color = 'var(--aiub-link-hover)'; });
        nameLink.addEventListener('mouseleave', () => { nameLink.style.color = 'var(--aiub-link)'; });
      }
    }

    // Logout button 
    if (logoutLi) {
      const logoutA = logoutLi.querySelector('a');
      if (logoutA) styleActionBtn(logoutA, '#e53e3e');
    }

    const notiA = topbar.querySelector('#noti_Button');
    if (notiA) {
      notiA.style.cssText = `
        display: flex;
        align-items: center;
        cursor: pointer !important;
        padding: 0 !important;
      `;
      notiA.addEventListener('mouseenter', () => { notiA.style.background = 'transparent'; });
      notiA.addEventListener('mouseleave', () => { notiA.style.background = 'transparent'; });
      const inner = notiA.querySelector('div');
      if (inner) styleActionBtn(inner, 'var(--aiub-link)', null, true);
    }

    const settingsA = topbar.querySelector('li.dropdown > a.dropdown-toggle');
    if (settingsA) styleActionBtn(settingsA, 'var(--aiub-link)');


    const notiCounter = topbar.querySelector('#noti_Counter');
    if (notiCounter) {
      const baseNotiCss = `
        position: absolute !important;
        top: 8px !important;
        right: 2px !important;
        min-width: 16px !important;
        height: 16px !important;
        background: #ef4444 !important;
        color: #fff !important;
        font-size: 9px !important;
        font-weight: 800 !important;
        border-radius: 999px !important;
        text-align: center !important;
        line-height: 12px !important;
        padding: 0 3px !important;
        z-index: 10 !important;
        border: 2px solid var(--aiub-card-bg) !important;
        transition: opacity 0.2s !important;
      `;

      const updateNoti = () => {
        const text = notiCounter.textContent.trim();
        if (!text || text === '0') {
          notiCounter.style.cssText = baseNotiCss + 'opacity: 0 !important; pointer-events: none !important;';
        } else {
          notiCounter.style.cssText = baseNotiCss + 'opacity: 1 !important; pointer-events: auto !important;';
        }
      };

      updateNoti();
      new MutationObserver(updateNoti).observe(notiCounter, { childList: true, characterData: true, subtree: true });
    }


    const notiPanel = topbar.querySelector('#notifications');
    const notiBtnEl = topbar.querySelector('#noti_Button');
    const notiParentLi = notiPanel ? notiPanel.closest('li') : null;
    let userClickedNoti = false;

    const closeNativeNotiPanel = () => {
      if (!notiPanel) return;
      notiPanel.style.display = 'none';
      if (notiParentLi) notiParentLi.classList.remove('open');
      try { window.AiubAndroidBridge?.setPullRefreshLocked?.(false); } catch (_) {}
    };

    const syncOverlayPullLock = () => {
      const customDd = topbar.querySelector('#aiub_custom_notices_dropdown');
      const notiOpen = Boolean(notiPanel && notiPanel.style.display !== 'none' && window.getComputedStyle(notiPanel).display !== 'none');
      const customOpen = Boolean(customDd && customDd.style.display !== 'none' && window.getComputedStyle(customDd).display !== 'none');
      try { window.AiubAndroidBridge?.setPullRefreshLocked?.(notiOpen || customOpen); } catch (_) {}
    };

    if (notiPanel) {
      // NEVER wipe inline display via style.cssText — keep visual styling in .aiub-plus-noti-panel
      notiPanel.classList.add('aiub-plus-noti-panel');
      closeNativeNotiPanel();

      if (notiBtnEl) {
        notiBtnEl.addEventListener('click', () => {
          userClickedNoti = true;
          const customDd = topbar.querySelector('#aiub_custom_notices_dropdown');
          if (customDd) customDd.style.display = 'none';
          setTimeout(syncOverlayPullLock, 60);
          setTimeout(syncOverlayPullLock, 260);
        }, true);
      }

      // Guard against late portal scripts auto-showing #notifications on page entry,
      // and keep pull-refresh lock synced if Bootstrap/jQuery toggles display asynchronously.
      const initGuard = new MutationObserver(() => {
        if (!userClickedNoti && notiPanel.style.display !== 'none') {
          notiPanel.style.display = 'none';
          if (notiParentLi) notiParentLi.classList.remove('open');
        } else {
          syncOverlayPullLock();
        }
      });
      initGuard.observe(notiPanel, { attributes: true, attributeFilter: ['style', 'class'] });

      document.addEventListener('click', (e) => {
        if (notiPanel.style.display === 'none') return;
        if (!notiPanel.contains(e.target) && (!notiBtnEl || !notiBtnEl.contains(e.target))) {
          closeNativeNotiPanel();
        }
      });

      const h3 = notiPanel.querySelector('h3');
      if (h3) {
        h3.style.cssText = `
          margin: 0 !important; padding: 12px 16px !important;
          font-size: 14px !important; font-weight: 700 !important; color: var(--aiub-heading-alt) !important;
          background: transparent !important;
          border-bottom: 1px solid var(--aiub-divider) !important;
          font-family: system-ui,-apple-system,sans-serif !important;
          display: flex !important; justify-content: space-between !important; align-items: center !important;
        `;
        const closeLink = h3.querySelector('a');
        if (closeLink) {
          closeLink.style.cssText = 'font-size:11px !important;font-weight:600 !important;color:var(--aiub-link) !important;text-decoration:none !important;float:none !important;';
          closeLink.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            closeNativeNotiPanel();
          });
        }
      }
      const scroll = notiPanel.querySelector('.col-md-12[style*="overflow"]');
      if (scroll) {
        scroll.style.cssText = 'max-height:360px !important;overflow-y:auto !important;padding:8px !important;-webkit-overflow-scrolling:touch !important;';
      }
      const seeAll = notiPanel.querySelector('.seeAll');
      if (seeAll) {
        seeAll.style.cssText = 'padding:12px !important;margin:8px 8px 8px 8px !important;text-align:center !important;background:rgba(26,115,200,0.06) !important;border-radius:8px !important;transition:background 0.2s !important;border-top:none !important;';
        seeAll.addEventListener('mouseenter', () => { seeAll.style.background = 'rgba(26,115,200,0.12)'; });
        seeAll.addEventListener('mouseleave', () => { seeAll.style.background = 'rgba(26,115,200,0.06)'; });
        const seeAllLink = seeAll.querySelector('a');
        if (seeAllLink) seeAllLink.style.cssText = 'font-size:13px !important;font-weight:700 !important;color:var(--aiub-link) !important;text-decoration:none !important;display:block !important;';
      }
    }


    const settingsMenu = topbar.querySelector('.dropdown-menu');
    if (settingsMenu) {
      settingsMenu.style.cssText = `
        background: var(--aiub-card-bg) !important; border: 1px solid var(--aiub-border) !important;
        border-radius: 10px !important; box-shadow: 0 6px 24px rgba(0,0,0,0.12) !important;
        padding: 6px !important; min-width: 180px;
      `;
      settingsMenu.querySelectorAll('li > a').forEach(a => {
        a.style.cssText = 'display:flex !important;align-items:center !important;padding:9px 13px !important;font-size:13px !important;font-weight:500 !important;color:var(--aiub-text-body) !important;border-radius:8px !important;text-decoration:none !important;font-family:system-ui,-apple-system,sans-serif !important;';
        a.addEventListener('mouseenter', () => { a.style.background = 'var(--aiub-hover-bg)'; a.style.color = 'var(--aiub-link)'; });
        a.addEventListener('mouseleave', () => { a.style.background = 'transparent'; a.style.color = 'var(--aiub-text-body)'; });
      });
    }


    const currentPath = window.location.pathname;
    topbar.querySelectorAll('a[href]').forEach(a => {
      try {
        const href = a.getAttribute('href');
        if (!href || href === '#') return;
        const linkPath = new URL(href, window.location.origin).pathname;
        if (currentPath.startsWith(linkPath) && linkPath !== '/Student') {
          a.style.background = 'rgba(26,115,200,0.10)';
          a.style.color = 'var(--aiub-link)';
          a.style.borderRadius = '6px';
          a.querySelectorAll('.fa,.glyphicon').forEach(ic => ic.style.color = 'var(--aiub-link)');
        }
      } catch (_) {}
    });

    // ── Custom Notices Dropdown ────────────────────────────────────────────────
    setTimeout(() => {
      try {
        const notiBtn = topbar.querySelector('#noti_Button');
        if (!notiBtn) return;
        const parentLi = notiBtn.parentElement;
        const ul = parentLi.parentElement;
        if (!ul) return;

        // Create the new list item for our notices button
        const customNotiLi = document.createElement('li');
        customNotiLi.className = 'aiub-plus-notices-li';
        customNotiLi.style.cssText = `
          display: flex;
          align-items: center;
          position: relative !important;
          float: none !important;
          margin-right: 10px;
        `;
        
        customNotiLi.innerHTML = `
          <a id="aiub_custom_notices_btn" style="display: inline-flex !important; align-items: center !important; justify-content: center !important; gap: 6px !important; padding: 6px 12px; height: 34px; border-radius: 9999px !important; background: var(--aiub-pill-bg) !important; border: 1px solid var(--aiub-pill-border) !important; color: var(--aiub-pill-text) !important; font-family: system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif !important; text-decoration: none !important; transition: all 0.2s cubic-bezier(0.4, 0, 0.2, 1) !important; cursor: pointer !important; box-shadow: 0 1px 3px rgba(37,99,235,0.08) !important; position: relative !important;">
            <span id="aiub_custom_notices_icon_wrapper" style="display: flex; align-items: center; justify-content: center; color: var(--aiub-pill-icon);"></span>
            <span class="aiub-notices-label" style="font-size: 12px; font-weight: 650; color: var(--aiub-pill-text); letter-spacing: -0.1px; white-space: nowrap;">Notices</span>
            <div id="aiub_custom_notices_counter" style="display: none; min-width: 18px !important; height: 18px !important; background: #ef4444 !important; color: #ffffff !important; font-size: 10px !important; font-weight: 800 !important; border-radius: 9999px !important; align-items: center !important; justify-content: center !important; padding: 0 4px !important; margin-left: 1px !important; box-shadow: 0 1px 4px rgba(239,68,68,0.3) !important;"></div>
          </a>
          <div id="aiub_custom_notices_dropdown" style="display: none; background: var(--aiub-glass-bg); backdrop-filter: blur(16px); -webkit-backdrop-filter: blur(16px); border: 1px solid var(--aiub-glass-border); border-radius: 12px; box-shadow: 0 8px 32px rgba(0,0,0,0.16); padding: 0; z-index: 9999; max-height: 70vh; overflow-y: auto;">
             <div style="position: sticky; top: 0; z-index: 2; background: var(--aiub-card-bg); border-bottom: 1px solid var(--aiub-divider); padding: 11px 14px 9px 14px; font-family: system-ui, sans-serif;">
               <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 8px;">
                 <div style="display: flex; align-items: center; gap: 7px; min-width: 0;">
                   <span style="font-weight: 750; font-size: 13.5px; color: var(--aiub-heading-alt);">AIUB Notices</span>
                   <span id="aiub_notices_unread_pill" style="font-size: 10.5px; font-weight: 700; padding: 2px 7px; border-radius: 999px; background: rgba(37,99,235,0.12); color: var(--aiub-link);">Loading...</span>
                 </div>
                 <a href="#" id="aiub_custom_notices_close" style="font-size: 11.5px; font-weight: 600; color: var(--aiub-text-muted); text-decoration: none; padding: 2px 4px;">Close</a>
               </div>
               <div style="display: flex; align-items: center; gap: 6px;">
                 <button type="button" id="aiub_notices_read_all" style="flex: 1; font-size: 11px; font-weight: 700; padding: 5px 8px; border-radius: 7px; border: 1px solid var(--aiub-pill-border); background: var(--aiub-pill-bg); color: var(--aiub-pill-text); cursor: pointer;">&#10003; Read all</button>
                 <button type="button" id="aiub_notices_clear" style="flex: 1; font-size: 11px; font-weight: 700; padding: 5px 8px; border-radius: 7px; border: 1px solid var(--aiub-border); background: var(--aiub-card-soft); color: var(--aiub-text-sub); cursor: pointer;">Clear</button>
               </div>
             </div>
             <div id="aiub_custom_notices_list" style="padding: 8px;">
               <div style="padding: 20px; text-align: center; color: var(--aiub-text-muted); font-size: 13px;">Loading notices...</div>
             </div>
          </div>
        `;
        
        // Insert right before the native notification button
        ul.insertBefore(customNotiLi, parentLi);
        
        // Render crisp bell SVG immediately
        const iconWrapper = customNotiLi.querySelector('#aiub_custom_notices_icon_wrapper');
        if (iconWrapper) {
          iconWrapper.innerHTML =
            '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"><path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9"></path><path d="M13.73 21a2 2 0 0 1-3.46 0"></path></svg>';
        }

        const btn = customNotiLi.querySelector('#aiub_custom_notices_btn');
        btn.href = AIUB_NOTICES_URL;
        btn.setAttribute('aria-label', 'Open AIUB Notices');
        const dropdown = customNotiLi.querySelector('#aiub_custom_notices_dropdown');
        const list = customNotiLi.querySelector('#aiub_custom_notices_list');
        const counter = customNotiLi.querySelector('#aiub_custom_notices_counter');
        const unreadPill = customNotiLi.querySelector('#aiub_notices_unread_pill');
        const readAllBtn = customNotiLi.querySelector('#aiub_notices_read_all');
        const clearBtn = customNotiLi.querySelector('#aiub_notices_clear');
        const closeBtn = customNotiLi.querySelector('#aiub_custom_notices_close');

        let latestNotices = [];

        const closeCustomDropdown = () => {
          dropdown.style.display = 'none';
          try { window.AiubAndroidBridge?.setPullRefreshLocked?.(false); } catch (_) {}
        };

        const openNoticeInApp = (url, title) => {
          closeCustomDropdown();
          try {
            if (window.AiubAndroidBridge && typeof window.AiubAndroidBridge.openInAppUrl === 'function') {
              window.AiubAndroidBridge.openInAppUrl(url, title || 'AIUB Notice');
              return;
            }
          } catch (_) {}
          window.location.href = url;
        };

        const renderNotices = () => {
          const topNotices = latestNotices.slice(0, 15);
          const state = loadNoticeState();
          const { visible, unreadCount } = computeNoticeMetrics(topNotices, state);

          if (unreadCount > 0) {
            counter.textContent = String(unreadCount);
            counter.style.setProperty('display', 'flex', 'important');
            if (unreadPill) {
              unreadPill.textContent = `${unreadCount} unread`;
              unreadPill.style.background = 'rgba(239,68,68,0.12)';
              unreadPill.style.color = '#ef4444';
            }
          } else {
            counter.textContent = '0';
            counter.style.setProperty('display', 'none', 'important');
            if (unreadPill) {
              unreadPill.textContent = visible.length > 0 ? 'All read' : 'Caught up';
              unreadPill.style.background = 'rgba(16,185,129,0.12)';
              unreadPill.style.color = '#10b981';
            }
          }

          if (readAllBtn) {
            readAllBtn.disabled = unreadCount === 0;
            readAllBtn.style.opacity = unreadCount === 0 ? '0.5' : '1';
          }
          if (clearBtn) {
            clearBtn.disabled = visible.length === 0;
            clearBtn.style.opacity = visible.length === 0 ? '0.5' : '1';
          }

          syncBadgeToAndroid(unreadCount, latestNotices);

          list.innerHTML = '';
          if (visible.length === 0) {
            const emptyDiv = document.createElement('div');
            emptyDiv.style.cssText = 'padding: 18px 12px; text-align: center; color: var(--aiub-text-muted); font-size: 12.5px; line-height: 1.45;';
            emptyDiv.textContent = latestNotices.length > 0
              ? 'Notification panel cleared. Any new notices will appear here automatically.'
              : 'No notices found right now.';
            list.appendChild(emptyDiv);
          } else {
            visible.forEach((notice, idx) => {
              const item = document.createElement('a');
              item.href = notice.url;
              const isUnread = !notice.isRead;
              const baseBg = isUnread
                ? (idx % 2 === 0 ? 'var(--aiub-row-even)' : 'var(--aiub-row-odd)')
                : 'transparent';
              item.style.cssText = `
                display: block;
                padding: 10px 11px;
                margin-bottom: 6px;
                text-decoration: none;
                background: ${baseBg};
                border-radius: 9px;
                border-left: 3px solid ${isUnread ? '#2563eb' : 'transparent'};
                border: 1px solid ${isUnread ? 'var(--aiub-border-blue)' : 'var(--aiub-border-soft)'};
                border-left-width: 3px;
                border-left-color: ${isUnread ? '#2563eb' : 'transparent'};
                opacity: ${isUnread ? '1' : '0.76'};
                transition: background 0.18s, opacity 0.18s;
                cursor: pointer;
              `;
              item.addEventListener('mouseenter', () => { item.style.background = 'var(--aiub-row-hover)'; });
              item.addEventListener('mouseleave', () => { item.style.background = baseBg; });

              const badgeHtml = isUnread
                ? '<span style="display:inline-flex;align-items:center;gap:4px;font-size:10px;font-weight:750;color:#2563eb;background:rgba(37,99,235,0.12);padding:1px 6px;border-radius:999px;"><span style="width:6px;height:6px;border-radius:50%;background:#2563eb;display:inline-block;"></span>Unread</span>'
                : '<span style="font-size:10px;font-weight:600;color:var(--aiub-text-muted);padding:1px 5px;">&#10003; Read</span>';

              item.innerHTML = `
                <div style="font-size: 12.5px; font-weight: ${isUnread ? '700' : '500'}; color: var(--aiub-heading-alt); margin-bottom: 5px; line-height: 1.35;">${escText(notice.title)}</div>
                <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px;">
                  <span style="font-size: 11px; color: var(--aiub-text-muted);">${escText(notice.date)}</span>
                  ${badgeHtml}
                </div>
              `;

              item.addEventListener('click', (e) => {
                e.preventDefault();
                e.stopPropagation();
                markNoticeRead(notice.id);
                renderNotices();
                openNoticeInApp(notice.url, notice.title);
              });

              list.appendChild(item);
            });
          }

          // Always show See All button so user can browse all AIUB notices inside the app even after Clear
          const seeMore = document.createElement('a');
          seeMore.href = AIUB_NOTICES_URL;
          seeMore.style.cssText = `
            display: block;
            padding: 11px;
            margin-top: 6px;
            text-align: center;
            font-size: 12.5px;
            font-weight: 700;
            color: var(--aiub-link);
            text-decoration: none;
            background: rgba(26,115,200,0.08);
            border-radius: 8px;
            transition: background 0.2s;
            cursor: pointer;
          `;
          seeMore.addEventListener('mouseenter', () => { seeMore.style.background = 'rgba(26,115,200,0.14)'; });
          seeMore.addEventListener('mouseleave', () => { seeMore.style.background = 'rgba(26,115,200,0.08)'; });
          seeMore.innerHTML = 'See All Notices &rarr;';
          seeMore.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            openNoticeInApp(AIUB_NOTICES_URL, 'AIUB Notices');
          });
          list.appendChild(seeMore);
        };

        window.__aiubRefreshNoticeState = () => {
          if (latestNotices.length > 0) renderNotices();
        };

        if (closeBtn) {
          closeBtn.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            closeCustomDropdown();
          });
        }

        if (readAllBtn) {
          readAllBtn.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            if (!latestNotices.length) return;
            markAllNoticesRead(latestNotices.slice(0, 15));
            renderNotices();
          });
        }

        if (clearBtn) {
          clearBtn.addEventListener('click', (e) => {
            e.preventDefault();
            e.stopPropagation();
            if (!latestNotices.length) return;
            clearNoticesFromPanel(latestNotices.slice(0, 15));
            renderNotices();
          });
        }

        btn.addEventListener('mouseenter', () => {
          btn.style.background = 'var(--aiub-pill-bg-hover)';
          btn.style.borderColor = 'var(--aiub-pill-border-hover)';
          btn.style.boxShadow = '0 3px 8px rgba(37,99,235,0.18)';
        });
        btn.addEventListener('mouseleave', () => {
          btn.style.background = 'var(--aiub-pill-bg)';
          btn.style.borderColor = 'var(--aiub-pill-border)';
          btn.style.boxShadow = '0 1px 3px rgba(37,99,235,0.08)';
        });

        // Online, the Notices button opens the official AIUB archive. Offline, keep the
        // cached dropdown available so the last saved notices remain usable without network.
        btn.addEventListener('click', (e) => {
          e.preventDefault();
          e.stopPropagation();

          closeNativeNotiPanel();
          if (navigator.onLine) {
            openNoticeInApp(AIUB_NOTICES_URL, 'AIUB Notices');
            return;
          }

          const isHidden = dropdown.style.display === 'none';
          dropdown.style.display = isHidden ? 'block' : 'none';
          try { window.AiubAndroidBridge?.setPullRefreshLocked?.(isHidden); } catch (_) {}
          if (isHidden && latestNotices.length > 0) renderNotices();
        });

        // Close our custom dropdown when native notification is clicked
        notiBtn.addEventListener('click', () => {
          dropdown.style.display = 'none';
        });

        // Close dropdown when clicking outside
        document.addEventListener('click', (e) => {
          if (!customNotiLi.contains(e.target) && dropdown.style.display !== 'none') {
            closeCustomDropdown();
          }
        });

        // Render the device cache immediately, then replace it when an online refresh succeeds.
        latestNotices = loadCachedNotices();
        if (latestNotices.length > 0) renderNotices();
        scrapeNotices().then((notices) => {
          if (notices.length > 0) {
            latestNotices = notices;
            renderNotices();
          }
        });
      } catch (err) {
        console.error('Failed to load notices', err);
      }
    }, 350); // slight delay to let native scripts finish loading

    // ── Inject Scrollbar and Hover Styles ──────────────────────────────────────
    if (!document.getElementById('aiub_custom_scrollbar_styles')) {
      const styleEl = document.createElement('style');
      styleEl.id = 'aiub_custom_scrollbar_styles';
      styleEl.textContent = `
        /* Remove hover backgrounds for notification icons */
        .navbar-nav > li > a#noti_Button:hover,
        .navbar-nav > li > a#noti_Button:focus,
        .navbar-nav > li.open > a#noti_Button,
        .navbar-nav > li > a#aiub_custom_notices_btn:hover,
        .navbar-nav > li > a#aiub_custom_notices_btn:focus,
        .navbar-nav > li.open > a#aiub_custom_notices_btn {
          background-color: transparent !important;
          background: transparent !important;
        }

        /* Native Notification AngularJS Overrides */
        #notifications div[ng-repeat] .row {
          margin: 0 0 6px 0 !important;
          padding: 10px 12px !important;
          border-radius: 8px !important;
          color: var(--aiub-heading-alt) !important;
          transition: background 0.2s !important;
          border: none !important;
        }
        #notifications div[ng-repeat]:nth-child(even) .row {
          background: var(--aiub-row-even) !important;
        }
        #notifications div[ng-repeat]:nth-child(odd) .row {
          background: var(--aiub-row-odd) !important;
        }
        #notifications div[ng-repeat] .row:hover {
          background: var(--aiub-row-hover) !important;
        }

        /* Thin light blue scrollbar for custom notices and native notifications */
        #aiub_custom_notices_dropdown::-webkit-scrollbar,
        #notifications .scrollable-menu::-webkit-scrollbar {
          width: 6px;
          height: 6px;
        }
        #aiub_custom_notices_dropdown::-webkit-scrollbar-track,
        #notifications .scrollable-menu::-webkit-scrollbar-track {
          background: rgba(240, 247, 255, 0.5); 
          border-radius: 8px;
        }
        #aiub_custom_notices_dropdown::-webkit-scrollbar-thumb,
        #notifications .scrollable-menu::-webkit-scrollbar-thumb {
          background: rgba(147, 197, 253, 0.9); 
          border-radius: 8px;
        }
        #aiub_custom_notices_dropdown::-webkit-scrollbar-thumb:hover,
        #notifications .scrollable-menu::-webkit-scrollbar-thumb:hover {
          background: rgba(96, 165, 250, 1);
        }
      `;
      document.head.appendChild(styleEl);
    }
  }

  function styleNavLink(a) {
    a.style.cssText = `
      color: var(--aiub-text-body) !important;
      font-size: 14px !important;
      font-weight: 600 !important;
      font-family: system-ui,-apple-system,sans-serif !important;
      padding: 0 14px !important;
      align-items: center !important;
      gap: 5px !important;
      transition: color 0.18s !important;
      text-decoration: none !important;
      white-space: nowrap !important;
    `;
    a.querySelectorAll('.fa,.glyphicon').forEach(ic => {
      ic.style.cssText = 'font-size: 13px !important; color: var(--aiub-link) !important; transition: color 0.18s !important;';
    });
    a.addEventListener('mouseenter', () => {
      a.style.color = 'var(--aiub-link)';
      a.querySelectorAll('.fa,.glyphicon').forEach(ic => ic.style.color = 'var(--aiub-link-hover)');
    });
    a.addEventListener('mouseleave', () => {
      a.style.color = 'var(--aiub-text-body)';
      a.querySelectorAll('.fa,.glyphicon').forEach(ic => ic.style.color = 'var(--aiub-link)');
    });
  }

  function styleActionBtn(el, color, label, isDiv = false) {
    el.style.cssText = `
      display: inline-flex;
      align-items: center;
      justify-content: center;
      padding: 0 10px;
      color: ${color} !important;
      text-decoration: none !important;
      border-radius: 0 !important;
      border: none !important;
      transition: background 0.18s !important;
      background: transparent !important;
      cursor: pointer !important;
      white-space: nowrap !important;
      vertical-align: middle !important;
    `;

    // Make icons prominent
    el.querySelectorAll('.fa,.glyphicon').forEach(ic => {
      ic.style.cssText = `font-size: 18px !important; color: ${color} !important; display: inline-block !important;`;
    });

    // Hide ALL text spans/nodes — icon only
    el.querySelectorAll('span:not(.fa):not(.glyphicon), .hidden-lg, .hidden-md, .hidden-sm, .hidden-xs, b, small').forEach(span => {
      span.style.setProperty('display', 'none', 'important');
    });

    // Hide caret from settings dropdown
    el.querySelectorAll('.caret').forEach(c => { c.style.setProperty('display', 'none', 'important'); });

    const hoverBg = color === '#e53e3e'
      ? 'rgba(229,62,62,0.08)'
      : 'rgba(26,115,200,0.08)';
    if (!isDiv) {
      el.addEventListener('mouseenter', () => { el.style.setProperty('background', hoverBg, 'important'); });
      el.addEventListener('mouseleave', () => { el.style.setProperty('background', 'transparent', 'important'); });
    }
  }
})();