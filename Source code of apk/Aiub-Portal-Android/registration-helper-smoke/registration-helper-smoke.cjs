const fs=require('node:fs');
const path=require('node:path');
const assert=require('node:assert/strict');
const {JSDOM}=require('jsdom');
const androidRoot=path.resolve(__dirname,'..');
const scriptsSource=fs.readFileSync(path.join(androidRoot,'app/src/main/java/com/alphax/aiubportal/ui/portal/RegistrationHelperScripts.kt'),'utf8');
const sessionSource=fs.readFileSync(path.join(androidRoot,'app/src/main/java/com/alphax/aiubportal/ui/portal/PortalWebSession.kt'),'utf8');
function extractKotlinRawString(marker){
 const markerAt=scriptsSource.indexOf(marker);
 assert.notEqual(markerAt,-1,`Kotlin raw string marker not found: ${marker}`);
 const bodyAt=markerAt+marker.length;
 const closeAt=scriptsSource.indexOf('"""',bodyAt);
 assert.notEqual(closeAt,-1,`Kotlin raw string was not closed: ${marker}`);
 const lines=scriptsSource.slice(bodyAt,closeAt).split(/\r?\n/);
 while(lines.length&&lines[0].trim()==='')lines.shift();
 while(lines.length&&lines[lines.length-1].trim()==='')lines.pop();
 const indent=Math.min(...lines.filter(line=>line.trim()).map(line=>line.length-line.trimStart().length));
 return lines.map(line=>line.slice(indent)).join('\n').replace(/\$\{'\$'\}/g,()=>'$');
}
const template=extractKotlinRawString('val template = """');
const surveyScript=extractKotlinRawString('val SURVEY_PAGE = """');
function visibleSetup(d){
  Object.defineProperty(d.window.HTMLElement.prototype,'offsetWidth',{configurable:true,get(){return 100;}});
  Object.defineProperty(d.window.HTMLElement.prototype,'offsetHeight',{configurable:true,get(){return 24;}});
  d.window.HTMLElement.prototype.getClientRects=function(){return [{width:100,height:24}];};
}
function titleOf(section){return section.Title;}
function makeRow(course){
  const sectionRows=(course.RegisterableSections||[]).map((s,i)=>`<tr ng-repeat="s in rc.RegisterableSections"><td><input type="checkbox" ng-model="s.Registered" ng-change="RegisterUnregisterSection(s)"></td><td><span>${String(s.ClassID||String(i+1).padStart(5,'0'))}</span></td><td>|&nbsp;<span>${titleOf(s)}</span>&nbsp;|</td><td>[${s.StudentCount}/${s.Capacity}]</td><td>${s.Routine||''}</td></tr>`).join('');
  const timer=Number(course.Timer||0);
  return `<div class="padding10" ng-repeat="rc in Registration.RegisterableCourses | filter:{CurriculumID:c.ID}" data-course="${course.Title}"><label>${course.Title}&nbsp;&nbsp;&nbsp;<span class="label label-primary">3-0-0</span>&nbsp;&nbsp;&nbsp;<span class="label label-warning">None</span>&nbsp;&nbsp;&nbsp;<a href="#" class="label label-success" ng-click="LoadSections(rc)">Load Section</a>&nbsp;&nbsp;&nbsp;<span ng-show="rc.LoadTime" class="text-info">[ You will be able to press 'Load Section' after <b>${timer} seconds</b> ]</span></label><div ng-show="!rc.RegisterableSections.length && rc.LoadSection==false">Sections have not yet loaded.</div><table class="offered-section">${sectionRows}</table></div>`;
}
function buildDom(courses, options={}){
 const html=`<div ng-app="aiub" ng-controller="Registration2Controller" ng-init="Init('/')" id="root"><div ng-show="Timer==0" id="zero"><fieldset>${courses.map(makeRow).join('')}</fieldset></div><div ng-show="Timer>0" class="alert-info">Your registration will start within <span>${options.globalTimer||0} seconds</span>.</div></div>`;
 const d=new JSDOM(html,{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'}); visibleSetup(d);
 const map=new WeakMap(); const root=d.window.document.querySelector('#root');
 const rootScope={Timer:options.globalTimer??0,Registration:{RegisterableCourses:courses}}; map.set(root,rootScope);
 const loadClicks=[], checked=[], finalClicks=[];
 for(const course of courses){
   const row=d.window.document.querySelector(`[data-course="${course.Title}"]`); const rowScope={rc:course,$parent:rootScope}; map.set(row,rowScope);
   const load=row.querySelector('[ng-click*="LoadSections"]'); load.addEventListener('click',e=>{e.preventDefault();loadClicks.push(course.Title);});
   Array.from(row.querySelectorAll('input[type=checkbox]')).forEach((input,sectionIndex)=>{
      const tr=input.closest('tr');
      const section=course.RegisterableSections[sectionIndex];
      map.set(input,{s:section,$parent:rowScope});
      input.checked=!!section.Registered;
      input.addEventListener('change',()=>{section.Registered=input.checked;if(input.checked)checked.push(`${course.Title}:${section.Title}`);});
   });
 }
 const guard=d.window.document.createElement('a'); guard.textContent='Confirm Pre-Registration'; guard.href='#'; guard.addEventListener('click',()=>finalClicks.push('confirm')); root.appendChild(guard);
 d.window.angular={element(el){return {scope(){for(let x=el;x;x=x.parentElement)if(map.has(x))return map.get(x);return null;}}}};
 return {d,loadClicks,checked,finalClicks,rootScope};
}
function run(courses, plan, options={}){
 const {d,...rest}=buildDom(courses,options);
 if(Number.isFinite(options.now))d.window.Date.now=()=>options.now;
 const config=JSON.stringify({version:1,courses:plan});
 const runtime=JSON.stringify(options.runtime||{finished:{},loadTimes:{},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}});
 const script=template.replace('__CONFIG__',JSON.stringify(config)).replace('__RUNTIME__',JSON.stringify(runtime));
 const result=JSON.parse(d.window.eval(script));
 return {result,d,...rest};
}
const baseSections='ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').map((Title,i)=>({Title,ClassID:String(926+i).padStart(5,'0'),Registered:false,StudentCount:i===0?7:8,Capacity:40,Routine:'Sun 1:15 PM Theory'}));
const sections=()=>baseSections.map(s=>({...s}));
{
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:58,LoadTime:'2026-12-01T00:00:00Z',LoadSection:true,RegisterableSections:sections()};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['B','A']}]);
 assert.equal(out.result.kind,'batch-progress');
 assert.deepEqual(out.result.selections.map(x=>x.section),['B']);
 assert.equal(out.result.loads.length,0,'must not click Load Section when portal section rows are already populated');
 assert.deepEqual(out.checked,['PRINCIPLES OF ACCOUNTING:B']);
 assert.deepEqual(out.finalClicks,[],'must not submit final registration');
}
{
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:sections().map((s,i)=>({...s,StudentCount:i===0?40:s.StudentCount}))};
 const out=run([course],[{name:'principles of accounting',sections:['A','B']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['B'],'fallback to next preferred available section when A is full');
}
{
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:sections()};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['AA','B']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['B'],'fallback when the first preference is not in the portal data');
}
{
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:5,LoadSection:true,RegisterableSections:sections()};
 const plan=[{name:'PRINCIPLES OF ACCOUNTING',sections:['AA']}];
 const waiting=run([course],plan);
 assert.equal(waiting.result.completed.length,0,'unavailable preferences remain active until Stop or a later refresh finds them');
 assert.equal(waiting.result.allComplete,false,'the helper must not finish while any preferred section is unavailable');
 assert.equal(waiting.result.waiting[0].type,'cooldown');
 assert.equal(waiting.result.loads.length,0,'respect this course’s active Load Section countdown');
 course.Timer=0;
 const refresh=run([course],plan);
 assert.deepEqual(refresh.result.loads.map(x=>x.course),['PRINCIPLES OF ACCOUNTING'],'reload the section list as soon as the course cooldown ends');
 const loadAt=Date.now();
 const runtime={finished:{},loadTimes:{'PRINCIPLES OF ACCOUNTING':loadAt},selectionAttempts:{},cooldownObservedAt:{}};
 const nextCooldown=run([course],plan,{runtime});
 assert.equal(nextCooldown.result.waiting[0].type,'cooldown','a refresh starts a fresh per-course cooldown');
 assert.equal(nextCooldown.result.completed.length,0,'remain active across consecutive unavailable-section retries');
 assert.equal(nextCooldown.result.loads.length,0);
 runtime.loadTimes['PRINCIPLES OF ACCOUNTING']=loadAt-60_001;
 const anotherRefresh=run([course],plan,{runtime});
 assert.deepEqual(anotherRefresh.result.loads.map(x=>x.course),['PRINCIPLES OF ACCOUNTING'],'retry again after each cooldown until the preferred section appears');
 assert.equal(anotherRefresh.result.completed.length,0,'never mark the course complete just because another retry was needed');
 course.RegisterableSections.push({Title:'AA',ClassID:'00999',Registered:false,StudentCount:1,Capacity:40});
 const found=run([course],plan);
 assert.deepEqual(found.result.selections.map(x=>x.section),['AA'],'continue until a preferred section appears');
}
{
 const courseName='LOAD TIMER TEST COURSE';
 const plan=[{name:courseName,sections:['A']}];
 const course={Title:courseName,Timer:0,LoadSection:false,RegisterableSections:[]};
 const startAt=10_000_000;
 const first=run([course],plan,{now:startAt});
 assert.deepEqual(first.result.loads.map(x=>x.course),[courseName],'the helper may request an initial section load');
 const pending=run([course],plan,{now:startAt+600,runtime:{finished:{},loadTimes:{[courseName]:startAt+600},loadAttempts:{[courseName]:startAt},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.equal(pending.result.loads.length,0,'do not retry before checking for a portal timer reset');
 assert.equal(pending.result.waiting[0].type,'load-confirmation','a zero timer is not proof of a successful load');
 const retry=run([course],plan,{now:startAt+3_001,runtime:{finished:{},loadTimes:{[courseName]:startAt+3_001},loadAttempts:{[courseName]:startAt},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.deepEqual(retry.result.loads.map(x=>x.course),[courseName],'retry after the portal timer fails to restart');
 assert.equal(retry.result.loads[0].retry,true);
 assert.equal(retry.result.waiting.some(item=>item.type==='cooldown'),false,'a local click timestamp must not create a fake 60-second cooldown');
}
{
 const courseName='CONFIRMED LOAD COURSE';
 const plan=[{name:courseName,sections:['A']}];
 const startAt=20_000_000;
 const course60={Title:courseName,Timer:60,LoadSection:true,RegisterableSections:[]};
 const firstSample=run([course60],plan,{now:startAt+250,runtime:{finished:{},loadTimes:{},loadAttempts:{[courseName]:startAt},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.equal(firstSample.result.waiting[0].type,'load-confirmation');
 assert.deepEqual(firstSample.result.loadTimerObservations.map(item=>item.seconds),[60],'capture the real per-course timer near 60');
 const course59={Title:courseName,Timer:59,LoadSection:true,RegisterableSections:[]};
 const confirmed=run([course59],plan,{now:startAt+1_250,runtime:{finished:{},loadTimes:{},loadAttempts:{[courseName]:startAt},loadTimerObservations:{[courseName]:firstSample.result.loadTimerObservations[0]},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.deepEqual(confirmed.result.confirmedLoads.map(item=>item.course),[courseName],'accept the load only after the observed portal timer decreases');
 assert.equal(confirmed.result.confirmedLoads[0].remainingMs,59_000);
 assert.equal(confirmed.result.waiting[0].type,'cooldown','wait out the confirmed portal countdown before continuing this course');
 assert.deepEqual(confirmed.result.selections,[]);
 const available={Title:courseName,Timer:58,LoadSection:true,RegisterableSections:sections()};
 const stillWaiting=run([available],plan,{now:startAt+2_250,runtime:{finished:{},loadTimes:{[courseName]:startAt+250},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.deepEqual(stillWaiting.result.selections,[],'do not select sections while the helper-confirmed portal countdown is active');
 assert.equal(stillWaiting.result.waiting[0].type,'cooldown');
 const expired={Title:courseName,Timer:0,LoadSection:true,RegisterableSections:sections()};
 const resumed=run([expired],plan,{now:startAt+60_251,runtime:{finished:{},loadTimes:{[courseName]:startAt+250},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}}});
 assert.deepEqual(resumed.result.selections.map(item=>item.section),['A'],'continue after the confirmed per-course cooldown finishes');
}
{
 const selected=sections().map(s=>({...s,Registered:s.Title==='C'}));
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:selected};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['A','B']}]);
 assert.equal(out.result.completed[0].outcome,'skipped');
 assert.match(out.result.completed[0].reason,/already selected/);
 assert.deepEqual(out.checked,[],'do not change an existing different selection');
}
{
 const duplicateBs=[
  {Title:'A',ClassID:'00926',Registered:false,StudentCount:7,Capacity:40},
  {Title:'B',ClassID:'00927',Registered:false,StudentCount:8,Capacity:40},
  {Title:'B',ClassID:'00892',Registered:false,StudentCount:13,Capacity:40},
  {Title:'C',ClassID:'00893',Registered:false,StudentCount:6,Capacity:40}
 ];
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:5,LoadTime:'2026-12-01T00:00:00Z',LoadSection:true,RegisterableSections:duplicateBs};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['B','A']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['B'],'the first available B row must win over the fallback A');
 assert.equal(course.RegisterableSections.find(x=>x.Registered).ClassID,'00927','duplicate-title ties follow portal display order');
 assert.equal(out.result.loads.length,0,'existing B rows remain selectable during the Load Section cooldown');
}
{
 const duplicateBs=[
  {Title:'A',ClassID:'00926',Registered:false,StudentCount:7,Capacity:40},
  {Title:'B',ClassID:'00927',Registered:false,StudentCount:40,Capacity:40},
  {Title:'B',ClassID:'00892',Registered:false,StudentCount:13,Capacity:40}
 ];
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:duplicateBs};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['B','A']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['B']);
 assert.equal(course.RegisterableSections.find(x=>x.Registered).ClassID,'00892','try the next same-title row before falling back');
}
{
 const duplicateBs=[
  {Title:'A',ClassID:'00926',Registered:false,StudentCount:7,Capacity:40},
  {Title:'B',ClassID:'00927',Registered:false,StudentCount:40,Capacity:40},
  {Title:'B',ClassID:'00892',Registered:false,StudentCount:40,Capacity:40}
 ];
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:duplicateBs};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['B','A']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['A'],'fallback to A only after every B row is unavailable');
}
{
 const a={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:sections()};
 const duplicate={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:sections()};
 const out=run([a,duplicate],[{name:'PRINCIPLES OF ACCOUNTING',sections:['A']}]);
 assert.equal(out.result.completed[0].outcome,'skipped');
 assert.match(out.result.completed[0].reason,/more than one exact course-title match/);
 assert.deepEqual(out.checked,[],'ambiguous duplicate course names must not be selected');
}
{
 const course={Title:'OTHER COURSE',Timer:0,LoadSection:true,RegisterableSections:[]};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['A']}]);
 assert.equal(out.result.completed[0].outcome,'skipped');
 assert.match(out.result.completed[0].reason,/No exact portal course-title match/);
}
{
 const fast={Title:'FAST COURSE',Timer:0,LoadSection:true,RegisterableSections:[{Title:'B',Registered:false,StudentCount:1,Capacity:20}]};
 const waiting={Title:'WAITING COURSE',Timer:58,LoadTime:'2026-12-01T00:00:00Z',LoadSection:false,RegisterableSections:[]};
 const load={Title:'LOAD COURSE',Timer:0,LoadSection:false,RegisterableSections:[]};
 const out=run([fast,waiting,load],[{name:'FAST COURSE',sections:['B']},{name:'WAITING COURSE',sections:['A']},{name:'LOAD COURSE',sections:['C']}]);
 assert.deepEqual(out.result.selections.map(x=>`${x.course}:${x.section}`),['FAST COURSE:B']);
 assert.deepEqual(out.result.loads.map(x=>x.course),['LOAD COURSE']);
 assert.equal(out.result.waiting[0].course,'WAITING COURSE');
 assert.deepEqual(out.loadClicks,['LOAD COURSE']);
}
{
 const login=new JSDOM('<form id="loginForm"><input name="UserName"></form>',{url:'https://portal.aiub.edu/',runScripts:'dangerously'});
 assert.equal(JSON.parse(login.window.eval(surveyScript)).page,'login');
}
{
 const selectPage=new JSDOM('<div>Loading Registration...</div>',{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'});
 visibleSetup(selectPage);
 const waiting=JSON.parse(selectPage.window.eval(surveyScript));
 assert.equal(waiting.page,'loading');
 assert.equal(waiting.timer,null);
 assert.equal(waiting.refreshProtected,false);
}
{
 const timerPage=new JSDOM('<div class="alert-info">Your registration will start within 44 seconds. Please do not refresh this page otherwise you will have to wait for another 60 seconds.</div>',{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'});
 visibleSetup(timerPage);
 const waiting=JSON.parse(timerPage.window.eval(surveyScript));
 assert.equal(waiting.page,'loading');
 assert.equal(waiting.timer,44,'the displayed server countdown is detected even before the Angular course controller appears');
 assert.equal(waiting.refreshProtected,true,'a visible do-not-refresh banner protects the countdown');
 const staleScope=new JSDOM('<div ng-controller="Registration2Controller"><div class="alert-info">Your registration will start within 44 seconds.</div></div>',{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'});
 visibleSetup(staleScope);
 staleScope.window.angular={element:()=>({scope:()=>({Timer:0})})};
 const staleState=JSON.parse(staleScope.window.eval(surveyScript));
 assert.equal(staleState.timer,44,'visible server countdown takes precedence over a stale zero in an Angular scope');
 const config=JSON.stringify({version:1,courses:[{name:'A COURSE',sections:['A']}]});
 const runtime=JSON.stringify({finished:{},loadTimes:{},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}});
 const processResult=JSON.parse(staleScope.window.eval(template.replace('__CONFIG__',JSON.stringify(config)).replace('__RUNTIME__',JSON.stringify(runtime))));
 assert.equal(processResult.kind,'waiting-timer','course processing also honors the visible server countdown');
 assert.equal(processResult.timer,44);
 const unparsedTimer=new JSDOM('<div role="status">Please do not refresh this page or you will have to wait another 60 seconds.</div>',{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'});
 visibleSetup(unparsedTimer);
 const protectedState=JSON.parse(unparsedTimer.window.eval(surveyScript));
 assert.equal(protectedState.timer,null);
 assert.equal(protectedState.refreshProtected,true,'even a countdown warning without a parsed number prevents a destructive refresh');
}
{
 const notSlot=new JSDOM('<div class="alert-warning">Today is not your slot</div><button>Next</button>',{url:'https://portal.aiub.edu/Student/Registration/Start',runScripts:'dangerously'});
 visibleSetup(notSlot);
 const state=JSON.parse(notSlot.window.eval(surveyScript));
 assert.equal(state.page,'first');
 assert.equal(state.notSlot,true,'slot-warning text is reported for status only');
 assert.equal(state.refreshProtected,false,'a not-slot page remains eligible for the scheduled direct-link retry');
 const session=sessionSource;
 const startBlock=session.slice(session.indexOf('fun startRegistrationHelper()'),session.indexOf('fun stopRegistrationHelper()'));
 assert.match(session,/REGISTRATION_SELECT2_URL = "https:\/\/portal\.aiub\.edu\/Student\/Registration\/Select2"/,'the retry target is the exact official Select2 route');
 assert.match(startBlock,/REGISTRATION_SELECT2_URL/,'Start opens the exact Select2 route directly');
 assert.match(startBlock,/webView\.loadUrl\(REGISTRATION_SELECT2_URL\)/,'Start navigates without clicking Registration or Next');
 assert.doesNotMatch(startBlock,/CLICK_REGISTRATION|CLICK_NEXT/,'the direct route skips both navigation clicks');
 const retryStart=session.indexOf('private fun retryRegistrationSelect2IfNeeded');
 const retryEnd=session.indexOf('private fun runRegistrationHelperCourseTick',retryStart);
 const retryBlock=session.slice(retryStart,retryEnd);
 assert.match(retryBlock,/REGISTRATION_SELECT2_RETRY_INTERVAL_MS\s*-\s*elapsed/,'direct-link attempts are rate-limited to the five-second interval');
 assert.match(retryBlock,/webView\.loadUrl\(REGISTRATION_SELECT2_URL\)/,'redirects and missing timers retry the exact official link');
 assert.match(retryBlock,/isAiubPortalUrl\(currentUrl\)/,'automatic retries stay on the official AIUB portal host');
 const timerStart=session.indexOf('private fun handleRegistrationTimerObservation');
 const timerEnd=session.indexOf('private fun retryRegistrationSelect2IfNeeded',timerStart);
 const timerBlock=session.slice(timerStart,timerEnd);
 assert.match(timerBlock,/registrationHelperDirectRetryEnabled = false/,'a detected countdown disables direct-link retries');
 assert.match(timerBlock,/if \(refreshProtected\)/,'the visible portal warning protects the page from refresh');
 assert.match(timerBlock,/do not refresh/,'the timer status warns the user to keep the page open');
}
{
 function runDialog(message){
  const d=new JSDOM(`<div ng-controller="Registration2Controller" id="root"><div class="modal" role="dialog"><p>${message}</p><button id="ok">OK</button></div></div>`,{url:'https://portal.aiub.edu/Student/Registration/Select2',runScripts:'dangerously'});
  visibleSetup(d);
  const scope={Timer:0,Registration:{RegisterableCourses:[]}};
  d.window.angular={element:()=>({scope:()=>scope})};
  let clicked=0;
  d.window.document.querySelector('#ok').addEventListener('click',()=>clicked++);
  const config=JSON.stringify({version:1,courses:[{name:'A COURSE',sections:['A']}]});
  const runtime=JSON.stringify({finished:{},loadTimes:{},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}});
  const script=template.replace('__CONFIG__',JSON.stringify(config)).replace('__RUNTIME__',JSON.stringify(runtime));
  return {result:JSON.parse(d.window.eval(script)),clicked};
 }
 const info=runDialog('To view the available sections for each course, kindly click the "Load Section" button.');
 assert.equal(info.result.kind,'known-dialog-dismissed');
 assert.equal(info.result.dialog,'info');
 assert.equal(info.clicked,1);
 const cooldown=runDialog('Sorry! You will be able to press "Load Section" after 0 seconds.');
 assert.equal(cooldown.result.kind,'known-dialog-dismissed');
 assert.equal(cooldown.result.dialog,'cooldown');
 assert.equal(cooldown.clicked,1,'the zero-second cooldown notice is dismissed before the helper retries');
 const session=sessionSource;
 const dialogStart=session.indexOf('"known-dialog-dismissed" ->');
 const dialogEnd=session.indexOf('"batch-progress" ->',dialogStart);
 const cooldownHandler=session.slice(dialogStart,dialogEnd);
 assert.match(cooldownHandler,/registrationHelperLoadAttemptTimes\[course\] = retryAt/,'a cooldown popup leaves the attempt unconfirmed and schedules a retry');
 assert.match(cooldownHandler,/registrationHelperLoadTimerObservations\.clear\(\)/,'a rejected attempt cannot reuse a stale timer sample');
 assert.match(cooldownHandler,/scheduleRegistrationHelperTick\(120L\)/,'the helper checks the page again after closing the popup');
}
{
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:sections()};
 const {d,checked}=buildDom([course]);
 delete d.window.angular;
 const config=JSON.stringify({version:1,courses:[{name:'PRINCIPLES OF ACCOUNTING',sections:['A']}]});
 const runtime=JSON.stringify({finished:{},loadTimes:{},loadAttempts:{},loadTimerObservations:{},selectionAttempts:{},cooldownObservedAt:{}});
 const out=JSON.parse(d.window.eval(template.replace('__CONFIG__',JSON.stringify(config)).replace('__RUNTIME__',JSON.stringify(runtime))));
 assert.deepEqual(out.selections.map(x=>x.section),['A'],'DOM labels must work when Angular debug scopes are unavailable');
 assert.deepEqual(checked,['PRINCIPLES OF ACCOUNTING:A'],'DOM fallback should still dispatch a native checkbox click');
}
{
 const duplicated=sections().map(s=>({...s}));
 duplicated.splice(1,0,{...duplicated[0],ClassID:'99999'});
 const course={Title:'PRINCIPLES OF ACCOUNTING',Timer:0,LoadSection:true,RegisterableSections:duplicated};
 const out=run([course],[{name:'PRINCIPLES OF ACCOUNTING',sections:['A','B']}]);
 assert.deepEqual(out.result.selections.map(x=>x.section),['A'],'duplicate titles remain ordered selectable portal rows');
}

{
 const session=sessionSource;
 assert.match(session,/val confirmedLoads = result\.optJSONArray\("confirmedLoads"\)/,'the session accepts only portal-observed Load Section resets');
 assert.match(session,/registrationHelperLoadTimes\[course\] = now - elapsedSinceReset/,'the cooldown clock begins from the observed portal timer, not the click time');
 assert.match(session,/registrationHelperLoadAttemptTimes\[course\] = now/,'a Load Section click is recorded only as a pending attempt');
 assert.match(session,/loadTimerObservations\.put\(name, JSONObject\(\)\.put\("seconds", observation\.first\)/,'the timer sample is preserved to verify a decrease on the next poll');
 const header=fs.readFileSync(path.join(androidRoot,'app/src/main/java/com/alphax/aiubportal/ui/screens/RegistrationHelperHeader.kt'),'utf8');
 assert.match(header,/onClick = if \(state\.running\) onStop else onStart/,'the running state exposes a manual Stop control');
 assert.match(header,/Text\(if \(state\.running\) "Stop" else "Start"/,'the Stop control remains clearly labeled');
 const stopStart=session.indexOf('fun stopRegistrationHelper()');
 const stopEnd=session.indexOf('fun isRegistrationHelperRunning()',stopStart);
 const stopPublic=session.slice(stopStart,stopEnd);
 assert.match(stopPublic,/stopRegistrationHelperInternal\("Stopped\./,'the Stop control must invoke the explicit stop path');
 const internalStart=session.indexOf('private fun stopRegistrationHelperInternal');
 const internalEnd=session.indexOf('private fun scheduleRegistrationHelperTick',internalStart);
 const stopInternal=session.slice(internalStart,internalEnd);
 assert.match(stopInternal,/registrationHelperGeneration\+\+/,'Stop invalidates any in-flight callback');
 assert.match(stopInternal,/registrationHelperHandler\.removeCallbacksAndMessages\(null\)/,'Stop cancels scheduled retries');
 assert.match(stopInternal,/registrationHelperLoadAttemptTimes\.clear\(\)/,'Stop clears pending Load Section retry attempts');
 assert.match(stopInternal,/registrationHelperLoadTimerObservations\.clear\(\)/,'Stop clears pending countdown observations');
 assert.match(stopInternal,/running = false/,'Stop disables the persistent retry loop');
 const scheduleStart=session.indexOf('private fun scheduleRegistrationHelperTick');
 const scheduleEnd=session.indexOf('private fun tickRegistrationHelper',scheduleStart);
 assert.match(session.slice(scheduleStart,scheduleEnd),/generation == registrationHelperGeneration && registrationHelperState\.value\.running/,'stale callbacks cannot restart polling after Stop');
 assert.match(session,/registrationHelperScrollPauseUntil = now \+ 280L/,'active manual scrolling pauses helper work');
 assert.match(session,/scrollPauseRemaining > 0L/,'scheduled helper ticks yield to the scroll pause');
}

console.log('Registration helper DOM smoke passed: ordered/duplicate selection, direct Select2 entry, five-second route retries, refresh protection, per-course Load Section timer reset/decrease verification, zero-second popup dismissal and retry, real cooldown waits, manual Stop cancellation, and no final submit.');
