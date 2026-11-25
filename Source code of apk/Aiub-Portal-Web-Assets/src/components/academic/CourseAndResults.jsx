import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import '../../content.css';


const GRADE_COLORS = {
  'A+': '#059669', A: '#10b981', 'B+': '#2563eb', B: '#3b82f6',
  'C+': '#d97706', C: '#f59e0b', 'D+': '#dc2626', D: '#ef4444',
  F: '#991b1b', W: '#6b7280', UW: '#6b7280', '-': '#7c3aed',
};
const gradeColor = (g) => GRADE_COLORS[(g || '-').trim()] || '#6b7280';

function parseGradeScore(text) {
  const m = (text || '').trim().match(/^(\S+)\s*\(([^)]*)\)/);
  return m ? { grade: m[1], score: m[2] } : { grade: (text || '-').trim(), score: '' };
}

function parseMeta(text) {
  return {
    total: (text.match(/Total\s*(?:Mark\s*)?:\s*([\d.]+)/i) || [])[1] || '',
    pass: (text.match(/Pass(?:ing\s*Mark)?\s*:\s*([\d.]+)/i) || [])[1] || '',
    contrib: (text.match(/Contributes\s*:\s*([\d.]+%)/i) || [])[1] || '',
  };
}

function metaLine(m) {
  if (!m.total) return '';
  return `Total: ${m.total} · Pass: ${m.pass} · Contributes: ${m.contrib}`;
}

function parseRow(row) {
  const hEl = row.querySelector('h4, h6');
  if (!hEl) return null;
  const clone = hEl.cloneNode(true);
  clone.querySelectorAll('small, a').forEach((n) => n.remove());
  const name = clone.textContent.trim();
  const metaTxt = hEl.querySelector('small em')?.textContent?.trim() || '';
  const scoreCol = row.querySelector('.col-md-4, .col-sm-4');
  const score = scoreCol?.textContent?.trim() || '';
  return { name, meta: parseMeta(metaTxt), score, isH4: hEl.tagName === 'H4' };
}

function parseTerm(termEl) {
  const bgRow = termEl.querySelector('.row.bg-info');
  if (!bgRow) return null;

  const h4 = bgRow.querySelector('h4');
  const nameClone = h4.cloneNode(true);
  nameClone.querySelectorAll('small').forEach((n) => n.remove());
  const termName = nameClone.textContent.trim();
  const termMeta = parseMeta(h4.querySelector('small em')?.textContent?.trim() || '');
  const gs = parseGradeScore(bgRow.querySelector('.col-md-4 h4, .col-sm-4 h4')?.textContent?.trim() || '-');

  const body = termEl.querySelector('.margin-left-20');
  if (!body) return { termName, termMeta, grade: gs.grade, score: gs.score, sections: [] };

  const sections = [];
  const kids = Array.from(body.children);
  let i = 0;
  while (i < kids.length) {
    const kid = kids[i];
    if (kid.classList.contains('row')) {
      const r = parseRow(kid);
      if (r && r.isH4) {
        const subItems = [];
        if (i + 1 < kids.length && kids[i + 1].classList.contains('margin-left-20')) {
          i++;
          kids[i].querySelectorAll('.row').forEach((sr) => {
            const sub = parseRow(sr);
            if (sub) subItems.push(sub);
          });
        }
        sections.push({ ...r, subItems });
      }
    }
    i++;
  }
  return { termName, termMeta, grade: gs.grade, score: gs.score, sections };
}


