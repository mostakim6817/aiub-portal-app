package com.alphax.aiubportal.ui.portal

import org.json.JSONObject

/** Small, allow-listed DOM scripts for the Registration Helper. */
internal object RegistrationHelperScripts {
    val SURVEY_PAGE = """
        (function(){
          function norm(value){return String(value==null?'':value).trim().replace(/\s+/g,' ').toUpperCase();}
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
                if(scope.Registration&&Array.isArray(scope.Registration.RegisterableCourses))return scope;
              }
            }catch(e){}
            return null;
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
          var root=document.querySelector('[ng-controller*="Registration2Controller"]');
          if(root){
            var scope=findRegistrationScope(root);
            if(!scope)return JSON.stringify({page:'loading',url:path});
            var timer=Number(scope.Timer);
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
              function visible(el){
                if(!el)return false;
                var style=window.getComputedStyle(el);
                return style.display!=='none'&&style.visibility!=='hidden'&&Number(style.opacity||1)>0&&!!(el.offsetWidth||el.offsetHeight||el.getClientRects().length);
              }
              function norm(value){return String(value==null?'':value).trim().replace(/\s+/g,' ').toUpperCase();}
              function textOf(el){return String(el&&el.textContent||'').replace(/\s+/g,' ').trim();}
              function findRegistrationScope(root){
                if(!root||!window.angular)return null;
                try{
                  var scope=window.angular.element(root).scope();
                  for(var i=0;scope&&i<12;i++,scope=scope.${'$'}parent){
                    if(scope.Registration&&Array.isArray(scope.Registration.RegisterableCourses))return scope;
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
              function controllerAndScope(){
                var root=document.querySelector('[ng-controller*="Registration2Controller"]');
                return {root:root,scope:findRegistrationScope(root)};
              }
              function directCourseLabel(row){
                var label=row.querySelector('label');
                if(!label)return '';
                var value='';
                for(var i=0;i<label.childNodes.length;i++){
                  var node=label.childNodes[i];
                  if(node.nodeType===1&&node.tagName==='SPAN')break;
                  if(node.nodeType===3)value+=' '+node.nodeValue;
                }
                return norm(value);
              }
              function makeCourseMaps(root){
                var byModel=new Map();
                var byName=Object.create(null);
                var rows=Array.from(root.querySelectorAll('[ng-repeat]')).filter(function(el){return /\brc\s+in\s+Registration\.RegisterableCourses\b/.test(el.getAttribute('ng-repeat')||'');});
                rows.forEach(function(row){
                  var rowScope=scopeOf(row);
                  if(rowScope&&rowScope.rc){
                    byModel.set(rowScope.rc,row);
                    var modelName=norm(rowScope.rc.Title);
                    if(modelName&&!byName[modelName])byName[modelName]=row;
                  }
                  var labelName=directCourseLabel(row);
                  if(labelName&&!byName[labelName])byName[labelName]=row;
                });
                return {byModel:byModel,byName:byName};
              }
              function inputsForRow(row){
                var byName=Object.create(null);
                var inputs=Array.from(row.querySelectorAll('input[type="checkbox"][ng-model="s.Registered"]'));
                inputs.forEach(function(input){
                  var inputScope=scopeOf(input);
                  var sectionName=inputScope&&inputScope.s?norm(inputScope.s.Title):'';
                  if(!sectionName){
                    var cells=input.closest('tr')?input.closest('tr').querySelectorAll('td'):[];
                    sectionName=cells.length>=3?norm(textOf(cells[2]).replace(/[|]/g,' ')):'';
                  }
                  if(sectionName&&!byName[sectionName])byName[sectionName]=input;
                });
                return {byName:byName,all:inputs};
              }
              function cooldownRemaining(course,courseName,now,runtime){
                var timer=Number(course.Timer);
                var wait=Number.isFinite(timer)&&timer>0?timer*1000:0;
                var lastLoad=Number((runtime.loadTimes||{})[courseName]||0);
                if(lastLoad>0)wait=Math.max(wait,Math.max(0,60000-(now-lastLoad)));
                var loadTime=course.LoadTime;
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
                var config=JSON.parse(__CONFIG__);
                var runtime=JSON.parse(__RUNTIME__);
                var pair=controllerAndScope();
                if(!pair.root||!pair.scope)return result('page-loading');
                var globalTimer=Number(pair.scope.Timer);
                if(!Number.isFinite(globalTimer))return result('timer-unknown');
                if(globalTimer>0)return result('waiting-timer',{timer:globalTimer});

                var dialog=dialogState();
                if(dialog){
                  if(dialog.type==='unexpected')return result('unexpected-dialog',{message:'An unrelated portal dialog is open. Close it manually, then press Start again.'});
                  return closeKnownDialog(dialog.element)?result('known-dialog-dismissed',{dialog:dialog.type}):result('popup-blocked',{message:'The portal dialog has no safe close button.'});
                }

                var registerable=pair.scope.Registration&&pair.scope.Registration.RegisterableCourses;
                if(!Array.isArray(registerable)||registerable.length===0)return result('course-data-loading');
                var plan=Array.isArray(config.courses)?config.courses:[];
                if(plan.length===0)return result('invalid-plan');

                var finished=runtime.finished||{};
                var attempts=runtime.selectionAttempts||{};
                var now=Date.now();
                var courseByName=Object.create(null);
                registerable.forEach(function(course){var name=norm(course&&course.Title);if(name&&!courseByName[name])courseByName[name]=course;});
                var rowMaps=makeCourseMaps(pair.root);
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
                  var preferences=Array.isArray(configured.sections)?configured.sections.map(norm):[];
                  if(!name||finished[name])continue;

                  var course=courseByName[name];
                  if(!course){complete(name,'skipped','The course was not found in the current course list.');continue;}
                  var row=rowMaps.byModel.get(course)||rowMaps.byName[name];
                  if(!row){errors.push({course:name,message:'Waiting for the course controls to finish rendering.'});continue;}

                  var sections=Array.isArray(course.RegisterableSections)?course.RegisterableSections:[];
                  var inputs=inputsForRow(row);
                  var selectedWanted='';
                  var hasAnySelection=false;
                  sections.forEach(function(section){
                    if(!section||!section.Registered)return;
                    var sectionName=norm(section.Title);
                    if(preferences.indexOf(sectionName)>=0)selectedWanted=selectedWanted||sectionName;
                    else hasAnySelection=true;
                  });
                  inputs.all.forEach(function(input){
                    if(!input.checked)return;
                    var sectionName='';
                    var inputScope=scopeOf(input);
                    if(inputScope&&inputScope.s)sectionName=norm(inputScope.s.Title);
                    if(!sectionName){
                      var cells=input.closest('tr')?input.closest('tr').querySelectorAll('td'):[];
                      sectionName=cells.length>=3?norm(textOf(cells[2]).replace(/[|]/g,' ')):'';
                    }
                    if(preferences.indexOf(sectionName)>=0)selectedWanted=selectedWanted||sectionName;
                    else hasAnySelection=true;
                  });

                  var pending=attempts[name];
                  if(selectedWanted){
                    if(pending&&now-Number(pending.at||0)<2000){
                      waiting.push({course:name,type:'confirmation',remainingMs:Math.max(0,2000-(now-Number(pending.at||0))),message:'Waiting for the portal to confirm the selected section.'});
                    }else complete(name,'selected','Preferred section '+selectedWanted+' is selected.');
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

                  var chosen=null;
                  for(var preferenceIndex=0;preferenceIndex<preferences.length;preferenceIndex++){
                    var preference=preferences[preferenceIndex];
                    var section=sections.find(function(item){return norm(item&&item.Title)===preference;});
                    if(!section)continue;
                    var input=inputs.byName[preference];
                    var count=Number(section.StudentCount);
                    var capacity=Number(section.Capacity);
                    var full=Number.isFinite(count)&&Number.isFinite(capacity)&&capacity>0&&count>=capacity;
                    if(section.Registered||(input&&input.checked)||!input||input.disabled||full)continue;
                    chosen={input:input,label:preference};
                    break;
                  }
                  if(chosen){
                    chosen.input.click();
                    selections.push({course:name,section:chosen.label});
                    continue;
                  }

                  var cooldown=cooldownRemaining(course,name,now,runtime);
                  if(cooldown.observe){cooldownObservations.push({course:name});continue;}
                  if(cooldown.remaining>0){
                    waiting.push({course:name,type:'cooldown',remainingMs:cooldown.remaining,message:'Waiting for this course’s Load Section cooldown.'});
                    continue;
                  }
                  var loadButton=Array.from(row.querySelectorAll('a[ng-click],button[ng-click]')).find(function(el){
                    var action=String(el.getAttribute('ng-click')||'');
                    return action.indexOf('LoadSections')>=0&&norm(textOf(el))==='LOAD SECTION'&&visible(el)&&!el.disabled;
                  });
                  if(!loadButton){errors.push({course:name,message:'Waiting for the Load Section control to become available.'});continue;}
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
