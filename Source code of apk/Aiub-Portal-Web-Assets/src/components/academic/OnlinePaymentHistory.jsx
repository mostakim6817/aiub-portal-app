import { createRoot } from 'react-dom/client';
import { FiCheckCircle, FiXCircle, FiClock, FiRefreshCw, FiCreditCard, FiAlertCircle, FiArrowUpRight } from 'react-icons/fi';
import '../../content.css';

function fmtAmt(n) {
  return Number(n || 0).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

function SummaryCards({ totalSuccess, totalFailed, totalPending, txCount }) {
  return (
    <div style={{ boxSizing: 'border-box' }}>
      <div className="mb-4 sm:mb-6">
        <h1 className="text-[20px] sm:text-[24px] font-bold m-0 mb-1.5 tracking-tight" style={{ color: 'var(--aiub-text)' }}>
          Online Payment{' '}
          <span style={{ color: 'var(--aiub-heading)' }}>
            Transactions
          </span>
        </h1>
        <p className="text-[12.5px] sm:text-[13px] m-0 font-medium" style={{ color: 'var(--aiub-text-muted)' }}>Full history of your online payments on the AIUB portal</p>
      </div>

      <div className="grid gap-3 sm:gap-4 mb-5 sm:mb-6" style={{ gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 150px), 1fr))' }}>
        <div className="rounded-[14px] sm:rounded-[16px] p-3.5 sm:p-5 border transition-all hover:shadow-md flex flex-col justify-center" style={{ background: 'var(--aiub-card-bg)', borderColor: 'var(--aiub-border)' }}>
          <div className="text-[10.5px] sm:text-[11px] font-bold uppercase tracking-wider mb-1.5 flex items-center gap-1.5" style={{ color: 'var(--aiub-text-muted)' }}>
            <FiCheckCircle className="text-green-500" size={14} strokeWidth="2.5" /> Total Paid
          </div>
          <div className="text-[20px] sm:text-[26px] font-bold" style={{ color: 'var(--aiub-text)' }}>৳{fmtAmt(totalSuccess)}</div>
          <div className="text-[11px] mt-1 font-medium" style={{ color: 'var(--aiub-text-subtle)' }}>Successful transactions</div>
        </div>

        <div className="rounded-[14px] sm:rounded-[16px] p-3.5 sm:p-5 border transition-all hover:shadow-md flex flex-col justify-center" style={{ background: 'var(--aiub-card-bg)', borderColor: 'var(--aiub-border)' }}>
          <div className="text-[10.5px] sm:text-[11px] font-bold uppercase tracking-wider mb-1.5 flex items-center gap-1.5" style={{ color: 'var(--aiub-text-muted)' }}>
            <FiXCircle className="text-red-400" size={14} strokeWidth="2.5" /> Failed / Cancelled
          </div>
          <div className="text-[20px] sm:text-[26px] font-bold" style={{ color: 'var(--aiub-text)' }}>৳{fmtAmt(totalFailed)}</div>
          <div className="text-[11px] mt-1 font-medium" style={{ color: 'var(--aiub-text-subtle)' }}>Unsuccessful attempts</div>
        </div>

        <div className="rounded-[14px] sm:rounded-[16px] p-3.5 sm:p-5 border transition-all hover:shadow-md flex flex-col justify-center" style={{ background: 'var(--aiub-card-bg)', borderColor: 'var(--aiub-border)' }}>
          <div className="text-[10.5px] sm:text-[11px] font-bold uppercase tracking-wider mb-1.5 flex items-center gap-1.5" style={{ color: 'var(--aiub-text-muted)' }}>
            <FiClock className="text-amber-500" size={14} strokeWidth="2.5" /> Pending
          </div>
          <div className="text-[20px] sm:text-[26px] font-bold" style={{ color: 'var(--aiub-text)' }}>৳{fmtAmt(totalPending)}</div>
          <div className="text-[11px] mt-1 font-medium" style={{ color: 'var(--aiub-text-subtle)' }}>Awaiting confirmation</div>
        </div>

        <div className="rounded-[14px] sm:rounded-[16px] p-3.5 sm:p-5 border border-[#bfdbfe] flex flex-col justify-center aiub-pay-count-card"
          style={{ background: 'linear-gradient(135deg,#eff6ff 0%,#dbeafe 100%)' }}>
          <div className="text-[10.5px] sm:text-[11px] font-bold uppercase tracking-wider text-blue-700 mb-1.5 flex items-center gap-1.5">
            <FiCreditCard size={14} strokeWidth="2.5" /> Transactions
          </div>
          <div className="text-[20px] sm:text-[26px] font-bold text-blue-700">{txCount}</div>
          <div className="text-[11px] text-blue-500 mt-1 font-medium">Total records found</div>
        </div>
      </div>
    </div>
  );
}