function SectionCard({ sec, isMidterm }) {
  const [open, setOpen] = useState(false);
  const scoreColor = isMidterm ? '#059669' : '#d97706';
  const hoverBg = isMidterm ? 'rgba(16, 185, 129, 0.1)' : 'rgba(245, 158, 11, 0.1)';
  const borderColor = isMidterm ? '#6ee7b7' : '#fcd34d';
  const activeBg = open ? hoverBg : 'var(--aiub-card-alpha)';

  return (
    <div 
      className="rounded-xl border overflow-hidden shadow-sm transition-all duration-300 aiub-section-card"
      style={{ 
        marginBottom: 10, 
        background: activeBg,
        borderColor: borderColor,
        borderWidth: '1px'
      }}
    >
      <div
        className="flex justify-between items-center gap-2 px-3.5 py-3 cursor-pointer select-none transition-colors duration-200"
        style={{ background: hoverBg }}
        onClick={() => setOpen((v) => !v)}
      >
        <div className="min-w-0 flex-1 pr-2">
          <div className="text-[13px] sm:text-[14px] font-semibold break-words" style={{ color: 'var(--aiub-text)' }}>{sec.name}</div>
          {sec.meta.total && <div className="text-[11px] mt-1" style={{ color: 'var(--aiub-text-muted)' }}>{metaLine(sec.meta)}</div>}
        </div>
        <div className="flex items-center gap-2.5 flex-shrink-0">
          <span className="text-[15px] sm:text-[16px] font-bold whitespace-nowrap" style={{ color: scoreColor }}>{sec.score}</span>
          <span 
            className="text-[12px] transition-transform duration-300"
            style={{ color: scoreColor, transform: open ? 'rotate(180deg)' : 'rotate(0deg)' }}
          >▼</span>
        </div>
      </div>

      <div style={{ display: open ? 'block' : 'none', maxHeight: open ? '500px' : '0', opacity: open ? 1 : 0, overflow: 'hidden', transition: 'all 0.3s ease-in-out' }}>
        <div className="px-3.5 pb-3">
          <div className="w-full h-[1px] mb-2" style={{ background: 'var(--aiub-border)' }}></div>
          {sec.subItems.length === 0
            ? <p className="text-[12px] italic text-center py-2" style={{ color: 'var(--aiub-text-subtle)' }}>No sub-items.</p>
            : sec.subItems.map((sub, i) => (
              <div 
                key={i} 
                className="flex justify-between items-center gap-2 px-3 py-2 rounded-lg mb-1 shadow-sm transition-colors"
                style={{ background: hoverBg }}
              >
                <div className="min-w-0 flex-1">
                  <div className="text-[12.5px] sm:text-[13px] font-medium break-words" style={{ color: 'var(--aiub-text-body)' }}>{sub.name}</div>
                  {sub.meta.total && <div className="text-[11px] mt-0.5" style={{ color: 'var(--aiub-text-subtle)' }}>{metaLine(sub.meta)}</div>}
                </div>
                <span className="text-[13px] sm:text-[14px] font-bold pl-2 flex-shrink-0 whitespace-nowrap" style={{ color: scoreColor }}>{sub.score}</span>
              </div>
            ))
          }
        </div>
      </div>
    </div>
  );
}

function TermCard({ term }) {
  const [open, setOpen] = useState(true);
  const isMidterm = term.termName.toLowerCase().includes('midterm');

  const cardGradient = 'var(--aiub-nav-bg)';

  const borderColor = isMidterm ? '#3b82f6' : '#6366f1';
  const labelBg = isMidterm ? '#dbeafe' : '#e0e7ff';
  const labelText = isMidterm ? '#1e40af' : '#3730a3';
  const chevronColor = isMidterm ? '#2563eb' : '#4f46e5';

  return (
    <div 
      className="rounded-xl mb-5 overflow-hidden transition-all duration-300 shadow-sm hover:shadow-md aiub-term-card"
      style={{
        background: cardGradient,
        // border: `1.5px solid ${borderBgColor}`,
        borderLeft: `6px solid ${borderColor}`
      }}
    >
      <div
        className="flex justify-between items-center flex-wrap gap-3 px-4 py-3.5 sm:px-5 sm:py-4 cursor-pointer select-none"
        onClick={() => setOpen((v) => !v)}
      >
        <div className="flex items-center gap-2.5 min-w-0 flex-1">
          <span 
            className="text-[11px] font-extrabold uppercase tracking-wider px-2.5 py-1 rounded-md shadow-sm flex-shrink-0"
            style={{ backgroundColor: labelBg, color: labelText }}
          >
            {isMidterm ? 'Midterm' : 'Final'}
          </span>
          <div className="min-w-0">
            <div className="text-[15px] sm:text-[16px] font-bold break-words" style={{ color: 'var(--aiub-text)' }}>{term.termName}</div>
            {term.termMeta.total && <div className="text-[11.5px] sm:text-[12px] mt-0.5" style={{ color: 'var(--aiub-text-muted)' }}>{metaLine(term.termMeta)}</div>}
          </div>
        </div>
        <div className="flex items-center gap-3 flex-shrink-0">
          {term.score && term.score !== '-' && <span className="text-[13px] sm:text-[14px] font-medium px-2 py-0.5 rounded-md" style={{ color: 'var(--aiub-text-body)', background: 'var(--aiub-card-alpha)' }}>{term.score}</span>}
          <span className="text-[22px] sm:text-[26px] font-extrabold leading-none drop-shadow-sm" style={{ color: gradeColor(term.grade) }}>{term.grade}</span>
          <span 
            className="text-[12px] transition-transform duration-300"
            style={{ color: chevronColor, transform: open ? 'rotate(180deg)' : 'rotate(0deg)' }}
          >▼</span>
        </div>
      </div>

      <div style={{ display: open ? 'block' : 'none', maxHeight: open ? '2000px' : '0', opacity: open ? 1 : 0, overflow: 'hidden', transition: 'all 0.3s ease-in-out' }}>
        <div className="px-3.5 pb-4 sm:px-5 sm:pb-5">
          {term.sections.length === 0
            ? <p className="text-[13px] italic text-center py-4 rounded-lg" style={{ color: 'var(--aiub-text-subtle)', background: 'var(--aiub-card-alpha)' }}>No data available yet.</p>
            : term.sections.map((sec, i) => <SectionCard key={i} sec={sec} isMidterm={isMidterm} />)
          }
        </div>
      </div>
    </div>
  );
}

