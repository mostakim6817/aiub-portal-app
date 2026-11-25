import React, { useState, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { FiCheckCircle } from 'react-icons/fi';
import '../../content.css';

const GRAD = {
  blue: 'linear-gradient(135deg,#1e3a8a,#2563eb)',
  bodyBg: 'linear-gradient(135deg,#f8fbff 0%,#eff6ff 100%)',
  navbar: 'linear-gradient(to right, #111827, #1e3a8a, #2f7be7)',
};

function parseTimePart(str) {
  const m = str.trim().match(/(\d{1,2}):(\d{1,2})\s*(AM|PM)?/i);
  if (!m) return null;
  let h = parseInt(m[1]);
  const min = parseInt(m[2]);
  const period = (m[3] || '').toUpperCase();
  if (period === 'PM' && h !== 12) h += 12;
  if (period === 'AM' && h === 12) h = 0;
  return { h, m: min };
}

function getExamTimestamp(dateStr, timeStr) {
  if (!dateStr || !timeStr || dateStr.toLowerCase() === 'tba' || timeStr.toLowerCase() === 'tba') return null;
  const d = new Date(dateStr);
  if (isNaN(d.getTime())) return null;
  
  const m = timeStr.trim().match(/(\d{1,2}:\d{2}\s*(?:AM|PM))/i);
  if (!m) return null;
  
  const t = parseTimePart(m[1]);
  if (!t) return null;
  
  d.setHours(t.h, t.m, 0, 0);
  return d.getTime();
}

function fmtDuration(ms) {
  const t = Math.floor(ms / 1000);
  const d = Math.floor(t / 86400), h = Math.floor((t % 86400) / 3600);
  const m = Math.floor((t % 3600) / 60), s = t % 60;
  if (d > 0) return `${d}d ${h}h ${m}m`;
  if (h > 0) return `${h}h ${m}m ${s}s`;
  if (m > 0) return `${m}m ${s}s`;
  return `${s}s`;
}

function ExamTimer({ startTs, isTba }) {
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, []);

  if (isTba) {
    return <span className="italic text-slate-400 font-medium text-[13px]">TBA</span>;
  }

  if (!startTs) return null;

  if (now >= startTs) {
    return (
      <div className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-[#dcfce7] aiub-exam-completed">
        <FiCheckCircle size={12} color="#16a34a" strokeWidth={3} />
        <span className="text-[10px] font-bold text-[#16a34a] tracking-wider uppercase">Completed</span>
      </div>
    );
  }

  const ms = startTs - now;
  const t = Math.floor(ms / 1000);
  const d = Math.floor(t / 86400), h = Math.floor((t % 86400) / 3600);
  const m = Math.floor((t % 3600) / 60);
  
  const pad = (n) => n.toString().padStart(2, '0');
  
  const Unit = ({ val, unit, colorClass }) => (
    <span className="inline-flex items-baseline mx-[2px]">
      <span className="text-[#334669] font-medium text-[13px] aiub-exam-timer-val">{val}</span>
      <span className={`${colorClass} font-medium ml-[1px] text-[12px]`}>{unit}</span>
    </span>
  );

  return (
    <div className="tracking-wide text-center leading-relaxed flex flex-wrap justify-center items-center gap-y-0.5 gap-x-1 max-w-[120px]">
      <Unit val={pad(d)} unit="d" colorClass="text-indigo-500" />
      <Unit val={pad(h)} unit="h" colorClass="text-sky-500" />
      <Unit val={pad(m)} unit="m" colorClass="text-emerald-500" />
    </div>
  );
}

function ExamRoutineView({ disclaimer, exams }) {
  return (
    <div style={{ fontFamily: "-apple-system,BlinkMacSystemFont,'Segoe UI','Inter',Roboto,sans-serif", maxWidth: '1200px', margin: '0 auto' }}>
      <div className="rounded-md border overflow-hidden shadow-sm aiub-exam-wrap" style={{ background: 'var(--aiub-card-bg)', borderColor: 'var(--aiub-border)' }}>
        <div className="overflow-x-auto">
          <table className="w-full min-w-[600px] border-collapse">
            <thead>
              <tr style={{ background: 'var(--aiub-card-soft)', borderBottom: '1px solid var(--aiub-border)' }}>
                <th className="px-3 py-3 sm:px-6 sm:py-5 text-left text-[11px] font-bold uppercase tracking-wider w-[28%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Section</th>
                <th className="px-2.5 py-3 sm:px-3 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[12%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Exam<br/>Date</th>
                <th className="px-2.5 py-3 sm:px-3 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[15%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Exam Time</th>
                <th className="px-2 py-3 sm:px-3 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[10%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Room<br/>No</th>
                <th className="px-2 py-3 sm:px-3 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[10%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Column<br/>No</th>
                <th className="px-2 py-3 sm:px-3 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[10%]" style={{ color: 'var(--aiub-heading)', borderRight: '1px solid var(--aiub-border)' }}>Seat<br/>No</th>
                <th className="px-3 py-3 sm:px-4 sm:py-5 text-center text-[11px] font-bold uppercase tracking-wider w-[15%]" style={{ color: 'var(--aiub-heading)' }}>Timer</th>
              </tr>
            </thead>
            <tbody>
              {exams.length === 0 ? (
                <tr>
                  <td colSpan="7" className="text-center py-8 font-medium text-[14px]" style={{ color: 'var(--aiub-text-muted)' }}>No exams scheduled.</td>
                </tr>
              ) : (
                exams.map((exam, i) => {
                  const isTba = exam.date.toLowerCase() === 'tba' || exam.time.toLowerCase() === 'tba';
                  const startTs = getExamTimestamp(exam.date, exam.time);
                  
                  const renderCell = (val) => {
                    const isValTba = val && val.toLowerCase() === 'tba';
                    if (isValTba) return <span className="italic font-medium text-[12px] sm:text-[13px]" style={{ color: 'var(--aiub-text-subtle)' }}>TBA</span>;
                    return <span className="font-medium text-[12px] sm:text-[13px]" style={{ color: 'var(--aiub-text-body)' }}>{val}</span>;
                  };

                  return (
                    <tr key={i} className="transition-colors" style={{ borderBottom: '1px solid var(--aiub-border)', background: i % 2 === 1 ? 'var(--aiub-card-soft)' : 'var(--aiub-card-bg)' }}>
                      <td className="px-3 py-3.5 sm:px-6 sm:py-5 align-middle" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        <div className="font-bold text-[12px] sm:text-[13px] leading-snug pr-2 uppercase" style={{ color: 'var(--aiub-heading)' }}>
                          {exam.section}
                        </div>
                      </td>
                      <td className="px-2.5 py-3.5 sm:px-3 sm:py-5 align-middle text-center" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        {renderCell(exam.date)}
                      </td>
                      <td className="px-2.5 py-3.5 sm:px-3 sm:py-5 align-middle text-center" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        {renderCell(exam.time)}
                      </td>
                      <td className="px-2 py-3.5 sm:px-3 sm:py-5 align-middle text-center" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        {renderCell(exam.room)}
                      </td>
                      <td className="px-2 py-3.5 sm:px-3 sm:py-5 align-middle text-center" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        {renderCell(exam.column)}
                      </td>
                      <td className="px-2 py-3.5 sm:px-3 sm:py-5 align-middle text-center" style={{ borderRight: '1px solid var(--aiub-border)' }}>
                        {renderCell(exam.seat)}
                      </td>
                      <td className="px-3 py-3.5 sm:px-4 sm:py-5 align-middle text-center">
                        <div className="flex justify-center w-full">
                          <ExamTimer startTs={startTs} isTba={isTba} />
                        </div>
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>
      </div>
      
      {disclaimer && (
        <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 p-4 shadow-sm flex gap-3 items-start mt-4">
            <span className="text-[20px] leading-none">⚠️</span>
            <div className="text-[12px] text-rose-400 leading-relaxed font-medium" dangerouslySetInnerHTML={{ __html: disclaimer }} />
        </div>
      )}
    </div>
  );
}

(function mount() {
  if (window.__aiubExamRoutineMounted) return;
  if (!window.location.pathname.toLowerCase().startsWith('/student/examroutineschedule')) return;

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    if (!r.extensionEnabled || r.featureToggles?.['examRoutine'] === false) return;

    let attempts = 0;
    function init() {
      const target = document.getElementById('main-content');
      if (!target) { if (++attempts < 40) setTimeout(init, 300); return; }
      
      const originalContainer = document.querySelector('.margin5');
      if (!originalContainer) { if (++attempts < 40) setTimeout(init, 300); return; }

      if (window.__aiubExamRoutineMounted) return;
      window.__aiubExamRoutineMounted = true;

      // Parse data
      const titleEl = document.querySelector('.margin5 h3');
      const title = titleEl ? titleEl.textContent.trim() : 'Exam Routine Viewer';

      const disclaimerEl = document.querySelector('.margin5 .alert-danger b');
      let disclaimer = disclaimerEl ? disclaimerEl.innerHTML.trim() : '';
      // Remove leading *** 
      disclaimer = disclaimer.replace(/^\*\*\*\s*/, '');

      const rows = Array.from(document.querySelectorAll('#routineBody tr'));
      const exams = rows.map(row => {
          const cells = row.querySelectorAll('td');
          if (cells.length < 6) return null;
          return {
              section: cells[0].textContent.trim(),
              date: cells[1].textContent.trim(),
              time: cells[2].textContent.trim(),
              room: cells[3].textContent.trim(),
              column: cells[4].textContent.trim(),
              seat: cells[5].textContent.trim(),
          };
      }).filter(Boolean);

      // Hide original table
      originalContainer.style.display = 'none';

      // Create mount point
      const container = document.createElement('div');
      target.appendChild(container);
      
      createRoot(container).render(
        <ExamRoutineView title={title} disclaimer={disclaimer} exams={exams} />
      );
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', init);
    } else {
      init();
    }
  });
})();
