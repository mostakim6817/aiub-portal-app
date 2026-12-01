package com.alphax.aiubportal.ui.portal

import org.json.JSONObject

/**
 * Small, allow-listed DOM scripts for the Registration Helper.
 *
 * The saved AIUB Registration2Controller markup exposes the actual data contract:
 * course names come from `rc.Title`; `LoadSections(rc)` populates
 * `rc.RegisterableSections`; section names come from `s.Title`; and each checkbox
 * binds `s.Registered` before calling `RegisterUnregisterSection(s)`. A per-course
 * `rc.Timer` gates another Load Section request, not selection from already-rendered
 * section rows. Repeated titles (for example B on separate ClassIDs) stay as distinct
 * rows; the first available row matching a preferred title is selected. The helper only
 * clicks those section checkboxes / Load Section links.
 */
internal object RegistrationHelperScripts {
    val SURVEY_PAGE = """
        (function(){
          function norm(value){return String(value==null?'':value).trim().replace(/\s+/g,' ').toUpperCase();}
          function textOf(el){return String(el&&el.textContent||'').replace(/\s+/g,' ').trim();}
          function visible(el){
            if(!el)return false;
            var style=window.getComputedStyle(el);
            return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);
          }
          function findRegistrationScope(root){
            if(!root||!window.angular)return null;
            try{
              var scope=window.angular.element(root).scope();
              for(var i=0;scope&&i<12;i++,scope=scope.${'$'}parent){
                if(scope.Registration||scope.Timer!==undefined)return scope;
              }
            }catch(e){}
            return null;
          }
          function portalTimer(scope){
            if(scope&&scope.Timer!==undefined&&scope.Timer!==null&&String(scope.Timer).trim()!==''){
              var timer=Number(scope.Timer);
              if(Number.isFinite(timer))return timer;
            }
            var root=document.querySelector('[ng-controller*="Registration2Controller"]');
            if(root){
              var zeroPanel=Array.from(root.querySelectorAll('[ng-show]')).find(function(el){return String(el.getAttribute('ng-show')||'').replace(/\s+/g,'')==='Timer==0'&&visible(el);});
              if(zeroPanel)return 0;
            }
            var banners=Array.from(document.querySelectorAll('.alert-info'));
            for(var i=0;i<banners.length;i++){
              var match=/your registration will start within\s+(\d+)\s+seconds?/i.exec(textOf(banners[i]));
              if(match)return Number(match[1]);
            }
            return NaN;
          }
          function isHomePath(path){
            return path==='/student'||path==='/student/home'||path.indexOf('/student/home/index')===0;
          }
          function isRegistrationStartPath(path){
            return path==='/student/registration'||path==='/student/registration/start';
          }
          function findGoToRegistration(){
            var controls=Array.from(document.querySelectorAll('a[href],button'));
            return controls.find(function(el){
              if(!visible(el)||norm(el.textContent)!=='GO TO REGISTRATION')return false;
              if(el.tagName!=='A')return true;
              try{return new URL(el.getAttribute('href'),window.location.href).pathname.toLowerCase().replace(/\/+$/,'')==='/student/registration/start';}
              catch(e){return false;}
            })||null;
          }
          var path=String(window.location.pathname||'').toLowerCase().replace(/\/+$/,'')||'/';
          if(document.querySelector('form#loginForm,input[name="UserName"],input[name="Password"],#loginPath')){
            return JSON.stringify({page:'login',url:path});
          }
          var root=document.querySelector('[ng-controller*="Registration2Controller"]');
          if(root){
            var scope=findRegistrationScope(root);
            var courseRows=root.querySelectorAll('[ng-repeat*="RegisterableCourses"],.padding10');
            if(!scope&&!courseRows.length)return JSON.stringify({page:'loading',url:path});
            var timer=portalTimer(scope);
            return JSON.stringify({page:'list',timer:Number.isFinite(timer)?timer:null,url:path});
          }
          if(path==='/student/registration/select2'||path.indexOf('/student/registration/select2/')===0){
            return JSON.stringify({page:'loading',url:path});
          }
          if(isRegistrationStartPath(path)){
            var next=Array.from(document.querySelectorAll('a,button')).some(function(el){return visible(el)&&norm(el.textContent)==='NEXT';});
            return JSON.stringify({page:'first',next:next,url:path});
          }
          if(isHomePath(path)){
            return JSON.stringify({page:'dashboard',registrationLink:!!findGoToRegistration(),url:path});
          }
          if(path.indexOf('/student/registration')===0){
            return JSON.stringify({page:'other-registration',url:path});
          }
          return JSON.stringify({page:'other',url:path});
        })()
    """.trimIndent()