function CourseAndResultsView({ sectionOpts, semesterOpts, courseName, courseMeta, teacherText, finalGs, terms, onSectionChange, onSemesterChange }) {
  return (
    <div className="text-[14px] font-sans px-1 w-full" style={{ boxSizing: 'border-box', color: 'var(--aiub-text)' }}>
      {/* Filter bar */}
      <div className="flex gap-3 flex-wrap mb-5 items-end p-3.5 sm:p-4 rounded-2xl border shadow-sm aiub-cr-filter-bar" style={{ background: 'var(--aiub-card-bg)', borderColor: 'var(--aiub-border)' }}>
        <div className="flex flex-col gap-1.5 flex-1 min-w-0" style={{ flex: '1 1 200px' }}>
          <span className="text-[11px] font-bold uppercase tracking-wider ml-1" style={{ color: 'var(--aiub-text-muted)' }}>Course</span>
          <select
            className="border rounded-lg px-3 py-2.5 text-[13px] sm:text-[14px] font-medium cursor-pointer outline-none focus:border-emerald-400 w-full max-w-full transition-all shadow-sm"
            style={{ background: 'var(--aiub-card-soft)', color: 'var(--aiub-text)', borderColor: 'var(--aiub-border)' }}
            onChange={(e) => onSectionChange(e.target.value)}
            defaultValue={sectionOpts.find((o) => o.selected)?.value || ''}
          >
            {sectionOpts.map((o) => <option key={o.value} value={o.value}>{o.text}</option>)}
          </select>
        </div>
        <div className="flex flex-col gap-1.5 flex-1 min-w-0" style={{ flex: '1 1 150px' }}>
          <span className="text-[11px] font-bold uppercase tracking-wider ml-1" style={{ color: 'var(--aiub-text-muted)' }}>Semester</span>
          <select
            className="border rounded-lg px-3 py-2.5 text-[13px] sm:text-[14px] font-medium cursor-pointer outline-none focus:border-emerald-400 w-full max-w-full transition-all shadow-sm"
            style={{ background: 'var(--aiub-card-soft)', color: 'var(--aiub-text)', borderColor: 'var(--aiub-border)' }}
            onChange={(e) => onSemesterChange(e.target.value)}
            defaultValue={semesterOpts.find((o) => o.selected)?.value || ''}
          >
            {semesterOpts.map((o) => <option key={o.value} value={o.value}>{o.text}</option>)}
          </select>
        </div>
      </div>

      {/* Course card */}
      <div className="flex flex-wrap sm:flex-nowrap justify-between items-center gap-4 border rounded-2xl px-4 py-4 sm:px-6 sm:py-5 mb-6 shadow-sm relative overflow-hidden aiub-course-results-card" style={{ background: 'var(--aiub-nav-bg)', borderColor: 'var(--aiub-border-blue)' }}>
        <div className="relative z-10 min-w-0 flex-1">
          <div className="text-[17px] sm:text-[20px] font-extrabold mb-1.5 drop-shadow-sm break-words" style={{ color: 'var(--aiub-heading)' }}>{courseName}</div>
          {courseMeta.total && <div className="text-[12px] sm:text-[13px] mb-2 font-medium" style={{ color: 'var(--aiub-text-muted)' }}>{metaLine(courseMeta)}</div>}
          {teacherText && <div className="text-[12px] sm:text-[13px] border inline-block px-2.5 py-1 rounded-md shadow-sm break-words max-w-full aiub-cr-teacher" style={{ color: 'var(--aiub-text-body)', background: 'var(--aiub-card-alpha)', borderColor: 'var(--aiub-border)' }}>
            <span className="mr-1.5 opacity-80">👨‍🏫</span>{teacherText}
          </div>}
        </div>
        <div className="text-right whitespace-nowrap flex-shrink-0 relative z-10 px-4 py-2.5 sm:px-5 sm:py-3 rounded-xl border shadow-sm aiub-cr-grade-pill" style={{ background: 'var(--aiub-card-alpha)', borderColor: 'var(--aiub-border-blue)' }}>
          <div className="text-[28px] sm:text-[36px] font-black leading-none drop-shadow-sm" style={{ color: gradeColor(finalGs.grade) }}>
            {finalGs.grade}
          </div>
          {finalGs.score && finalGs.score !== '-' && (
            <div className="text-[13px] sm:text-[14px] font-medium mt-1" style={{ color: 'var(--aiub-text-muted)' }}>{finalGs.score}</div>
          )}
          <div className="text-[10px] sm:text-[11px] font-bold uppercase tracking-wider mt-1" style={{ color: 'var(--aiub-text-subtle)' }}>Final Grade</div>
        </div>
      </div>

      {/* Term cards */}
      <div className="space-y-2">
        {terms.map((term, i) => <TermCard key={i} term={term} />)}
      </div>
    </div>
  );
}


