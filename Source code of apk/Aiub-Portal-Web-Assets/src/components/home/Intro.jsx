import { createRoot } from 'react-dom/client';
import '../../content.css';

function getStudentName() {
  const el =
    document.querySelector('.navbar-text .navbar-link small') ||
    document.querySelector('.navbar-text .navbar-link');
  if (!el) return '';
  const raw = el.textContent.trim();
  const parts = raw.split(',').map((s) => s.trim());
  const tc = (s) => s.toLowerCase().replace(/\b\w/g, (c) => c.toUpperCase());
  if (parts.length >= 2) return tc(parts[1]) + ' ' + tc(parts[0]);
  return tc(raw);
}

function getGreeting() {
  const h = new Date().getHours();
  if (h < 12) return 'Good Morning';
  if (h < 17) return 'Good Afternoon';
  return 'Good Evening';
}

function getDisplayFirstName(fullName) {
  const parts = String(fullName || '').trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return 'Student';
  if (/^(md\.?|mst\.?|sk\.?|dr\.?|mr\.?|ms\.?|mrs\.?)$/i.test(parts[0]) && parts.length > 1) {
    return `${parts[0]} ${parts[1]}`;
  }
  return parts[0];
}

function IntroHeader({ name }) {
  const firstName = getDisplayFirstName(name);
  const dateStr = new Date().toLocaleDateString('en-US', {
    weekday: 'long',
    year: 'numeric',
    month: 'long',
    day: 'numeric',
  });

  return (
    <div style={{
      marginBottom: 14,
      paddingBottom: 12,
      borderBottom: '2px solid var(--aiub-border-blue)',
      fontFamily: 'system-ui,-apple-system,sans-serif',
    }}>
      <h2 style={{ fontSize: 'clamp(18px, 5vw, 22px)', fontWeight: 800, color: 'var(--aiub-text)', margin: '0 0 4px', lineHeight: 1.3 }}>
        {getGreeting()},{' '}
        <span style={{
          background: 'linear-gradient(135deg,#0284c7,#06b6d4)',
          WebkitBackgroundClip: 'text',
          WebkitTextFillColor: 'transparent',
          backgroundClip: 'text',
        }}>
          {firstName}
        </span>!
      </h2>
      <p style={{ fontSize: 13, color: 'var(--aiub-text-muted)', margin: 0 }}>{dateStr}</p>
    </div>
  );
}

function cleanupHomeBoxes(contentWrap) {
  if (!contentWrap) return;
  contentWrap.querySelectorAll('.alert').forEach((alert) => {
    const txt = (alert.textContent || '').toLowerCase();
    const isTeamsCreds =
      txt.includes('microsoft teams') ||
      (txt.includes('user name') && txt.includes('password') && (txt.includes('one time password') || alert.querySelector('a.btn')));
    const isGeneralInfoWarning =
      alert.classList.contains('alert-warning') &&
      (txt.includes('general information change') ||
        txt.includes('provide your general information') ||
        txt.includes('change your general information'));
    if (isTeamsCreds || isGeneralInfoWarning) {
      alert.classList.add('aiub-hidden-teams-alert', 'aiub-hidden-home-item');
      alert.style.setProperty('display', 'none', 'important');
    }
  });
}

