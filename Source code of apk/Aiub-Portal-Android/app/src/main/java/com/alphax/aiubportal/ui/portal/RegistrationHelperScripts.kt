package com.alphax.aiubportal.ui.portal

import org.json.JSONObject

/** Small allow-listed DOM scripts for the Registration Helper. */
internal object RegistrationHelperScripts {
    val SURVEY_PAGE = """
        (function(){
          function visible(el){
            if(!el)return false;
            var s=window.getComputedStyle(el);
            return s.display!=='none'&&s.visibility!=='hidden'&&Number(s.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);
          }
          function norm(v){return String(v==null?'':v).trim().replace(/\s+/g,' ').toUpperCase();}
          function findRegistrationScope(root){
            if(!root||!window.angular)return null;
            try{
              var scope=window.angular.element(root).scope();
              for(var i=0;scope&&i<12;i++,scope=scope.${'$'}parent){
                if(scope.Registration&&Array.isArray(scope.Registration.RegisterableCourses))return scope;
              }
            }catch(e){}
            try{
              var injector=window.angular.element(document.body).injector();
              var rootScope=injector&&injector.get('${'$'}rootScope');
              var stack=rootScope?[rootScope]:[];
              var visited=0;
              while(stack.length&&visited++<600){
                var current=stack.pop();
                if(current.Registration&&Array.isArray(current.Registration.RegisterableCourses))return current;
                for(var child=current.${'$'}${'$'}childHead;child;child=child.${'$'}${'$'}nextSibling)stack.push(child);
              }
            }catch(e){}
            return null;
          }
          var path=String(window.location.pathname||'').toLowerCase().replace(/\/+$/,'')||'/';
          var roots=Array.from(document.querySelectorAll('[ng-controller]')).filter(function(el){return (el.getAttribute('ng-controller')||'').indexOf('Registration2Controller')>=0;});
          if(roots.length){
            var root=roots[0],scope=findRegistrationScope(root);
            if(!scope)return JSON.stringify({page:'loading',url:path});
            var timer=Number(scope.Timer);
            return JSON.stringify({page:'list',timer:Number.isFinite(timer)?timer:null,url:path});
          }
          if(path==='/student/registration/select2'||path.indexOf('/student/registration/select2/')===0){
            return JSON.stringify({page:'loading',url:path});
          }
          if(path==='/student/registration'){
            var next=Array.from(document.querySelectorAll('a,button')).find(function(el){return visible(el)&&norm(el.innerText||el.textContent)==='NEXT';});
            return JSON.stringify({page:'first',next:!!next,url:path});
          }
          if(path.indexOf('/student/registration')===0){
            return JSON.stringify({page:'other-registration',url:path});
          }
          return JSON.stringify({page:'other',url:path});
        })()
    """.trimIndent()