(function mount() {
  if (window.__aiubCourseResultsMounted) return;
  const p = window.location.pathname.toLowerCase();
  if (!p.startsWith('/student/course') || p.includes('/print')) return;

  chrome.storage.sync.get({ extensionEnabled: true, featureToggles: {} }, (r) => {
    if (!r.extensionEnabled || r.featureToggles?.['courseAndResults'] === false) return;

    let attempts = 0;
    function init() {
      const listGroup = document.querySelector('#main-content .panel-body .list-group');
      if (!listGroup || !listGroup.querySelector('.list-group-item.active')) {
        if (++attempts < 40) setTimeout(init, 200); return;
      }

      if (window.__aiubCourseResultsMounted) return;
      window.__aiubCourseResultsMounted = true;

      const panelBody = document.querySelector('#main-content .panel-body');
      const sectionDdEl = document.getElementById('SectionDropDown');
      const semesterDdEl = document.getElementById('SemesterDropDown');
      if (!panelBody || !sectionDdEl || !semesterDdEl) return;

      const activeItem = listGroup.querySelector('.list-group-item.active');
      const courseName = activeItem.querySelector('label')?.textContent?.trim() || '';
      const courseMetaTxt = activeItem.querySelector('em')?.textContent?.trim() || '';
      const courseMeta = parseMeta(courseMetaTxt);

      let teacherText = '';
      activeItem.querySelectorAll('.col-md-8 em, .col-sm-4 em').forEach((el) => {
        const t = el.textContent.replace(/Course Teacher\(s\):/i, '').trim();
        if (t) teacherText = t;
      });

      const finalGradeRaw = activeItem.querySelector('.col-md-4 h4, .col-sm-4 h4')?.textContent?.trim() || '-';
      const finalGs = parseGradeScore(finalGradeRaw);

      const termEls = listGroup.querySelectorAll('.list-group-item:not(.active) .margin-l5.list-group-item');
      const terms = Array.from(termEls).map(parseTerm).filter(Boolean);

      const sectionOpts = [...sectionDdEl.querySelectorAll('option')].map((o) => ({ value: o.value, text: o.textContent.trim(), selected: o.selected }));
      const semesterOpts = [...semesterDdEl.querySelectorAll('option')].map((o) => ({ value: o.value, text: o.textContent.trim(), selected: o.selected }));

      const panel = panelBody.closest('.panel');
      if (panel) {
        panel.style.cssText = 'border:none!important;box-shadow:none!important;background:transparent!important';
        const heading = panel.querySelector('.panel-heading');
        if (heading) heading.style.display = 'none';
      }
      panelBody.style.cssText = 'padding:16px 4px!important;background:transparent!important;border:none!important;box-shadow:none!important';
      panelBody.innerHTML = '';

      const root = document.createElement('div');
      panelBody.appendChild(root);
      createRoot(root).render(
        <CourseAndResultsView
          sectionOpts={sectionOpts}
          semesterOpts={semesterOpts}
          courseName={courseName}
          courseMeta={courseMeta}
          teacherText={teacherText}
          finalGs={finalGs}
          terms={terms}
          onSectionChange={(val) => { if (val) window.location.href = val; }}
          onSemesterChange={(val) => { if (val) window.location.href = val; }}
        />
      );
    }

    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', init);
    } else {
      init();
    }
  });
})();