function applyIntroCardDesign(contentWrap) {
  cleanupHomeBoxes(contentWrap);
  const teamsAlert = contentWrap.querySelector('.alert.alert-success');
  if (teamsAlert && !teamsAlert.classList.contains('aiub-hidden-teams-alert')) {
    teamsAlert.classList.add('aiub-intro-alert');
    teamsAlert.style.cssText = `
      background: var(--aiub-nav-bg) !important;
      border: 1px solid var(--aiub-border-blue) !important;
      border-left: 4px solid #2563eb !important;
      border-radius: 12px !important;
      box-shadow: 0 4px 10px rgba(30, 58, 138, 0.08) !important;
      padding: 16px !important;
      color: var(--aiub-text-body) !important;
      margin-bottom: 14px !important;
    `;

    const lead = teamsAlert.querySelector(':scope > b');
    if (lead) {
      lead.style.cssText = `
        display: block !important;
        color: var(--aiub-heading) !important;
        font-size: 14px !important;
        font-weight: 700 !important;
        margin-bottom: 12px !important;
      `;
    }

    const teamsTable = teamsAlert.querySelector('table.table');
    if (teamsTable) {
      if (teamsTable.parentNode && !teamsTable.parentElement.classList.contains('aiub-table-scroll')) {
        const scrollWrap = document.createElement('div');
        scrollWrap.className = 'aiub-table-scroll';
        scrollWrap.style.cssText = 'overflow-x:auto;max-width:100%;border-radius:10px;border:1px solid var(--aiub-border-blue);background:var(--aiub-card-alpha);';
        teamsTable.parentNode.insertBefore(scrollWrap, teamsTable);
        scrollWrap.appendChild(teamsTable);
      }
      teamsTable.style.cssText = `
        width: 100% !important;
        margin-bottom: 0 !important;
        border: none !important;
        background: transparent !important;
      `;
      teamsTable.querySelectorAll('td').forEach((td, idx) => {
        const isValue = idx % 3 === 2;
        td.style.cssText = `
          border-color: var(--aiub-border) !important;
          padding: 10px 10px !important;
          color: ${isValue ? 'var(--aiub-text)' : 'var(--aiub-heading)'} !important;
          font-size: 13px !important;
          font-weight: ${isValue ? '700' : '600'} !important;
          background: transparent !important;
          word-break: break-word !important;
          overflow-wrap: anywhere !important;
        `;
      });
    }

    const thumbnail = teamsAlert.querySelector('.thumbnail');
    if (thumbnail) {
      thumbnail.style.cssText = `
        margin-bottom: 0 !important;
        border-radius: 10px !important;
        border: 1px solid var(--aiub-border-blue) !important;
        background: var(--aiub-card-alpha) !important;
        box-shadow: none !important;
        padding: 10px 12px !important;
      `;
      const caption = thumbnail.querySelector('.caption');
      if (caption) {
        caption.style.cssText = `
          color: var(--aiub-heading) !important;
          font-size: 13px !important;
          margin-bottom: 10px !important;
        `;
      }
    }

    const downloadBtn = teamsAlert.querySelector('a.btn');
    if (downloadBtn) {
      downloadBtn.style.cssText = `
        border: none !important;
        border-radius: 8px !important;
        background: linear-gradient(135deg, #1e3a8a 0%, #2563eb 100%) !important;
        color: #ffffff !important;
        font-weight: 700 !important;
        padding: 8px 14px !important;
        text-decoration: none !important;
      `;
    }
  }

  const infoAlert = contentWrap.querySelector('.alert.alert-info');
  if (infoAlert) {
    infoAlert.classList.add('aiub-intro-alert');
    infoAlert.style.cssText = `
      background: var(--aiub-nav-bg) !important;
      border: 1px solid var(--aiub-border-blue) !important;
      border-left: 4px solid #2563eb !important;
      border-radius: 12px !important;
      box-shadow: 0 4px 10px rgba(30, 58, 138, 0.06) !important;
      color: var(--aiub-text-body) !important;
      padding: 16px !important;
      margin-bottom: 14px !important;
      line-height: 1.6 !important;
    `;
    
    infoAlert.querySelectorAll('b').forEach((b) => {
      b.style.color = 'var(--aiub-heading)';
      b.style.fontWeight = '700';
    });

    const infoLink = infoAlert.querySelector('a');
    if (infoLink) {
      infoLink.style.cssText = `
        display: inline-block !important;
        border: none !important;
        border-radius: 6px !important;
        background: linear-gradient(135deg, #1e3a8a 0%, #2563eb 100%) !important;
        color: #ffffff !important;
        font-weight: 700 !important;
        padding: 4px 12px !important;
        text-decoration: none !important;
        margin-left: 4px !important;
        box-shadow: 0 2px 4px rgba(37, 99, 235, 0.2) !important;
      `;
      const linkBold = infoLink.querySelector('b');
      if (linkBold) {
        linkBold.style.color = '#ffffff';
      }
    }
  }

  const warningAlert = contentWrap.querySelector('.alert.alert-warning');
  if (warningAlert && !warningAlert.classList.contains('aiub-hidden-home-item')) {
    warningAlert.classList.add('aiub-intro-alert');
    warningAlert.style.cssText = `
      background: var(--aiub-nav-bg) !important;
      border: 1px solid var(--aiub-border-blue) !important;
      border-left: 4px solid #2563eb !important;
      border-radius: 12px !important;
      box-shadow: 0 4px 10px rgba(30, 58, 138, 0.06) !important;
      color: var(--aiub-text-body) !important;
      padding: 14px 16px !important;
      margin-bottom: 14px !important;
    `;
    warningAlert.querySelectorAll('b').forEach((b) => {
      b.style.color = 'var(--aiub-text)';
      b.style.fontWeight = '600';
    });
    warningAlert.querySelectorAll('a').forEach((a) => {
      a.style.color = 'var(--aiub-link)';
      a.style.fontWeight = '700';
      a.style.textDecoration = 'underline';
    });
  }

  const actionPanel = contentWrap.querySelector('.panel.panel-default');
  if (actionPanel) {
    const visibleButtons = [];
    actionPanel.querySelectorAll('.text-center a.btn, .text-center button').forEach((btn) => {
      const txt = (btn.textContent || '').toLowerCase();
      const href = (btn.getAttribute('href') || '').toLowerCase();
      const isIdentityOrVaccine =
        txt.includes('submit identity') ||
        txt.includes('identity information') ||
        href.includes('identity') ||
        txt.includes('covid-19') ||
        txt.includes('covid 19') ||
        txt.includes('vaccine') ||
        href.includes('vaccine');
      if (isIdentityOrVaccine) {
        btn.classList.add('aiub-hidden-home-item');
        btn.style.setProperty('display', 'none', 'important');
      } else {
        btn.classList.remove('aiub-hidden-home-item');
        visibleButtons.push(btn);
      }
    });

    if (visibleButtons.length === 0) {
      actionPanel.classList.add('aiub-hidden-home-item');
      actionPanel.style.setProperty('display', 'none', 'important');
    } else {
      actionPanel.classList.remove('aiub-hidden-home-item');
      actionPanel.classList.add('aiub-intro-panel');
      actionPanel.style.cssText = `
        background: var(--aiub-nav-bg) !important;
        border: 1px solid var(--aiub-border-blue) !important;
        border-radius: 12px !important;
        box-shadow: 0 4px 10px rgba(30, 58, 138, 0.07) !important;
        overflow: hidden !important;
        margin-bottom: 14px !important;
        display: block !important;
      `;

      const panelBody = actionPanel.querySelector('.panel-body');
      if (panelBody) {
        panelBody.style.cssText = 'padding: 16px !important; background: transparent !important;';
      }

      const actionsWrap = actionPanel.querySelector('.text-center');
      if (actionsWrap) {
        actionsWrap.style.cssText = 'display: flex !important; flex-wrap: wrap !important; gap: 10px !important; justify-content: center !important;';
      }

      visibleButtons.forEach((btn, i) => {
        const primary = i === 0;
        btn.style.cssText = `
          border: none !important;
          border-radius: 8px !important;
          background: ${primary ? 'linear-gradient(135deg, #1e3a8a 0%, #2563eb 100%)' : 'linear-gradient(135deg, #0ea5e9 0%, #2563eb 100%)'} !important;
          color: #ffffff !important;
          font-weight: 700 !important;
          font-size: 12.5px !important;
          padding: 9px 14px !important;
          text-decoration: none !important;
          box-shadow: 0 2px 8px rgba(37, 99, 235, 0.2) !important;
          display: inline-block !important;
        `;
      });
    }
  }
}

(function mount() {
  if (window.__aiubIntroMounted) return;
  const p = window.location.pathname.toLowerCase();
  if ((p !== '/student' && p !== '/student/' && p !== '/student/home' && !p.startsWith('/student/home/')) || p.startsWith('/student/home/profile')) return;

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    if (!r.extensionEnabled || r.featureToggles?.['generalUI'] === false) return;

    let attempts = 0;
    function tryMount() {
      const mainContent = document.getElementById('main-content');
      if (!mainContent) { if (++attempts < 40) setTimeout(tryMount, 200); return; }
      if (window.__aiubIntroMounted) return;
      window.__aiubIntroMounted = true;

      const contentWrap =
        mainContent.querySelector('.row > .col-sm-12') ||
        mainContent.querySelector('.row > .col-xs-12') ||
        mainContent.querySelector('.row > [class*="col-"]');
      if (!contentWrap) return;

      const existingIntro = document.getElementById('aiub-intro-root');
      if (existingIntro) existingIntro.remove();
      applyIntroCardDesign(contentWrap);
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', tryMount);
    } else {
      tryMount();
    }
  });
})();