    val CLICK_REGISTRATION_ONCE = """
        (function(){
          try{
            var path=String(window.location.pathname||'').toLowerCase().replace(/\/+$/,'')||'/';
            if(path!=='/student'&&path!=='/student/home'&&path.indexOf('/student/home/index')!==0)return JSON.stringify({clicked:false,reason:'not-home'});
            var norm=function(value){return String(value==null?'':value).trim().replace(/\s+/g,' ').toUpperCase();};
            var visible=function(el){if(!el)return false;var style=window.getComputedStyle(el);return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);};
            var link=Array.from(document.querySelectorAll('a[href],button')).find(function(el){
              if(!visible(el)||norm(el.textContent)!=='GO TO REGISTRATION')return false;
              if(el.tagName!=='A')return true;
              try{return new URL(el.getAttribute('href'),window.location.href).pathname.toLowerCase().replace(/\/+$/,'')==='/student/registration/start';}
              catch(e){return false;}
            });
            if(!link)return JSON.stringify({clicked:false,reason:'not-visible'});
            link.click();
            return JSON.stringify({clicked:true});
          }catch(e){return JSON.stringify({clicked:false,reason:'script-error'});}
        })()
    """.trimIndent()

    val CLICK_NEXT_ONCE = """
        (function(){
          try{
            var path=String(window.location.pathname||'').toLowerCase().replace(/\/+$/,'')||'/';
            if((path!=='/student/registration'&&path!=='/student/registration/start')||document.querySelector('[ng-controller*="Registration2Controller"]'))return JSON.stringify({clicked:false,reason:'not-first-page'});
            var norm=function(value){return String(value==null?'':value).trim().replace(/\s+/g,' ').toUpperCase();};
            var visible=function(el){if(!el)return false;var style=window.getComputedStyle(el);return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);};
            var next=Array.from(document.querySelectorAll('a,button')).find(function(el){return visible(el)&&norm(el.textContent)==='NEXT';});
            if(!next)return JSON.stringify({clicked:false,reason:'not-visible'});
            next.click();
            return JSON.stringify({clicked:true});
          }catch(e){return JSON.stringify({clicked:false,reason:'script-error'});}
        })()
    """.trimIndent()