function statusConfig(status) {
  const s = (status || '').toLowerCase();
  if (s === 'success') return { key: 'success', bg: '#f0fdf4', color: '#16a34a', border: '#bbf7d0', Icon: FiCheckCircle, label: 'Success' };
  if (s === 'failed')  return { key: 'failed',  bg: '#fff1f2', color: '#dc2626', border: '#fecaca', Icon: FiXCircle,     label: 'Failed' };
  if (s === 'cancel')  return { key: 'cancel',  bg: '#fef9c3', color: '#a16207', border: '#fde68a', Icon: FiAlertCircle, label: 'Cancelled' };
  if (s === 'create')  return { key: 'pending', bg: '#eff6ff', color: '#2563eb', border: '#bfdbfe', Icon: FiClock,       label: 'Pending' };
  return                       { key: 'neutral', bg: '#f1f5f9', color: '#475569', border: '#e2e8f0', Icon: FiRefreshCw,  label: status };
}

function StatusBadge({ status }) {
  const cfg = statusConfig(status);
  const { Icon } = cfg;
  return (
    <span className={`aiub-pay-status-badge is-${cfg.key}`} style={{
      display: 'inline-flex', alignItems: 'center', gap: 4,
      background: cfg.bg, color: cfg.color, border: `1px solid ${cfg.border}`,
      borderRadius: 9999, padding: '3px 10px',
      fontSize: 11, fontWeight: 700, whiteSpace: 'nowrap',
    }}>
      <Icon size={11} strokeWidth="2.5" /> {cfg.label}
    </span>
  );
}