    val CLICK_NEXT_ONCE = """
        (function(){
          try{
            var path=String(window.location.pathname||'').toLowerCase().replace(/\/+$/,'')||'/';
            if(path!=='/student/registration'||document.querySelector('[ng-controller*="Registration2Controller"]'))return JSON.stringify({clicked:false,reason:'not-first-page'});
            var norm=function(v){return String(v==null?'':v).trim().replace(/\s+/g,' ').toUpperCase();};
            var visible=function(el){if(!el)return false;var s=window.getComputedStyle(el);return s.display!=='none'&&s.visibility!=='hidden'&&Number(s.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);};
            var next=Array.from(document.querySelectorAll('a,button')).find(function(el){return visible(el)&&norm(el.innerText||el.textContent)==='NEXT';});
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
              function result(kind,extra){var out={kind:kind};if(extra)Object.keys(extra).forEach(function(k){out[k]=extra[k];});return JSON.stringify(out);}
              function visible(el){
                if(!el)return false;
                var s=window.getComputedStyle(el);
                return s.display!=='none'&&s.visibility!=='hidden'&&Number(s.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);
              }
              function norm(v){return String(v==null?'':v).trim().replace(/\s+/g,' ').toUpperCase();}
              function textOf(el){return String(el&&(el.innerText||el.textContent)||'').replace(/\s+/g,' ').trim();}
              function findRegistrationScope(root){
                if(!root||!window.angular)return null;
                try{
                  var scope=window.angular.element(root).scope();
                  for(var i=0;scope&&i<12;i++,scope=scope.${'$'}parent){
                    if(scope.Registration&&Array.isArray(scope.Registration.RegisterableCourses))return scope;
                  }
                }catch(e){}
                try{
                  var injector=window.angular.element(document.body).injector();
                  var rootScope=injector&&injector.get('${'$'}rootScope');
                  var stack=rootScope?[rootScope]:[];
                  var visited=0;
                  while(stack.length&&visited++<600){
                    var current=stack.pop();
                    if(current.Registration&&Array.isArray(current.Registration.RegisterableCourses))return current;
                    for(var child=current.${'$'}${'$'}childHead;child;child=child.${'$'}${'$'}nextSibling)stack.push(child);
                  }
                }catch(e){}
                return null;
              }
              function scopeOf(el){try{return window.angular&&window.angular.element(el).scope();}catch(e){return null;}}
              function isInfoMessage(value){
                return /to view the available sections for each course,\s*kindly click the\s*["'“”‘’]?load section["'“”‘’]?\s*button\.?/i.test(value);
              }
              function isCooldownMessage(value){
                return /sorry!\s*you will be able to press\s*["'“”‘’]?load section["'“”‘’]?\s*after\s*\d+\s*seconds?\.?/i.test(value);
              }
              function findPopup(matcher){
                var selectors='.modal,[role="dialog"],.bootbox,.swal2-popup,.sweet-alert,.ui-dialog';
                var dialogs=Array.from(document.querySelectorAll(selectors)).filter(visible);
                var dialog=dialogs.find(function(el){return matcher(textOf(el));});
                if(dialog)return dialog;
                var match=Array.from(document.querySelectorAll('body *')).filter(function(el){return visible(el)&&matcher(textOf(el));});
                match.sort(function(a,b){return textOf(a).length-textOf(b).length;});
                var node=match[0];
                while(node&&node!==document.body){
                  if(matcher(textOf(node))&&node.querySelector('button,a,[role="button"]'))return node;
                  node=node.parentElement;
                }
                return match[0]?match[0].closest('.modal,[role="dialog"]')||match[0].parentElement:null;
              }
              function closeKnownPopup(popup){
                if(!popup)return false;
                var controls=Array.from(popup.querySelectorAll('button,a,[role="button"]')).filter(visible);
                var ok=controls.find(function(el){
                  var label=(textOf(el)+' '+String(el.getAttribute('aria-label')||'')).replace(/[✓✔]/g,'').trim().toUpperCase();
                  return label==='OK'||label==='OKAY';
                });
                var close=controls.find(function(el){
                  var label=(textOf(el)+' '+String(el.getAttribute('aria-label')||'')).trim().toLowerCase();
                  return el.classList.contains('close')||label==='×'||label==='x'||label==='close';
                });
                var target=ok||close;
                if(!target)return false;
                target.click();
                return true;
              }
              function unknownDialogVisible(){
                return Array.from(document.querySelectorAll('.modal,[role="dialog"],.bootbox,.swal2-popup,.sweet-alert,.ui-dialog')).some(visible);
              }
              function controllerAndScope(){
                var root=Array.from(document.querySelectorAll('[ng-controller]')).find(function(el){return (el.getAttribute('ng-controller')||'').indexOf('Registration2Controller')>=0;});
                return {root:root,scope:findRegistrationScope(root)};
              }
              function courseRow(root,courseModel,courseName){
                var rows=Array.from(root.querySelectorAll('[ng-repeat]')).filter(function(el){return /\brc\s+in\s+Registration\.RegisterableCourses\b/.test(el.getAttribute('ng-repeat')||'');});
                var byScope=rows.find(function(el){var s=scopeOf(el);return s&&s.rc===courseModel;});
                if(byScope)return byScope;
                var wanted=norm(courseName);
                return rows.find(function(el){
                  var label=el.querySelector('label');
                  if(!label)return false;
                  var direct='';
                  for(var i=0;i<label.childNodes.length;i++){
                    var node=label.childNodes[i];
                    if(node.nodeType===1&&node.tagName==='SPAN')break;
                    if(node.nodeType===3)direct+=' '+node.nodeValue;
                  }
                  return norm(direct)===wanted;
                })||null;
              }
              function sectionInput(row,sectionModel,sectionLabel){
                var inputs=Array.from(row.querySelectorAll('input[type=checkbox][ng-model="s.Registered"]'));
                var byScope=inputs.find(function(el){var s=scopeOf(el);return s&&s.s===sectionModel;});
                if(byScope)return byScope;
                var wanted=norm(sectionLabel);
                return inputs.find(function(el){
                  var tr=el.closest('tr');
                  var cells=tr?tr.querySelectorAll('td'):[];
                  if(cells.length<3)return false;
                  return norm(textOf(cells[2]).replace(/[|]/g,' '))===wanted;
                })||null;
              }
              function cooldownRemaining(rc,courseName,now,runtime){
                var timer=Number(rc.Timer);
                var wait=Number.isFinite(timer)&&timer>0?timer*1000:0;
                var lastLoad=Number((runtime.loadTimes||{})[courseName]||0);
                if(lastLoad>0)wait=Math.max(wait,Math.max(0,60000-(now-lastLoad)));
                var loadTime=rc.LoadTime;
                var parsedTime=0;
                if(typeof loadTime==='number'&&loadTime>0)parsedTime=loadTime>1000000000000?loadTime:loadTime*1000;
                else if(typeof loadTime==='string'&&loadTime.trim()){
                  var parsed=Date.parse(loadTime);
                  if(Number.isFinite(parsed)&&parsed>0)parsedTime=parsed;
                }
                if(parsedTime>0)wait=Math.max(wait,Math.max(0,60000-(now-parsedTime)));
                var needsObservation=!!loadTime&&!Number.isFinite(timer)&&parsedTime===0;
                if(needsObservation){
                  var observed=Number((runtime.cooldownObservedAt||{})[courseName]||0);
                  if(observed<=0)return {remaining:60000,observe:true};
                  wait=Math.max(wait,Math.max(0,60000-(now-observed)));
                }
                return {remaining:wait,observe:false};
              }
              try{
                var cfg=JSON.parse(__CONFIG__);
                var runtime=JSON.parse(__RUNTIME__);
                var path=String(window.location.pathname||'').toLowerCase();
                var pair=controllerAndScope();
                if(!pair.root||!pair.scope)return result('page-loading',{url:path});
                var timer=Number(pair.scope.Timer);
                if(!Number.isFinite(timer))return result('timer-unknown',{url:path});
                if(timer>0)return result('waiting-timer',{timer:timer,url:path});

                var cooldownPopup=findPopup(isCooldownMessage);
                if(cooldownPopup){
                  return closeKnownPopup(cooldownPopup)?result('cooldown-dismissed'):result('popup-blocked',{message:'The known cooldown popup has no safe close button.'});
                }
                var infoPopup=findPopup(isInfoMessage);
                if(infoPopup){
                  return closeKnownPopup(infoPopup)?result('info-dismissed'):result('popup-blocked',{message:'The known Information popup has no safe close button.'});
                }
                if(unknownDialogVisible())return result('unexpected-dialog',{message:'An unrelated portal dialog is open. Close it manually, then press Start again.'});

                var registerable=pair.scope.Registration&&pair.scope.Registration.RegisterableCourses;
                if(!Array.isArray(registerable)||registerable.length===0)return result('course-data-loading');
                var finished=runtime.finished||{};
                var selectionAttempts=runtime.selectionAttempts||{};
                var now=Date.now();
                var waiting=[];
                var plan=Array.isArray(cfg.courses)?cfg.courses:[];
                if(plan.length===0)return result('invalid-plan');

                for(var courseIndex=0;courseIndex<plan.length;courseIndex++){
                  var configured=plan[courseIndex]||{};
                  var name=norm(configured.name);
                  var preferences=Array.isArray(configured.sections)?configured.sections.map(norm):[];
                  if(!name||finished[name])continue;
                  var rc=registerable.find(function(item){return norm(item&&item.Title)===name;});
                  if(!rc){return result('course-not-found',{course:name});}
                  var sections=Array.isArray(rc.RegisterableSections)?rc.RegisterableSections:[];
                  var row=courseRow(pair.root,rc,name);
                  var selected=sections.filter(function(section){return !!(section&&section.Registered);});
                  var selectedWanted=selected.find(function(section){return preferences.indexOf(norm(section.Title))>=0;});
                  var hasAnySelection=selected.length>0;
                  if(row){
                    Array.from(row.querySelectorAll('input[type=checkbox][ng-model="s.Registered"]')).filter(function(input){return input.checked;}).forEach(function(input){
                      var sectionScope=scopeOf(input);
                      var sectionLabel=sectionScope&&sectionScope.s?sectionScope.s.Title:'';
                      if(!sectionLabel){
                        var tr=input.closest('tr');
                        var cells=tr?tr.querySelectorAll('td'):[];
                        sectionLabel=cells.length>=3?textOf(cells[2]).replace(/[|]/g,' '):'';
                      }
                      if(preferences.indexOf(norm(sectionLabel))>=0){
                        selectedWanted=selectedWanted||{Title:sectionLabel};
                      }else{
                        hasAnySelection=true;
                      }
                    });
                  }
                  var pending=selectionAttempts[name];
                  if(selectedWanted){
                    if(!pending||now-Number(pending.at||0)>=2000)return result('course-done',{course:name,reason:'A requested section is selected.'});
                    waiting.push({course:name,message:'Waiting for the portal to confirm the selected section.'});
                    continue;
                  }
                  if(hasAnySelection){return result('course-skipped',{course:name,reason:'Another section is already selected; no existing selection was changed.'});}
                  if(pending){
                    var pendingAge=now-Number(pending.at||0);
                    if(pendingAge<15000){waiting.push({course:name,message:'Waiting for the portal to confirm the selected section.'});continue;}
                    return result('course-skipped',{course:name,reason:'The section selection could not be confirmed. Existing selections were left untouched.'});
                  }

                  var matching=[];
                  for(var prefIndex=0;prefIndex<preferences.length;prefIndex++){
                    var preference=preferences[prefIndex];
                    var section=sections.find(function(item){return norm(item&&item.Title)===preference;});
                    if(!section)continue;
                    var input=row?sectionInput(row,section,preference):null;
                    var count=Number(section.StudentCount);
                    var capacity=Number(section.Capacity);
                    var full=Number.isFinite(count)&&Number.isFinite(capacity)&&capacity>0&&count>=capacity;
                    if(section.Registered||(input&&input.checked))continue;
                    if(!input||input.disabled||full)continue;
                    matching.push({section:section,input:input,label:preference});
                  }
                  if(matching.length){
                    var chosen=matching[0];
                    chosen.input.click();
                    return result('section-clicked',{course:name,section:chosen.label});
                  }

                  var cooldown=cooldownRemaining(rc,name,now,runtime);
                  if(cooldown.observe)return result('cooldown-observed',{course:name});
                  if(cooldown.remaining>0){
                    waiting.push({course:name,remainingMs:cooldown.remaining,message:'Waiting for this course’s Load Section cooldown.'});
                    continue;
                  }
                  if(!row)return result('page-not-ready',{course:name});
                  var loadButton=Array.from(row.querySelectorAll('a[ng-click]')).find(function(el){
                    return (el.getAttribute('ng-click')||'').indexOf('LoadSections')>=0&&norm(textOf(el))==='LOAD SECTION'&&visible(el);
                  });
                  if(!loadButton)return result('load-control-missing',{course:name});
                  loadButton.click();
                  return result('load-clicked',{course:name});
                }
                if(waiting.length){
                  waiting.sort(function(a,b){return Number(a.remainingMs||0)-Number(b.remainingMs||0);});
                  return result('waiting-courses',{course:waiting[0].course,message:waiting[0].message,remainingMs:waiting[0].remainingMs||0});
                }
                return result('all-complete');
              }catch(e){
                return JSON.stringify({kind:'script-error',message:String(e&&e.message||e)});
              }
            })()
        """.trimIndent()
        return template.replace("__CONFIG__", configLiteral).replace("__RUNTIME__", runtimeLiteral)
    }
}