    fun processCourseList(configJson: String, runtimeJson: String): String {
        val configLiteral = JSONObject.quote(configJson)
        val runtimeLiteral = JSONObject.quote(runtimeJson)
        val template = """
            (function(){
              function result(kind,extra){var out={kind:kind};if(extra)Object.keys(extra).forEach(function(key){out[key]=extra[key];});return JSON.stringify(out);}
              function norm(value){
                var text=String(value==null?'':value);
                if(typeof text.normalize==='function')text=text.normalize('NFKC');
                return text.replace(/[\u200B-\u200D\uFEFF]/g,'').replace(/\s+/g,' ').trim().toUpperCase();
              }
              // Match the portal's actual Angular Title fields to the JSON names. Keep punctuation
              // intact so distinct course names cannot collapse into an unsafe fuzzy match.
              function courseKey(value){return norm(value);}
              function sectionKey(value){return norm(value);}
              function textOf(el){return String(el&&el.textContent||'').replace(/\s+/g,' ').trim();}
              function visible(el){
                if(!el)return false;
                var style=window.getComputedStyle(el);
                return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);
              }
              function scopeOf(el){try{return window.angular&&window.angular.element(el).scope();}catch(e){return null;}}
              function findRegistrationScope(root){
                if(!root||!window.angular)return null;
                try{
                  var scope=window.angular.element(root).scope();
                  for(var i=0;scope&&i<12;i++,scope=scope.${'$'}parent){
                    if(scope.Registration||scope.Timer!==undefined)return scope;
                  }
                }catch(e){}
                return null;
              }
              function portalTimer(scope){
                if(scope&&scope.Timer!==undefined&&scope.Timer!==null&&String(scope.Timer).trim()!==''){
                  var timer=Number(scope.Timer);
                  if(Number.isFinite(timer))return timer;
                }
                var root=document.querySelector('[ng-controller*="Registration2Controller"]');
                if(root){
                  var zeroPanel=Array.from(root.querySelectorAll('[ng-show]')).find(function(el){return String(el.getAttribute('ng-show')||'').replace(/\s+/g,'')==='Timer==0'&&visible(el);});
                  if(zeroPanel)return 0;
                }
                var banners=Array.from(document.querySelectorAll('.alert-info'));
                for(var i=0;i<banners.length;i++){
                  var match=/your registration will start within\s+(\d+)\s+seconds?/i.exec(textOf(banners[i]));
                  if(match)return Number(match[1]);
                }
                return NaN;
              }
              function isInfoMessage(value){
                return /to view the available sections for each course,\s*kindly click the\s*["'“”‘’]?load section["'“”‘’]?\s*button\.?/i.test(value);
              }
              function isCooldownMessage(value){
                return /sorry!\s*you will be able to press\s*["'“”‘’]?load section["'“”‘’]?\s*after\s*\d+\s*seconds?\.?/i.test(value);
              }
              function dialogState(){
                var dialogs=Array.from(document.querySelectorAll('.modal,[role="dialog"],.bootbox,.swal2-popup,.sweet-alert,.ui-dialog'));
                for(var i=0;i<dialogs.length;i++){
                  var dialog=dialogs[i];
                  if(!visible(dialog))continue;
                  var text=textOf(dialog);
                  if(isCooldownMessage(text))return {type:'cooldown',element:dialog};
                  if(isInfoMessage(text))return {type:'info',element:dialog};
                }
                return dialogs.some(visible)?{type:'unexpected',element:null}:null;
              }
              function closeKnownDialog(dialog){
                if(!dialog)return false;
                var controls=Array.from(dialog.querySelectorAll('button,a,[role="button"]'));
                for(var i=0;i<controls.length;i++){
                  var control=controls[i];
                  if(!visible(control))continue;
                  var label=(textOf(control)+' '+String(control.getAttribute('aria-label')||'')).replace(/[✓✔]/g,'').trim().toUpperCase();
                  if(label==='OK'||label==='OKAY'){control.click();return true;}
                }
                for(var j=0;j<controls.length;j++){
                  var close=controls[j];
                  if(!visible(close))continue;
                  var closeLabel=(textOf(close)+' '+String(close.getAttribute('aria-label')||'')).trim().toLowerCase();
                  if(close.classList.contains('close')||closeLabel==='×'||closeLabel==='x'||closeLabel==='close'){close.click();return true;}
                }
                return false;
              }
              function directCourseName(row){
                var label=row.querySelector('label');
                if(!label)return '';
                var value='';
                for(var i=0;i<label.childNodes.length;i++){
                  var node=label.childNodes[i];
                  if(node.nodeType===1&&node.tagName==='SPAN')break;
                  if(node.nodeType===3)value+=' '+node.nodeValue;
                }
                return value.replace(/\s+/g,' ').trim();
              }
              function pushGroup(groups,key,value){
                if(!key)return;
                if(!groups[key])groups[key]=[];
                if(groups[key].indexOf(value)<0)groups[key].push(value);
              }
              function buildCourseIndex(root,registerable){
                var modelsByKey=Object.create(null);
                (Array.isArray(registerable)?registerable:[]).forEach(function(model){
                  pushGroup(modelsByKey,courseKey(model&&model.Title),model);
                });
                var rows=Array.from(root.querySelectorAll('[ng-repeat]')).filter(function(el){
                  return /\brc\s+in\s+Registration\.RegisterableCourses\b/.test(el.getAttribute('ng-repeat')||'');
                });
                if(!rows.length){
                  rows=Array.from(root.querySelectorAll('div.padding10,div.offered-course-row-odd,div.offered-course-row-even')).filter(function(el){
                    return !!el.querySelector('label')&&!!el.querySelector('[ng-click*="LoadSections"]');
                  });
                }
                var rowsByKey=Object.create(null);
                var rowsByModel=new Map();
                rows.forEach(function(row){
                  var rowScope=scopeOf(row);
                  var model=rowScope&&rowScope.rc?rowScope.rc:null;
                  var visibleName=directCourseName(row);
                  var modelName=String(model&&model.Title||'');
                  var visibleKey=courseKey(visibleName);
                  var modelKey=courseKey(modelName);
                  var key=modelKey||visibleKey;
                  if(!key)return;
                  var entry={row:row,model:model,title:modelName||visibleName,visibleTitle:visibleName,
                    mismatch:!!(modelKey&&visibleKey&&modelKey!==visibleKey)};
                  pushGroup(rowsByKey,key,entry);
                  if(model){
                    if(!rowsByModel.has(model))rowsByModel.set(model,[]);
                    var modelRows=rowsByModel.get(model);
                    if(modelRows.indexOf(entry)<0)modelRows.push(entry);
                  }
                });
                return {rowsByKey:rowsByKey,rowsByModel:rowsByModel,modelsByKey:modelsByKey,rowCount:rows.length};
              }
              function sectionTitleFromInput(input){
                var row=input.closest('tr');
                var cells=row?row.querySelectorAll('td'):[];
                if(cells.length<3)return '';
                var titleNode=cells[2].querySelector('span');
                if(titleNode)return textOf(titleNode);
                return textOf(cells[2]).replace(/^[\s|]+|[\s|]+$/g,'').trim();
              }
              function readSections(row,model){
                var resultList=[];
                var modelSections=model&&Array.isArray(model.RegisterableSections)?model.RegisterableSections:[];
                var modelCounts=Object.create(null);
                modelSections.forEach(function(section){
                  var key=sectionKey(section&&section.Title);
                  if(key)modelCounts[key]=(modelCounts[key]||0)+1;
                });
                var inputs=Array.from(row.querySelectorAll('input[type="checkbox"]')).filter(function(input){
                  var binding=String(input.getAttribute('ng-model')||'').trim();
                  return binding==='s.Registered'||/\.Registered$/.test(binding);
                });
                inputs.forEach(function(input){
                  var sectionScope=scopeOf(input);
                  var sectionModel=sectionScope&&sectionScope.s?sectionScope.s:null;
                  var visibleLabel=sectionTitleFromInput(input);
                  var modelLabel=String(sectionModel&&sectionModel.Title||'');
                  var key=sectionKey(visibleLabel||modelLabel);
                  if(!key)return;
                  var matchingModels=modelSections.filter(function(item){return sectionKey(item&&item.Title)===key;});
                  if(!sectionModel&&matchingModels.length===1)sectionModel=matchingModels[0];
                  var mismatched=!!(modelLabel&&visibleLabel&&sectionKey(modelLabel)!==sectionKey(visibleLabel));
                  var modelConflict=!!(sectionModel&&matchingModels.length===1&&matchingModels[0]!==sectionModel);
                  var ambiguous=!!(mismatched||modelConflict);
                  var cells=input.closest('tr')?input.closest('tr').querySelectorAll('td'):[];
                  var seatText=cells.length>=4?textOf(cells[3]):'';
                  var seatMatch=/(\d+)\s*\/\s*(\d+)/.exec(seatText);
                  var students=seatMatch?Number(seatMatch[1]):Number(sectionModel&&sectionModel.StudentCount);
                  var capacity=seatMatch?Number(seatMatch[2]):Number(sectionModel&&sectionModel.Capacity);
                  resultList.push({
                    key:key,
                    label:visibleLabel||modelLabel,
                    input:input,
                    model:sectionModel,
                    ambiguous:ambiguous,
                    registered:!!input.checked||!!(sectionModel&&sectionModel.Registered),
                    disabled:!!input.disabled,
                    full:Number.isFinite(students)&&Number.isFinite(capacity)&&capacity>0&&students>=capacity,
                    students:students,
                    capacity:capacity
                  });
                });
                modelSections.forEach(function(section){
                  var key=sectionKey(section&&section.Title);
                  if(!key||resultList.some(function(item){return item.key===key&&item.model===section;}))return;
                  var sameKey=resultList.filter(function(item){return item.key===key;});
                  if(sameKey.length===1&&!sameKey[0].model&&modelCounts[key]===1){
                    sameKey[0].model=section;
                    sameKey[0].registered=sameKey[0].registered||!!section.Registered;
                    return;
                  }
                  // Duplicate portal titles (for example two distinct ClassIDs both titled B)
                  // are separate selectable rows. Keep their DOM order; do not collapse or reject them.
                  if(sameKey.length)return;
                  var students=Number(section.StudentCount);
                  var capacity=Number(section.Capacity);
                  resultList.push({
                    key:key,
                    label:String(section.Title||''),
                    input:null,
                    model:section,
                    ambiguous:false,
                    registered:!!section.Registered,
                    disabled:false,
                    full:Number.isFinite(students)&&Number.isFinite(capacity)&&capacity>0&&students>=capacity,
                    students:students,
                    capacity:capacity
                  });
                });
                return resultList;
              }
              function cooldownRemaining(row,model,courseName,now,runtime){
                var wait=0;
                var hasTimer=false;
                var timer=Number(model&&model.Timer);
                if(Number.isFinite(timer)){
                  hasTimer=true;
                  if(timer>0)wait=Math.max(wait,timer*1000);
                }
                var timerNode=row.querySelector('[ng-show*="rc.LoadTime"],[ng-show*="rc.Timer"]');
                var timerText=textOf(timerNode);
                var countdown=/after\s*(\d+)\s*seconds?/i.exec(timerText);
                if(countdown){
                  hasTimer=true;
                  wait=Math.max(wait,Number(countdown[1])*1000);
                }
                var lastLoad=Number((runtime.loadTimes||{})[courseName]||0);
                if(lastLoad>0)wait=Math.max(wait,Math.max(0,60000-(now-lastLoad)));
                var loadTime=model&&model.LoadTime;
                var parsedTime=0;
                if(typeof loadTime==='number'&&loadTime>0)parsedTime=loadTime>1000000000000?loadTime:loadTime*1000;
                else if(typeof loadTime==='string'&&loadTime.trim()){
                  var parsed=Date.parse(loadTime);
                  if(Number.isFinite(parsed)&&parsed>0)parsedTime=parsed;
                }
                if(parsedTime>0)wait=Math.max(wait,Math.max(0,60000-(now-parsedTime)));
                var hasLoadTime=!!loadTime||!!(timerNode&&visible(timerNode));
                var needsObservation=hasLoadTime&&!hasTimer&&parsedTime===0;
                if(needsObservation){
                  var observed=Number((runtime.cooldownObservedAt||{})[courseName]||0);
                  if(observed<=0)return {remaining:60000,observe:true};
                  wait=Math.max(wait,Math.max(0,60000-(now-observed)));
                }
                return {remaining:wait,observe:false};
              }
              try{
                var config=JSON.parse(__CONFIG__);
                var runtime=JSON.parse(__RUNTIME__);
                var pair={root:document.querySelector('[ng-controller*="Registration2Controller"]')};
                pair.scope=findRegistrationScope(pair.root);
                if(!pair.root)return result('page-loading');
                var globalTimer=portalTimer(pair.scope);
                if(!Number.isFinite(globalTimer))return result('timer-unknown');
                if(globalTimer>0)return result('waiting-timer',{timer:globalTimer});

                var dialog=dialogState();
                if(dialog){
                  if(dialog.type==='unexpected')return result('unexpected-dialog',{message:'An unrelated portal dialog is open. Close it manually, then press Start again.'});
                  return closeKnownDialog(dialog.element)?result('known-dialog-dismissed',{dialog:dialog.type}):result('popup-blocked',{message:'The portal dialog has no safe close button.'});
                }

                var registerable=pair.scope&&pair.scope.Registration&&Array.isArray(pair.scope.Registration.RegisterableCourses)?pair.scope.Registration.RegisterableCourses:[];
                var plan=Array.isArray(config.courses)?config.courses:[];
                if(!plan.length)return result('invalid-plan');
                var rowIndex=buildCourseIndex(pair.root,registerable);
                if(!rowIndex.rowCount&&!registerable.length)return result('course-data-loading');

                var finished=runtime.finished||{};
                var attempts=runtime.selectionAttempts||{};
                var now=Date.now();
                var completed=[];
                var selections=[];
                var loads=[];
                var cooldownObservations=[];
                var waiting=[];
                var errors=[];
                function complete(name,outcome,reason){completed.push({course:name,outcome:outcome,reason:reason||''});}

                for(var courseIndex=0;courseIndex<plan.length;courseIndex++){
                  var configured=plan[courseIndex]||{};
                  var name=norm(configured.name);
                  var key=courseKey(configured.name);
                  var preferences=Array.isArray(configured.sections)?configured.sections.map(sectionKey):[];
                  if(!name||finished[name])continue;

                  var modelCandidates=rowIndex.modelsByKey[key]||[];
                  if(modelCandidates.length>1){
                    complete(name,'skipped','The portal contains more than one exact course-title match; no row was changed.');
                    continue;
                  }
                  var model=modelCandidates.length===1?modelCandidates[0]:null;
                  var rowCandidates=model&&rowIndex.rowsByModel.has(model)?rowIndex.rowsByModel.get(model).slice():[];
                  rowCandidates=rowCandidates.filter(function(candidate){return visible(candidate.row);});
                  if(!rowCandidates.length){
                    rowCandidates=(rowIndex.rowsByKey[key]||[]).filter(function(candidate){return visible(candidate.row);});
                  }
                  rowCandidates=rowCandidates.filter(function(candidate){return !model||!candidate.model||candidate.model===model;});
                  if(rowCandidates.length>1){
                    complete(name,'skipped','More than one visible course row matches this title; no row was changed.');
                    continue;
                  }
                  var entry=rowCandidates[0]||null;
                  if(!entry){
                    if(model)errors.push({course:name,message:'The exact course exists in portal data, but its visible row is not ready yet.'});
                    else complete(name,'skipped','No exact portal course-title match was found for this JSON name. Check the saved spelling.');
                    continue;
                  }
                  if(entry.mismatch){
                    complete(name,'skipped','The visible course label differs from its Angular course title; the row was left unchanged.');
                    continue;
                  }
                  var row=entry.row;
                  model=model||entry.model||null;
                  var sections=readSections(row,model);
                  var selectedWanted='';
                  var hasAnySelection=false;
                  sections.forEach(function(section){
                    if(!section.registered)return;
                    if(!section.ambiguous&&preferences.indexOf(section.key)>=0)selectedWanted=selectedWanted||section.label;
                    else hasAnySelection=true;
                  });

                  var pending=attempts[name];
                  if(selectedWanted){
                    if(pending&&now-Number(pending.at||0)<2000){
                      waiting.push({course:name,type:'confirmation',remainingMs:Math.max(0,2000-(now-Number(pending.at||0))),message:'Waiting for the portal to confirm the selected section.'});
                    }else complete(name,'selected','Portal title "'+entry.title+'" matched; section "'+selectedWanted+'" is selected.');
                    continue;
                  }
                  if(hasAnySelection){complete(name,'skipped','A different section is already selected; it was left unchanged.');continue;}
                  if(pending){
                    var pendingAge=now-Number(pending.at||0);
                    if(pendingAge<15000){
                      waiting.push({course:name,type:'confirmation',remainingMs:Math.max(0,15000-pendingAge),message:'Waiting for the portal to confirm the selected section.'});
                    }else complete(name,'skipped','The portal did not confirm the section; existing selections were left unchanged.');
                    continue;
                  }

                  // Existing section checkboxes remain selectable while this course's Load Section cooldown runs.
                  var chosen=null;
                  for(var preferenceIndex=0;preferenceIndex<preferences.length;preferenceIndex++){
                    var preference=preferences[preferenceIndex];
                    var matches=sections.filter(function(item){return item.key===preference&&!item.ambiguous;});
                    var section=matches.find(function(item){
                      return !item.registered&&!!item.input&&!item.disabled&&!item.full;
                    });
                    if(!section)continue;
                    chosen=section;
                    break;
                  }
                  if(chosen){
                    chosen.input.click();
                    selections.push({course:name,section:chosen.label});
                    continue;
                  }
                  if(sections.length>0){
                    var preferenceReport=preferences.map(function(preference){
                      var matches=sections.filter(function(item){return item.key===preference;});
                      if(!matches.length)return preference+' (not listed)';
                      var safeMatches=matches.filter(function(item){return !item.ambiguous;});
                      if(!safeMatches.length)return preference+' (title mismatch)';
                      if(safeMatches.some(function(item){return !item.registered&&item.input&&!item.disabled&&!item.full;}))return preference+' (available)';
                      if(safeMatches.every(function(item){return item.full;}))return preference+' (full)';
                      if(safeMatches.every(function(item){return item.disabled;}))return preference+' (disabled)';
                      if(safeMatches.every(function(item){return !item.input;}))return preference+' (no visible checkbox)';
                      return preference+' (unavailable)';
                    }).join(', ');
                    var portalTitles=sections.map(function(section){return section.label||section.key;}).join(', ');
                    complete(name,'skipped','JSON preferences ['+preferenceReport+']; portal section titles ['+portalTitles+']; no safe available checkbox.');
                    continue;
                  }
                  var sectionLoadComplete=model&&(model.LoadSection===true||String(model.LoadSection).toLowerCase()==='true');
                  if(sectionLoadComplete){
                    complete(name,'skipped','The portal has loaded this course but reports no available sections.');
                    continue;
                  }

                  var cooldown=cooldownRemaining(row,model,name,now,runtime);
                  if(cooldown.observe){cooldownObservations.push({course:name});continue;}
                  if(cooldown.remaining>0){
                    waiting.push({course:name,type:'cooldown',remainingMs:cooldown.remaining,message:'No preferred section is selectable yet; waiting for this course’s Load Section cooldown.'});
                    continue;
                  }
                  var loadButton=Array.from(row.querySelectorAll('a[ng-click],button[ng-click]')).find(function(el){
                    var action=String(el.getAttribute('ng-click')||'');
                    return action.indexOf('LoadSections')>=0&&norm(textOf(el))==='LOAD SECTION'&&visible(el)&&!el.disabled&&el.getAttribute('aria-disabled')!=='true';
                  });
                  if(!loadButton){errors.push({course:name,message:'The matching course row has no active Load Section control.'});continue;}
                  loadButton.click();
                  loads.push({course:name});
                }

                var newlyCompleted=Object.create(null);
                completed.forEach(function(item){newlyCompleted[item.course]=true;});
                var allComplete=plan.every(function(item){var name=norm(item&&item.name);return !!(finished[name]||newlyCompleted[name]);});
                return result('batch-progress',{
                  completed:completed,
                  selections:selections,
                  loads:loads,
                  cooldownObservations:cooldownObservations,
                  waiting:waiting,
                  errors:errors,
                  allComplete:allComplete
                });
              }catch(error){
                return JSON.stringify({kind:'script-error',message:String(error&&error.message||error)});
              }
            })()
        """.trimIndent()
        return template.replace("__CONFIG__", configLiteral).replace("__RUNTIME__", runtimeLiteral)
    }
}