(function mount() {
  if (window.__aiubPayHistoryMounted) return;
  if (!window.location.pathname.toLowerCase().startsWith('/student/payment/list')) return;

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    if (!r.extensionEnabled || r.featureToggles?.['paymentHistory'] === false) return;

    let attempts = 0;
    function init() {
      const fieldset = document.querySelector('#main-content .margin5 fieldset');
      const table = fieldset?.querySelector('table.table-bordered');
      if (!table) { if (++attempts < 40) setTimeout(init, 200); return; }
      if (window.__aiubPayHistoryMounted) return;
      window.__aiubPayHistoryMounted = true;

      const legend = fieldset.querySelector('legend');
      if (legend) legend.style.display = 'none';

      const allRows = Array.from(table.querySelectorAll('tbody tr'));
      const headerRow = allRows.find(tr => tr.querySelector('td b'));
      const dataRows  = allRows.filter(tr => tr !== headerRow && tr.querySelectorAll('td').length >= 5);

      let totalSuccess = 0, totalFailed = 0, totalPending = 0;
      dataRows.forEach(tr => {
        const cells = tr.querySelectorAll('td');
        const amount = parseFloat(cells[3]?.textContent.trim() || '0') || 0;
        const status = (cells[4]?.textContent.trim() || '').toLowerCase();
        if (status === 'success') totalSuccess += amount;
        else if (status === 'failed' || status === 'cancel') totalFailed += amount;
        else if (status === 'create') totalPending += amount;
      });

      // Style header row
      if (headerRow) {
        headerRow.style.background = 'var(--aiub-thead-bg)';
        Array.from(headerRow.querySelectorAll('td')).forEach(td => {
          const b = td.querySelector('b');
          if (b) td.textContent = b.textContent;
          td.style.cssText = 'padding:12px 16px!important;font-size:11px!important;font-weight:700!important;color:var(--aiub-thead-text)!important;text-transform:uppercase;letter-spacing:0.6px;border:none!important;border-bottom:1px solid var(--aiub-border)!important;border-right:1px solid var(--aiub-border)!important;white-space:nowrap;background:inherit!important;';
        });
      }

      const BASE = 'padding:14px 16px!important;border:none!important;border-bottom:1px solid var(--aiub-border-soft)!important;border-right:1px solid var(--aiub-border)!important;font-size:13px!important;vertical-align:middle!important;';

      dataRows.forEach(tr => {
        tr.classList.add('aiub-pay-row');

        const cells = Array.from(tr.querySelectorAll('td'));
        const [idCell, semCell, dateCell, amtCell, statusCell, actionCell] = cells;

        idCell.style.cssText   = BASE + 'font-family:"Courier New",monospace!important;font-size:11px!important;color:var(--aiub-text-muted)!important;white-space:nowrap;';
        semCell.style.cssText  = BASE + 'color:var(--aiub-text-body)!important;font-weight:500!important;';
        dateCell.style.cssText = BASE + 'color:var(--aiub-text-sub)!important;white-space:nowrap;';

        const rawAmt = parseFloat(amtCell.textContent.trim()) || 0;
        amtCell.style.cssText = BASE + 'font-weight:600!important;color:var(--aiub-text)!important;text-align:right!important;';
        amtCell.textContent = '৳' + fmtAmt(rawAmt);

        // Status badge via React
        const status = statusCell.textContent.trim();
        statusCell.style.cssText = BASE;
        statusCell.innerHTML = '';
        const badgeWrap = document.createElement('span');
        statusCell.appendChild(badgeWrap);
        createRoot(badgeWrap).render(<StatusBadge status={status} />);

        // Action cell
        if (actionCell) {
          const link = actionCell.querySelector('a');
          if (link) {
            link.style.cssText = 'display:inline-flex;align-items:center;gap:5px;background:linear-gradient(135deg,#3b82f6,#2563eb);color:#fff!important;border:none;border-radius:8px;padding:6px 12px;font-size:12px;font-weight:600;text-decoration:none;box-shadow:0 2px 8px rgba(59,130,246,0.3);transition:opacity 0.15s;white-space:nowrap;';
            const iconWrap = document.createElement('span');
            iconWrap.style.display = 'inline-flex';
            link.prepend(iconWrap);
            createRoot(iconWrap).render(<FiArrowUpRight size={13} strokeWidth="2.5" />);
            link.addEventListener('mouseenter', () => { link.style.opacity = '0.85'; });
            link.addEventListener('mouseleave', () => { link.style.opacity = '1'; });
          } else {
            actionCell.style.cssText = BASE + 'color:var(--aiub-text-muted)!important;font-size:12px!important;border-right:none!important;';
            const b = actionCell.querySelector('b');
            if (b) actionCell.textContent = b.textContent;
          }
        }
      });

      // Table & wrap
      table.style.cssText = 'width:100%;border-collapse:collapse;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","Inter",sans-serif;';
      const wrap = document.createElement('div');
      wrap.className = 'aiub-payhistory-wrap';
      wrap.style.cssText = 'overflow-x:auto;border-radius:14px;border:1px solid var(--aiub-border);box-shadow:0 1px 4px rgba(0,0,0,0.05);background:var(--aiub-card-bg);';
      table.parentNode.insertBefore(wrap, table);
      wrap.appendChild(table);

      // Mount summary cards above wrap
      const summaryContainer = document.createElement('div');
      wrap.parentNode.insertBefore(summaryContainer, wrap);
      createRoot(summaryContainer).render(
        <SummaryCards
          totalSuccess={totalSuccess}
          totalFailed={totalFailed}
          totalPending={totalPending}
          txCount={dataRows.length}
        />
      );


      fieldset.style.cssText = 'border:none!important;padding:0!important;margin:0!important;';
      const margin5 = document.querySelector('#main-content .margin5');
      if (margin5) margin5.style.cssText = 'padding:8px 0!important;';
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', init);
    } else {
      init();
    }
  });
})();

