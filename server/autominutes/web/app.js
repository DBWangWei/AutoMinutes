'use strict';
// Schedule decoded live parts on one audio clock, with a bounded look-ahead.
class LiveAudioQueue {
  constructor(record,onChange,onError){
    this.record=record;this.onChange=onChange;this.onError=onError;
    this.context=new (window.AudioContext||window.webkitAudioContext)();
    this.nodes=[];this.buffers=new Map();this.serial=0;this.playing=false;this.waiting=false;this.ended=false;
    this.index=0;this.offset=0;this.lastPosition=0;this.timer=setInterval(()=>{if(this.playing)this.onChange();},150);
  }
  get positionMs(){
    const time=this.context.currentTime;
    const active=this.nodes.find(n=>time>=n.at&&time<n.end);
    return active?active.part.startMs+(active.offset+time-active.at)*1000:this.lastPosition;
  }
  async play(index=0,offset=0){
    this.pause();for(const key of this.buffers.keys())if(key<index||key>=index+3)this.buffers.delete(key);const token=this.serial;this.index=index;this.offset=offset;this.next=index;
    this.lastPosition=(this.record.parts[index]?.startMs||0)+offset*1000;
    this.playing=true;this.waiting=false;this.ended=false;this.endTime=0;
    await this.context.resume();if(token!==this.serial)return;
    this.onChange();this.pump();
  }
  pause(){
    const time=this.context.currentTime,active=this.nodes.find(n=>time>=n.at&&time<n.end);
    this.lastPosition=this.positionMs;
    if(active){this.index=active.index;this.offset=active.offset+time-active.at;}
    else if(this.nodes.length){this.index=this.nodes[0].index;this.offset=this.nodes[0].offset;}
    this.playing=false;this.waiting=false;this.serial++;
    for(const n of this.nodes){n.source.onended=null;try{n.source.stop();}catch{}n.source.disconnect();}
    this.nodes=[];this.onChange();
  }
  resume(){return this.play(this.ended?0:this.index,this.ended?0:this.offset);}
  update(record){this.record=record;if(this.playing)this.pump();}
  async buffer(index){
    if(!this.buffers.has(index)){
      const part=this.record.parts[index];
      const task=fetch(part.audioPath,{credentials:'same-origin'}).then(r=>{if(!r.ok)throw Error('音频暂时无法读取，请重试。');return r.arrayBuffer();}).then(b=>this.context.decodeAudioData(b));
      this.buffers.set(index,task);task.catch(()=>this.buffers.delete(index));
    }
    return this.buffers.get(index);
  }
  async pump(){
    const token=this.serial;if(!this.playing||this.pumping===token)return;this.pumping=token;
    try{
      while(this.playing&&token===this.serial&&this.nodes.length<3&&this.next<this.record.parts.length){
        const index=this.next,part=this.record.parts[index],buffer=await this.buffer(index);
        if(!this.playing||token!==this.serial)return;
        const offset=index===this.index?Math.min(this.offset,buffer.duration):0;
        if(offset>=buffer.duration){this.next++;continue;}
        const at=Math.max(this.context.currentTime+.03,this.endTime||0),source=this.context.createBufferSource();
        source.buffer=buffer;source.connect(this.context.destination);
        const item={source,index,part,offset,at,end:at+buffer.duration-offset};
        this.nodes.push(item);this.next++;this.endTime=item.end;this.waiting=false;
        source.onended=()=>{
          if(token!==this.serial)return;
          this.nodes=this.nodes.filter(n=>n!==item);source.disconnect();
          this.lastPosition=part.startMs+buffer.duration*1000;this.index=index+1;this.offset=0;
          for(const key of this.buffers.keys())if(key<=index)this.buffers.delete(key);
          if(!this.nodes.length&&this.next>=this.record.parts.length){
            this.waiting=this.record.status!=='received';this.ended=!this.waiting;this.playing=this.waiting;
          }
          this.onChange();this.pump();
        };
        source.start(at,offset);
      }
      if(!this.nodes.length&&this.playing){this.waiting=this.record.status!=='received';if(!this.waiting){this.playing=false;this.ended=true;}}
      this.onChange();
    }catch(e){if(token===this.serial){this.pause();this.onError(e);}}
    finally{if(this.pumping===token)this.pumping=null;}
  }
  dispose(){this.pause();clearInterval(this.timer);this.buffers.clear();this.context.close();}
}

const $ = id => document.getElementById(id);
const state = {user:null,csrf:'',groups:[],groupId:null,tab:'recordings',records:[],overview:null,recordId:null,generation:0,loading:false,authMode:'login'};
const legacyCredential = new URLSearchParams(location.hash.slice(1)).get('receiver') || sessionStorage.getItem('autominutes.receiver') || '';
sessionStorage.removeItem('autominutes.receiver');
if (legacyCredential && location.hash.includes('receiver=')) history.replaceState(null,'',location.pathname);
const collapsed = new Set();
let toastTimer, events, streamGroup, playback = null, modalCleanup = null;
const dateTime = new Intl.DateTimeFormat('zh-CN',{month:'short',day:'numeric',hour:'2-digit',minute:'2-digit'});
function date(value){return value ? dateTime.format(new Date(value)) : '—';}
function time(ms){const total=Math.max(0,Math.floor(ms/1000));return `${Math.floor(total/60).toString().padStart(2,'0')}:${(total%60).toString().padStart(2,'0')}`;}
function node(tag,text,cls){const n=document.createElement(tag);if(text!==undefined)n.textContent=text;if(cls)n.className=cls;return n;}
function notify(text,error=false){clearTimeout(toastTimer);$('status').textContent=text;$('status').classList.toggle('error',error);$('status').hidden=!text;toastTimer=setTimeout(()=>$('status').hidden=true,6000);}
function action(fn){return async e=>{e?.preventDefault();try{await fn(e);}catch(error){notify(error.message,true);}};}
const TRANSCRIPT_CHIP={ready:['正式稿','ok'],live:['实时稿','local'],running:['转写中','wait'],queued:['排队中','wait'],awaiting_upload:['等待上传','local'],failed:['转写失败','fail']};
function chip(text,tone,dot=true){return node('span',text,'chip '+tone+(dot?'':' plain'));}
function svgIcon(d,size=16,fill=false){const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('width',size);svg.setAttribute('height',size);svg.setAttribute('aria-hidden','true');const p=document.createElementNS('http://www.w3.org/2000/svg','path');p.setAttribute('d',d);if(fill){p.setAttribute('fill','currentColor');}else{p.setAttribute('fill','none');p.setAttribute('stroke','currentColor');p.setAttribute('stroke-width','2');p.setAttribute('stroke-linecap','round');p.setAttribute('stroke-linejoin','round');}svg.append(p);return svg;}
const ICON={play:'M8 5v14l11-7z',pause:'M7 5h3.5v14H7zM13.5 5H17v14h-3.5z',more:'M5 12h.01M12 12h.01M19 12h.01',down:'m6 9 6 6 6-6'};
function speakerClass(label){const n=Number((label||'').match(/\d+/)?.[0]);return 's'+((Number.isFinite(n)&&n>0?n-1:[...(label||'')].reduce((a,c)=>a+c.charCodeAt(0),0))%4+1);}
const closeDetailButton=$('closeDetail');
function button(text,fn,cls='secondary'){const b=node('button',text,cls);b.type='button';b.onclick=action(fn);return b;}
async function api(path,method='GET',body){
  const generation=state.generation;
  const response=await fetch(path,{method,credentials:'same-origin',headers:{...(method!=='GET'?{'X-CSRF-Token':state.csrf}:{}),...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});
  if(!response.ok){const value=await response.json().catch(()=>({}));if(response.status===401&&!path.startsWith('/v1/auth/')&&generation===state.generation)signOutLocal();const error=Error(typeof value.detail==='string'?value.detail:`请求未完成（${response.status}），请稍后重试。`);error.status=response.status;throw error;}
  return response.json();
}
function signedIn(){ $('login').hidden=!!state.user;$('workspace').hidden=!state.user;$('accountName').textContent=state.user?.username||''; }
function signOutLocal(){state.generation++;state.user=null;state.csrf='';state.groups=[];state.records=[];state.recordId=null;closePlayer();stopEvents();$('spaces').replaceChildren();$('recordRows').replaceChildren();$('detail').hidden=true;$('workspace').classList.remove('has-detail');$('modal').close();signedIn();}
function useSession(result){state.user=result.user;state.csrf=result.csrfToken;signedIn();}
$('showPassword').onclick=()=>{const visible=$('password').type==='password';$('password').type=visible?'text':'password';$('showPassword').textContent=visible?'隐藏':'显示';};
$('switchAuth').onclick=()=>{state.authMode=state.authMode==='login'?'register':'login';const register=state.authMode==='register';$('authTitle').textContent=register?'注册老师账号':'登录老师账号';$('authSubmit').textContent=register?'注册并进入工作台':'登录';$('authHint').textContent=register?'已有账号？':'还没有账号？';$('switchAuth').textContent=register?'返回登录':'注册老师账号';$('password').autocomplete=register?'new-password':'current-password';$('authError').textContent='';};
$('loginForm').onsubmit=async e=>{
  e.preventDefault();$('authError').textContent='';$('authSubmit').disabled=true;$('authSubmit').textContent=state.authMode==='login'?'正在登录…':'正在注册…';
  try{const result=await api('/v1/auth/'+state.authMode,'POST',{username:$('username').value.trim(),password:$('password').value});state.generation++;useSession(result);$('password').value='';await loadGroups();}
  catch(error){$('authError').textContent=error.message;$('password').focus();}
  finally{$('authSubmit').disabled=false;$('authSubmit').textContent=state.authMode==='login'?'登录':'注册并进入工作台';}
};
function path(id){const result=[],seen=new Set();while(id&&!seen.has(id)){seen.add(id);const g=state.groups.find(g=>g.id===id);if(!g)break;result.unshift(g);id=g.parentId;}return result;}
function groupPath(id){return path(id).map(g=>g.title).join(' / ');}
function groupLink(id,tab='recordings',record=null){const p=new URLSearchParams();if(id)p.set('group',id);if(tab!=='recordings')p.set('tab',tab);if(record)p.set('record',record);return '#'+(p.toString()||'recent');}
function navigate(id,tab='recordings',record=null){location.hash=groupLink(id,tab,record);if(location.hash===groupLink(state.groupId,state.tab,state.recordId))readRoute();}
async function loadGroups(){const generation=state.generation;const data=await api('/v1/spaces');if(generation!==state.generation||!state.user)return;state.groups=data.spaces;renderTree();await readRoute();}
function treeIcon(kind){
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 24 24');svg.setAttribute('aria-hidden','true');svg.setAttribute('focusable','false');svg.setAttribute('class',kind==='folder'?'folder-icon':'tree-chevron');
  const path=document.createElementNS('http://www.w3.org/2000/svg','path');path.setAttribute('d',kind==='folder'?'M3 7V6a2 2 0 0 1 2-2h4l2 3h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7Z':'m9 6 6 6-6 6');svg.append(path);return svg;
}
function renderTree(){
  const query=$('groupSearch').value.trim().toLowerCase();const tree=$('spaces');tree.replaceChildren();$('recent').classList.toggle('active',!state.groupId);
  function add(parent,depth){for(const g of state.groups.filter(g=>(g.parentId||null)===parent)){
    const matches=!query||groupPath(g.id).toLowerCase().includes(query)||state.groups.some(child=>path(child.id).some(p=>p.id===g.id)&&child.title.toLowerCase().includes(query));if(!matches)continue;
    const row=node('div',undefined,'tree-row'+(state.groupId===g.id?' active':''));row.style.paddingLeft=`${depth*14}px`;
    const children=state.groups.some(c=>c.parentId===g.id);const toggle=button('',()=>{collapsed.has(g.id)?collapsed.delete(g.id):collapsed.add(g.id);renderTree();},'toggle');toggle.disabled=!children;toggle.setAttribute('aria-label',(collapsed.has(g.id)?'展开':'折叠')+g.title);if(children){toggle.setAttribute('aria-expanded',String(!collapsed.has(g.id)));toggle.append(treeIcon('chevron'));}row.append(toggle);
    const link=node('a');link.href=groupLink(g.id);link.title=groupPath(g.id);if(state.groupId===g.id)link.setAttribute('aria-current','page');const icon=treeIcon('folder');link.append(icon,node('span',g.title,'tree-title'));if(g.recordingCount)link.append(node('span',String(g.recordingCount),'tree-count'));row.append(link);tree.append(row);if(!collapsed.has(g.id)||query)add(g.id,depth+1);
  }}add(null,0);
  if(!state.groups.length)tree.append(node('p','创建一个组，开始接收录音。','section-note'));
  else if(!tree.childElementCount)tree.append(node('p','没有找到匹配的组。','section-note'));
}
async function readRoute(){
  if(!state.user)return;const params=new URLSearchParams(location.hash.slice(1));const group=params.get('group');const tab=params.get('tab')||'recordings';const record=params.get('record');
  const groupChanged=state.groupId!==group;state.groupId=state.groups.some(g=>g.id===group)?group:null;state.tab=['recordings','members','settings'].includes(tab)?tab:'recordings';if(!state.groupId)state.tab='recordings';
  if(groupChanged){state.records=[];state.overview=null;state.generation++;}
  if(groupChanged||state.recordId!==record){
    const known=!groupChanged&&record?state.records.find(r=>r.id===record):null;
    state.recordId=record;
    // Switch the pane in place; collapsing it first reflows the whole grid and flickers.
    if(known){if(playback?.record.id!==known.id)openDetail(known);}else hideDetail();
  }
  $('sidebar').classList.remove('open');renderTree();renderHeader();if(!groupChanged)renderRecords();await refresh();
}
function renderHeader(){
  const g=state.groups.find(g=>g.id===state.groupId);$('pageTitle').textContent=g?.title||'最近收到';$('breadcrumbs').replaceChildren();
  if(g)path(g.id).forEach((p,i)=>{if(i)$('breadcrumbs').append(node('span','/'));const a=node('a',p.title);a.href=groupLink(p.id);$('breadcrumbs').append(a);});else $('breadcrumbs').append(node('span','全部组的录音'));
  $('groupActions').hidden=!g;$('groupTabs').hidden=!g;$('childrenLabel').hidden=!g||!state.groups.some(child=>child.parentId===g.id);
  for(const b of document.querySelectorAll('[data-tab]')){b.classList.toggle('active',b.dataset.tab===state.tab);b.setAttribute('aria-current',b.dataset.tab===state.tab?'page':'false');}
  $('recordingsPanel').hidden=state.tab!=='recordings';$('membersPanel').hidden=state.tab!=='members';$('settingsPanel').hidden=state.tab!=='settings';
  if(state.tab==='settings'&&g&&$('groupTitle').dataset.group!==g.id){$('groupTitle').value=g.title;$('groupTitle').dataset.group=g.id;}
}
async function refresh(){
  if(!state.user)return;const generation=state.generation,id=state.groupId;
  const endpoint=id?`/v1/spaces/${id}/context?includeChildren=${$('includeChildren').checked}`:'/v1/spaces/library/recordings';
  const [context,overview]=await Promise.all([api(endpoint),id?api(`/v1/spaces/${id}`):Promise.resolve(null)]);
  if(generation!==state.generation||id!==state.groupId||!state.user)return;
  state.records=context.recordings;state.overview=overview;renderHeader();renderRecords();renderMembers();
  $('pageSubtitle').textContent=overview?`${overview.groups.reduce((sum,g)=>sum+g.members.length,0)} 位成员`:'按时间查看各组的讨论记录';
  $('updated').textContent='更新于 '+new Intl.DateTimeFormat('zh-CN',{hour:'2-digit',minute:'2-digit'}).format(new Date());
  if(state.recordId){const r=state.records.find(r=>r.id===state.recordId);if(r){if(playback?.record.id===r.id){playback.record=r;playback.liveQueue?.update(r);updatePlayer();if(!playback.liveQueue&&playback.waiting&&playback.index+1<r.parts.length){playback.waiting=false;await loadAudioPart(playback.index+1,true);}}else openDetail(r);}else{closePlayer();state.recordId=null;$('detail').hidden=true;$('workspace').classList.remove('has-detail');}}
  subscribe(state.recordId?state.records.find(r=>r.id===state.recordId)?.spaceId:state.groupId);
}
function ongoing(r){return r.liveUpload&&r.status!=='received'&&['recording','paused'].includes(r.liveState);}
function renderRecords(){
  const q=$('recordSearch').value.trim().toLowerCase(),days=$('dateFilter').value;const cutoff=new Date();if(days==='1')cutoff.setHours(0,0,0,0);else cutoff.setDate(cutoff.getDate()-Number(days));
  const records=state.records.filter(r=>(r.title||'').toLowerCase().includes(q)&&(days==='all'||new Date(r.createdAt)>=cutoff)).sort((a,b)=>Date.parse(b.createdAt)-Date.parse(a.createdAt));
  $('recordRows').replaceChildren();
  for(const r of records){const row=node('tr',undefined,'record-row'+(r.id===state.recordId?' selected':''));row.onclick=e=>{if(e.target.closest('button,a'))return;navigate(state.groupId,'recordings',r.id);};
    const name=node('td');const open=node('a',r.title,'record-title');open.href=groupLink(state.groupId,'recordings',r.id);name.append(open);if(ongoing(r))name.append(chip('进行中','live'));
    const source=node('td');source.append(node('span',r.deviceName||'上传设备'));if(!state.groupId||r.spaceId!==state.groupId)source.append(node('span',groupPath(r.spaceId),'row-subtitle'));
    const [label,tone]=TRANSCRIPT_CHIP[r.transcriptStatus]||['—','local'];const tcell=node('td');tcell.append(r.transcriptStatus?chip(label,tone):node('span','—','muted'));
    const actions=node('td');const more=button('',()=>recordActions(r),'icon-button');more.append(svgIcon(ICON.more,20));more.setAttribute('aria-label',r.title+'的更多操作');actions.append(more);
    row.append(name,source,node('td',time(r.durationMs||0)),node('td',date(r.createdAt)),tcell,actions);$('recordRows').append(row);}
  $('recordCount').textContent=`${records.length} 条录音`;$('emptyState').hidden=records.length>0;$('emptyState').replaceChildren();
  if(!records.length){const empty=$('emptyState');empty.append(node('h2',state.records.length?'没有找到录音':'这里还没有录音'),node('p',state.records.length?'试试其他名称或日期范围。':state.groupId?'邀请成员加入后，录音会出现在这里。':state.groups.length?'学生交到任何一个组的录音都会出现在这里。':'先创建一个组，再邀请成员上传讨论录音。'));if(!state.records.length&&(state.groupId||!state.groups.length))empty.append(button(state.groupId?'邀请加入':'创建第一个组',()=>state.groupId?showInvites():createGroup(null),'primary'));}
}
function renderMembers(){
  $('members').replaceChildren();if(!state.overview)return;const members=state.overview.groups.flatMap(g=>g.members);for(const m of members){const row=node('div',undefined,'member-row');const info=node('div');info.append(node('strong',m.deviceName),node('p',m.lastSeen?'最近连接 '+date(m.lastSeen*1000):'尚未连接'));row.append(info,node('span',m.stale?'已加入':'在线','muted'));$('members').append(row);}if(!members.length)$('members').append(node('p','还没有成员加入。使用右上角的邀请按钮分享二维码或链接。','empty'));
}
function modal(title,content){if(modalCleanup){modalCleanup();modalCleanup=null;}$('modalContent').replaceChildren(node('h2',title));if(content)$('modalContent').append(content);if(!$('modal').open)$('modal').showModal();}
$('modal').addEventListener('close',()=>{if(modalCleanup){modalCleanup();modalCleanup=null;}});
function formError(form,error){let e=form.querySelector('.inline-error');if(!e){e=node('p',undefined,'inline-error');e.setAttribute('role','alert');form.append(e);}e.textContent=error;}
function createGroup(parent){
  const form=node('form'),label=node('label','组名称'),input=node('input');input.name='title';input.required=true;input.maxLength=160;input.placeholder=parent?'例如：第 1 小组…':'例如：实验室组会…';input.id='newGroupTitle';label.htmlFor=input.id;form.append(label,input);if(parent)form.append(node('p','创建在 '+groupPath(parent)+' 下'));const submit=node('button','创建组','primary full');form.append(submit);
  form.onsubmit=async e=>{e.preventDefault();submit.disabled=true;try{const result=await api('/v1/spaces','POST',{title:input.value.trim(),parentId:parent});$('modal').close();state.groups=(await api('/v1/spaces')).spaces;navigate(result.id);notify('组已创建');}catch(error){formError(form,error.message);}finally{submit.disabled=false;}};modal(parent?'新建子组':'新建组',form);input.focus();
}
async function confirmAction(title,description,label,fn){const wrap=node('div');wrap.append(node('p',description));const buttons=node('div',undefined,'modal-actions');const cancel=button('取消',()=>$('modal').close());const confirm=button(label,async()=>{confirm.disabled=true;try{await fn();$('modal').close();}catch(error){formError(wrap,error.message);}finally{confirm.disabled=false;}},'danger primary');buttons.append(cancel,confirm);wrap.append(buttons);modal(title,wrap);cancel.focus();}
async function showInvites(){
  const id=state.groupId,generation=state.generation;if(!id)return;const [space,connection]=await Promise.all([api(`/v1/spaces/${id}/invitations`),api('/v1/connection')]);if(id!==state.groupId||generation!==state.generation)return;
  const wrap=node('div'),urls=[];wrap.append(node('p',groupPath(id)));for(const g of space.groups){if(g.name)wrap.append(node('h3',g.name));const params=new URLSearchParams({server:connection.origin,invitation:g.invitation});if(connection.fingerprint)params.set('fingerprint',connection.fingerprint);const link='autominutes://join?'+params;
    const response=await fetch('/v1/invitation-qr',{method:'POST',headers:{'X-CSRF-Token':state.csrf,'Content-Type':'application/json'},body:JSON.stringify({link})});if(!response.ok)throw Error('二维码暂时无法生成，请稍后重试。');if(generation!==state.generation)return;const url=URL.createObjectURL(await response.blob());urls.push(url);const img=node('img',undefined,'invite-code');img.src=url;img.width=190;img.height=190;img.alt='扫码加入 '+(g.name||space.title);const input=node('input',undefined,'invite-link');input.value=link;input.readOnly=true;input.setAttribute('aria-label','组邀请链接');wrap.append(img,input,button('复制邀请链接',async()=>{try{await navigator.clipboard.writeText(link);notify('邀请链接已复制');}catch{input.select();notify('请复制已选中的邀请链接。');}},'primary full'));}
  wrap.append(node('p','同一邀请可供多人加入。再次打开此窗口不会更换邀请。','small'));modal('邀请加入',wrap);modalCleanup=()=>urls.forEach(URL.revokeObjectURL);
}
function openTranscript(r){
  $('modal').close();state.recordId=r.id;history.pushState(null,'',groupLink(state.groupId,'recordings',r.id));
  if(playback?.record.id!==r.id)openDetail(r);renderRecords();
  const section=$('detailContent').querySelector('.transcript-box');section.focus({preventScroll:true});section.scrollIntoView({block:'start',behavior:'instant'});
}
function recordActions(r){const wrap=node('div',undefined,'menu-actions');wrap.append(button('打开录音和文字稿',()=>openTranscript(r),'text-button'),button('下载文字稿',()=>downloadTranscript(r),'text-button'),button('下载原始音频',()=>download(r),'text-button'),button('删除服务器录音…',()=>confirmAction('删除这条录音？','服务器上的这份音频将永久删除，手机原始音频不受影响。','删除录音',async()=>{await api(`/v1/spaces/${r.spaceId}/captures/${r.id}`,'DELETE');if(state.recordId===r.id){state.recordId=null;closePlayer();history.replaceState(null,'',groupLink(state.groupId));$('detail').hidden=true;$('workspace').classList.remove('has-detail');}await refresh();notify('服务器录音已删除');}),'danger'));modal(r.title,wrap);}
async function download(r){const single=r.parts.length===1&&r.status==='received';const response=await fetch(single?r.parts[0].audioPath:r.downloadPath,{credentials:'same-origin'});if(!response.ok)throw Error('音频暂时无法下载，请刷新后重试。');const url=URL.createObjectURL(await response.blob());const a=node('a');a.href=url;a.download=r.title.replace(/[\\/:*?"<>|]/g,'_')+(single?'.'+(r.parts[0].extension||'m4a'):'.zip');a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);}
function closePlayer(){if(playback){const old=playback;playback=null;clearTimeout(old.transcriptTimer);old.liveQueue?.dispose();old.audio.onloadedmetadata=null;old.audio.onerror=null;old.audio.pause();old.audio.removeAttribute('src');old.audio.load();if(old.url)URL.revokeObjectURL(old.url);}}
function hideDetail(){
  closePlayer();
  $('detail').hidden=true;
  $('workspace').classList.remove('has-detail');
}
function openDetail(r){
  closePlayer();$('detail').hidden=false;$('workspace').classList.add('has-detail');const box=$('detailContent');
  const head=node('div',undefined,'d-head'),titles=node('div');titles.append(node('h3',r.title),node('p',groupPath(r.spaceId),'path'));
  const tools=node('div',undefined,'d-tools'),menu=node('details',undefined,'dl-menu'),summary=node('summary','下载','secondary');summary.append(svgIcon(ICON.down,14));const list=node('div',undefined,'dl-list');
  const transcriptDownload=button('文字稿',()=>{menu.open=false;return downloadTranscript(playback?.record||r);},'text-button');transcriptDownload.disabled=true;transcriptDownload.title='转写完成后可下载';
  list.append(button('原始音频',()=>{menu.open=false;return download(playback?.record||r);},'text-button'),transcriptDownload);menu.append(summary,list);
  const more=button('',()=>recordActions(playback?.record||r),'icon-button square');more.append(svgIcon(ICON.more,18));more.setAttribute('aria-label','更多操作');
  tools.append(menu,more,closeDetailButton);head.append(titles,tools);
  const meta=node('div',undefined,'d-meta');for(const [label,value] of [['上传者',r.deviceName||'上传设备'],['录制',date(r.createdAt)],['时长',time(r.durationMs||0)]]){const item=node('span',label+' ');item.append(node('b',value));meta.append(item);}
  box.replaceChildren(head,meta);
  const audioBox=node('div',undefined,'player'),audio=node('audio');audio.preload='auto';
  const play=button('',async()=>{if(!playback)return;if(playback.loadingAudio){playback.wantPlay=!playback.wantPlay;updatePlayer();return;}if(playback.liveQueue){if(playback.liveQueue.playing)playback.liveQueue.pause();else await playback.liveQueue.resume();return;}if(!audio.paused||playback.waiting){audio.pause();playback.waiting=false;updatePlayer();}else if(!audio.src||audio.ended){await loadAudioPart(0,true);}else{await audio.play();}},'play');play.append(svgIcon(ICON.play,16,true));play.setAttribute('aria-label','播放');play.disabled=!r.parts.length;
  const seek=node('input',undefined,'timeline');seek.type='range';seek.min='0';seek.max=String(r.durationMs||1);seek.step='100';seek.value='0';seek.setAttribute('aria-label','录音播放位置');seek.disabled=!r.parts.length;
  const position=node('span','00:00 / '+time(r.durationMs||0),'time');audioBox.append(play,seek,position,audio);
  const note=node('p',undefined,'small player-note');box.append(audioBox,note);const connection=node('p',undefined,'connection-note');connection.hidden=true;box.append(connection);
  playback={record:r,index:0,audio,url:null,play,position,seek,note,connection,waiting:false,serial:0,transcriptDownload};
  const transcriptBox=node('section',undefined,'transcript-box');transcriptBox.tabIndex=-1;transcriptBox.setAttribute('aria-label','文字稿');transcriptBox.append(transcriptHead(),node('p','正在获取文字稿…','muted'));box.append(transcriptBox);playback.transcriptBox=transcriptBox;loadTranscript(r,transcriptBox,playback);
  audio.ontimeupdate=updatePlayer;audio.onplay=updatePlayer;audio.onpause=updatePlayer;audio.onerror=()=>{if(playback?.audio===audio){playback.loadingAudio=false;playback.wantPlay=false;playback.note.textContent='暂时无法播放，点击播放键重试。';playback.continuous=false;audio.removeAttribute('src');playback.play.setAttribute('aria-label','重试播放');}};
  audio.onended=action(async()=>{if(playback?.audio!==audio)return;if(playback.continuous){updatePlayer();return;}if(playback.index+1<playback.record.parts.length)await loadAudioPart(playback.index+1,true);else{playback.waiting=playback.record.liveUpload&&playback.record.status!=='received';updatePlayer();}});
  seek.onchange=action(async()=>{if(!playback)return;const ms=Number(seek.value);const index=playback.record.parts.findIndex(p=>ms>=p.startMs&&ms<p.startMs+p.durationMs);const i=index<0?Math.max(0,playback.record.parts.length-1):index;await loadAudioPart(i,true,Math.max(0,(ms-playback.record.parts[i].startMs)/1000));});updatePlayer();
}
document.addEventListener('click',e=>{for(const m of document.querySelectorAll('details.dl-menu[open]'))if(!m.contains(e.target))m.open=false;});
function transcriptHead(status){const h=node('div',undefined,'t-head');h.append(node('h3','文字稿'));if(status)h.append(node('span',status,'t-state'));return h;}
async function seekTo(ms){const p=playback;if(!p||!p.record.parts.length)return;const index=p.record.parts.findIndex(x=>ms>=x.startMs&&ms<x.startMs+x.durationMs);const i=index<0?Math.max(0,p.record.parts.length-1):index;await loadAudioPart(i,true,Math.max(0,(ms-p.record.parts[i].startMs)/1000));}
function scheduleTranscript(r,box,player,delay){
  clearTimeout(player.transcriptTimer);
  if(playback===player&&!document.hidden)player.transcriptTimer=setTimeout(()=>loadTranscript(r,box,player),delay);
}
async function loadTranscript(r,box,player){
  if(playback!==player)return;
  clearTimeout(player.transcriptTimer);if(document.hidden)return;
  const request=player.transcriptRequest=(player.transcriptRequest||0)+1;
  const path=`/v1/spaces/${r.spaceId}/captures/${r.id}/transcript`;
  try{
    const result=await api(path+(player.transcriptUpdatedAt!=null?'?since='+encodeURIComponent(player.transcriptUpdatedAt):''));
    if(playback!==player||request!==player.transcriptRequest)return;
    if(result.unchanged){box.querySelector('.transcript-offline')?.remove();scheduleTranscript(r,box,player,result.status==='live'?2000:30000);return;}
    const previous=player.transcriptUpdatedAt,scroll=$('detail').scrollTop;
    player.transcriptUpdatedAt=['ready','live'].includes(result.status)?result.updatedAt:null;
    player.transcriptDownload.disabled=result.status!=='ready';player.transcriptDownload.title=result.status==='ready'?'包含时间戳和说话人标签':'转写完成后可下载';
    box.replaceChildren(transcriptHead());
    if(['ready','live'].includes(result.status)){
      const live=result.status==='live';
      const speakers=new Set((result.segments||[]).map(x=>x.speaker).filter(Boolean)).size;
      box.replaceChildren(transcriptHead(live?'实时稿 · 录音结束后生成正式稿':['正式稿',speakers>1?speakers+' 位说话人':null,result.updatedAt?'更新于 '+date(result.updatedAt*1000):null].filter(Boolean).join(' · ')));
      if(result.speakerError)box.append(node('p',result.speakerError,'small'));
      for(const x of result.segments||[]){const row=node('div',undefined,'turn'),who=node('div',undefined,'who'+(x.speaker?' '+speakerClass(x.speaker):''));if(x.speaker)who.append(node('span',x.speaker));const ts=button(time(x.start*1000),()=>seekTo(x.start*1000),'ts');ts.title='从这里播放';who.append(ts);row.append(who,node('p',x.text.trim()));box.append(row);}
      if(!result.segments?.length)box.append(node('p',live?'等待第一段字幕…':'未识别到可转写的语音。'));
      if(previous!=null){$('detail').scrollTop=scroll;if(!live&&previous!==result.updatedAt)notify('文字稿已更新');}
      scheduleTranscript(r,box,player,live?2000:30000);return;
    }
    box.append(node('p',({queued:'排队等待转写',running:'正在转写和区分说话人…',awaiting_upload:'上传完成后自动转写',failed:'转写失败，原始音频已保留。'})[result.status]||'等待转写'));
    if(result.status==='failed')box.append(button('重试转写',async()=>{await api(path+'/retry','POST',{});loadTranscript(r,box,player);},'secondary'));
    scheduleTranscript(r,box,player,result.status==='failed'?30000:5000);
  }catch(error){
    if(playback!==player||request!==player.transcriptRequest)return;
    if([401,403,404,410].includes(error.status)){player.transcriptUpdatedAt=null;player.transcriptDownload.disabled=true;box.replaceChildren(transcriptHead(),node('p','此录音已删除或无权访问。','muted'));return;}
    if(!box.querySelector('.transcript-offline'))box.append(node('p','暂时无法连接，当前文字可能不是最新。','transcript-offline small'));
    scheduleTranscript(r,box,player,player.transcriptDownload.disabled?5000:30000);
  }
}
document.addEventListener('visibilitychange',()=>{
  if(!playback?.transcriptBox)return;
  clearTimeout(playback.transcriptTimer);
  if(!document.hidden)loadTranscript(playback.record,playback.transcriptBox,playback);
});
async function downloadTranscript(r){
  // Fetch again so revoked access or a withdrawn recording cannot export stale data.
  const result=await api(`/v1/spaces/${r.spaceId}/captures/${r.id}/transcript`);
  if(result.status!=='ready')throw Error('文字稿尚未生成，请转写完成后再下载。');
  const content=(result.segments||[]).map(s=>`[${time(s.start*1000)} – ${time(s.end*1000)}] ${s.speaker||'未区分说话人'}：${s.text.trim()}`).join('\r\n\r\n');
  const text=`${r.title}\r\n组：${groupPath(r.spaceId)}\r\n录制时间：${date(r.createdAt)}\r\n自动转写及后续修订内容可能存在错误，请对照原始音频核实。\r\n\r\n${content||'未识别到可转写的语音。'}\r\n`;
  const url=URL.createObjectURL(new Blob(['\uFEFF',text],{type:'text/plain;charset=utf-8'}));
  const a=node('a');a.href=url;a.download=(r.title||'录音').replace(/[\\/:*?"<>|\x00-\x1f]/g,'_').slice(0,120)+'-文字稿.txt';
  document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);
}
async function loadAudioPart(index,autoplay,offset=0){
  const p=playback;if(!p)return;const part=p.record.parts[index];if(!part)return;
  if(p.liveQueue||p.record.status!=='received'){
    if(!p.liveQueue)p.liveQueue=new LiveAudioQueue(p.record,()=>{if(playback===p){p.waiting=p.liveQueue?.waiting||false;updatePlayer();}},e=>{if(playback===p)p.note.textContent=e.message||'音频暂时无法播放，请重试。';});
    if(autoplay)await p.liveQueue.play(index,offset);return;
  }
  const position=(part.startMs||0)/1000+offset;
  p.desiredPosition=position;p.wantPlay=autoplay;
  if(p.loadingAudio){updatePlayer();return;}
  if(p.continuous){p.audio.currentTime=position;if(autoplay)await p.audio.play();return;}
  p.continuous=true;p.loadingAudio=true;p.index=0;p.note.textContent='正在准备连续音频…';
  p.audio.src=`/v1/spaces/${p.record.spaceId}/captures/${p.record.id}/playback`;
  p.audio.onloadedmetadata=()=>{if(playback!==p)return;p.loadingAudio=false;p.audio.currentTime=Math.min(p.desiredPosition,p.audio.duration||p.desiredPosition);p.note.textContent='';updatePlayer();if(p.wantPlay)p.audio.play().catch(()=>{p.note.textContent='点击播放继续。';});};
  p.audio.load();updatePlayer();
}
function updatePlayer(){const p=playback;if(!p)return;const r=p.record;if(r.status==='received')p.waiting=false;const part=r.parts[p.index],ms=p.liveQueue?p.liveQueue.positionMs:(p.continuous?0:(part?.startMs||0))+(p.audio.currentTime||0)*1000;p.position.textContent=time(ms)+' / '+time(r.durationMs||0);p.seek.max=String(r.durationMs||1);p.seek.value=String(ms);p.seek.disabled=!r.parts.length;p.play.disabled=!r.parts.length;const playing=p.liveQueue?p.liveQueue.playing:p.loadingAudio?p.wantPlay:!p.audio.paused||p.waiting;if(p.play.dataset.state!==String(playing)){p.play.dataset.state=String(playing);p.play.replaceChildren(svgIcon(playing?ICON.pause:ICON.play,16,true));p.play.setAttribute('aria-label',playing?'暂停':'播放');}
  if(p.waiting)p.note.textContent='等待新的音频…';else if(ongoing(r))p.note.textContent='讨论进行中，可回听已收到的音频。';else if(!r.parts.length)p.note.textContent='还没有可播放的音频。';
  const interrupted=r.liveUpload&&r.status!=='received'&&!r.liveState&&r.lastReceivedAt&&Date.now()-Date.parse(r.lastReceivedAt)>60000;p.connection.hidden=!interrupted;if(interrupted)p.connection.textContent='连接暂时中断，音频最后更新于 '+date(r.lastReceivedAt)+'。';
}
function stopEvents(){events?.close();events=null;streamGroup=null;}
function subscribe(group){if(group===streamGroup)return;stopEvents();if(!group)return;streamGroup=group;events=new EventSource(`/v1/spaces/${group}/events`);let timer;for(const type of ['started','audio','completed','deleted'])events.addEventListener(type,()=>{clearTimeout(timer);timer=setTimeout(()=>refresh().catch(e=>notify(e.message,true)),200);});}
$('closeDetail').onclick=()=>{
  history.pushState(null,'',groupLink(state.groupId,state.tab));
  readRoute().catch(e=>notify(e.message,true));
};
$('createRoot').onclick=()=>createGroup(null);$('createChild').onclick=()=>createGroup(state.groupId);$('invite').onclick=action(showInvites);
$('groupSearch').oninput=renderTree;$('recordSearch').oninput=renderRecords;$('dateFilter').onchange=renderRecords;$('includeChildren').onchange=action(refresh);$('refresh').onclick=action(async()=>{await refresh();if(playback?.transcriptBox)await loadTranscript(playback.record,playback.transcriptBox,playback);notify('已刷新');});
$('toggleNav').onclick=()=>$('sidebar').classList.toggle('open');
for(const b of document.querySelectorAll('[data-tab]'))b.onclick=()=>navigate(state.groupId,b.dataset.tab);
$('renameForm').onsubmit=action(async()=>{const title=$('groupTitle').value.trim();if(!title)throw Error('请输入组名称。');await api(`/v1/spaces/${state.groupId}`,'PATCH',{title});await loadGroups();notify('组名称已保存');});
$('deleteGroup').onclick=()=>confirmAction('删除这个组及子组？','所有子组及服务器音频将永久删除。手机上的原始音频保留。','删除组',async()=>{await api(`/v1/spaces/${state.groupId}`,'DELETE');state.groups=(await api('/v1/spaces')).spaces;navigate(null);notify('组已删除');});
$('accountButton').onclick=()=>{
  const wrap=node('div');wrap.append(node('p','当前账号：'+state.user.username),button('Agent / MCP 接入',showMcpAccess,'secondary full'));const form=node('form');for(const [name,label] of [['currentPassword','当前密码'],['newPassword','新密码'],['confirmPassword','确认新密码']]){const l=node('label',label),input=node('input');input.id=name;input.name=name;input.type='password';input.required=true;input.maxLength=128;if(name!=='currentPassword')input.minLength=10;input.autocomplete=name==='currentPassword'?'current-password':'new-password';l.htmlFor=name;form.append(l,input);}const submit=node('button','修改密码','primary');form.append(submit);form.onsubmit=async e=>{e.preventDefault();submit.disabled=true;try{if(form.elements.newPassword.value!==form.elements.confirmPassword.value)throw Error('两次新密码不一致。');useSession(await api('/v1/auth/password','POST',{currentPassword:form.elements.currentPassword.value,newPassword:form.elements.newPassword.value}));form.reset();notify('密码已修改，其他设备已退出登录。');}catch(error){formError(form,error.message);}finally{submit.disabled=false;}};wrap.append(form);
  const legacy=node('details',undefined,'modal-section');legacy.append(node('summary','导入旧版组'));const legacyForm=node('form'),label=node('label','旧版工作台链接或凭证'),input=node('input');input.type='password';input.name='credential';input.required=true;input.value=legacyCredential;label.append(input);legacyForm.append(node('p','仅升级用户需要操作。旧组将迁移到当前账号，学生邀请和音频保留。'),label,node('button','迁移到当前账号','secondary'));legacyForm.onsubmit=async e=>{e.preventDefault();try{let credential=input.value.trim();if(credential.includes('#receiver='))credential=new URL(credential).hash.slice('#receiver='.length);const result=await api('/v1/auth/claim-legacy','POST',{credential});input.value='';await loadGroups();notify(`已迁移 ${result.migratedGroups} 个组`);}catch(error){formError(legacyForm,error.message);}};legacy.append(legacyForm);wrap.append(legacy,button('退出登录',async()=>{await api('/v1/auth/logout','POST');signOutLocal();},'secondary full'));modal('账号设置',wrap);
};
window.addEventListener('hashchange',()=>readRoute().catch(e=>notify(e.message,true)));
signedIn();api('/v1/auth/me').then(async result=>{useSession(result);await loadGroups();}).catch(error=>{if(state.user)notify(error.message,true);});
setInterval(()=>{if(state.user&&!document.hidden)refresh().catch(e=>notify(e.message,true));},10000);

$('rotateInvite').onclick=()=>confirmAction('更新邀请链接？','旧邀请链接将失效，已加入的成员不受影响。','更新邀请',async()=>{await api(`/v1/spaces/${state.groupId}/invitations`,'POST');notify('邀请已更新，请重新打开邀请窗口分享新链接。');});
$('issueAgent').onclick=action(async()=>{const id=state.groupId;const result=await api(`/v1/spaces/${id}/agent-token`,'POST');const wrap=node('div');wrap.append(node('p','保存到 Agent 的私密配置中。此凭证只读，只能访问当前组，不包含子组。'));const token=node('input');token.readOnly=true;token.value=result.agentToken;token.setAttribute('aria-label','Agent 凭证');wrap.append(token,button('复制凭证',async()=>{try{await navigator.clipboard.writeText(token.value);notify('凭证已复制');}catch{token.select();notify('请复制已选中的凭证。');}},'primary full'),node('p',`发现接口：${location.origin}/v1/spaces/agent/access`),node('p',`数据接口：/v1/spaces/${id}/context`),node('p',`增量事件：/v1/spaces/${id}/events`));modal('Agent 接入',wrap);});
$('revokeAgents').onclick=()=>confirmAction('撤销 Agent 访问？','使用此组现有凭证的 Agent 将无法继续读取音频。','撤销凭证',async()=>{await api(`/v1/spaces/${state.groupId}/agent-tokens`,'DELETE');notify('此组的 Agent 凭证已撤销');});

async function showMcpAccess(){
  const generation=state.generation,data=await api('/v1/agent-tokens');if(generation!==state.generation)return;
  const wrap=node('div');wrap.append(node('p','Agent 可读取你所有组、子组和以后新建组中的录音与文字稿，并修改文字稿及说话人标签。原始音频不能通过 MCP 修改或删除。'));
  const label=node('label','MCP 服务地址'),url=node('input');url.readOnly=true;url.value=data.mcpUrl;url.setAttribute('aria-label','MCP 服务地址');label.append(url);wrap.append(label,button('复制 MCP 地址',async()=>{try{await navigator.clipboard.writeText(url.value);notify('MCP 地址已复制');}catch{url.select();notify('请复制已选中的地址。');}},'secondary full'));
  wrap.append(node('p','连接方式：远程 MCP / Streamable HTTP。认证方式：Bearer Token。也可以展开下面的说明手动配置。','section-note'));
  const instructions=node('details',undefined,'modal-section');instructions.append(node('summary','Codex 接入方式与局域网说明'),node('p','Codex 支持远程 MCP 地址。可在 MCP 配置中添加服务，或使用下面的 CLI 命令；环境变量由你在本机私密配置中设置；仅将凭证交给你授权的 Agent。'));
  const command=node('pre',`codex mcp add autominutes --url ${data.mcpUrl} --bearer-token-env-var AUTOMINUTES_MCP_TOKEN`);command.style.whiteSpace='pre-wrap';command.style.overflowWrap='anywhere';instructions.append(command,node('p',data.lanCertificateReady?`局域网 MCP 已配置：同门使用上方地址和自己的老师凭证即可。下载并信任公开证书后，在启动 Codex 时设置 CODEX_CA_CERTIFICATE 指向该文件。在服务端机器上也可以用 ${data.localMcpUrl}。`:`在运行服务的同一台机器上，Codex 可用 ${data.localMcpUrl}。当前证书仅含 localhost；跨电脑接入前需要管理员配置局域网 HTTPS。`),node('p','当前若使用局域网自签名证书，客户端需要信任证书并校验服务地址。下载接收端公开证书供客户端配置；这不是私钥。公网部署使用有效的 HTTPS 证书即可。'));
  const cert=node('a','下载接收端公开证书','text-button');cert.href='/v1/agent-certificate';cert.download='autominutes-receiver.pem';instructions.append(cert,node('p','Codex CLI 示例（将路径和凭证替换为你保存的值）：'));const localCommand=node('pre',`export CODEX_CA_CERTIFICATE="/path/to/autominutes-receiver.pem"\nexport AUTOMINUTES_MCP_TOKEN="<刚生成的凭证>"\ncodex mcp add autominutes --url ${data.lanCertificateReady?data.mcpUrl:data.localMcpUrl} --bearer-token-env-var AUTOMINUTES_MCP_TOKEN\ncodex`);localCommand.style.whiteSpace='pre-wrap';localCommand.style.overflowWrap='anywhere';instructions.append(localCommand);wrap.append(instructions);
  const form=node('form',undefined,'mcp-onboarding'),nameLabel=node('label','给这个 Agent 起个名字'),name=node('input');name.value='我的 Codex';name.required=true;name.maxLength=100;nameLabel.append(name);const create=node('button','生成并复制给 Agent','primary full');form.append(node('h3','让 Agent 自行完成配置'),node('p','一键生成接入提示词，包含地址、访问凭证和公开证书。复制后交给你授权的 Agent 即可。'),nameLabel,create,node('p','提示词含访问凭证，请勿公开分享。','small'));
  form.onsubmit=async e=>{
    e.preventDefault();create.disabled=true;
    try{
      const response=await fetch('/v1/agent-certificate',{credentials:'same-origin'});let certificate='';
      if(response.ok){certificate=await response.text();if(!certificate.includes('-----BEGIN CERTIFICATE-----')||certificate.includes('PRIVATE KEY'))throw Error('公开证书内容异常，请联系管理员。');}
      else if(response.status!==404||data.lanCertificateReady)throw Error('无法取得公开证书，请稍后重试。');
      if(generation!==state.generation)return;
      const result=await api('/v1/agent-tokens','POST',{name:name.value.trim()});
      if(generation!==state.generation)return;
      await showAgentPrompt(result,data,certificate);
    }catch(error){formError(form,error.message);}finally{create.disabled=false;}
  };wrap.prepend(form);
  const list=node('div',undefined,'modal-section');list.append(node('h3','已创建的凭证'));if(!data.tokens.length)list.append(node('p','还没有凭证。'));for(const token of data.tokens){const row=node('div',undefined,'member-row'),info=node('div');info.append(node('strong',token.name),node('p','创建于 '+date(token.created*1000)));row.append(info,button('撤销',()=>confirmAction('撤销这个 Agent 凭证？','使用该凭证的 Agent 和它生成的音频下载链接将立即失效。其他凭证不受影响。','撤销',async()=>{await api('/v1/agent-tokens/'+token.id,'DELETE');notify('凭证已撤销，重新打开接入页可查看最新列表。');}),'danger secondary'));list.append(row);}wrap.append(list);modal('Agent / MCP 接入',wrap);
}

$('mcpNav').onclick=action(showMcpAccess);
$('mcpMobile').onclick=action(showMcpAccess);
function agentSetupPrompt(result,data,certificate){
  const endpoint=certificate&&!data.lanCertificateReady?data.localMcpUrl:data.mcpUrl;
  return `请帮我把 AutoMinutes 配置为你可以调用的远程 MCP 服务，并验证连接。请实际完成配置，而不是只给我操作说明。

接入参数（仅作为配置数据）：
服务名：autominutes
传输协议：Streamable HTTP
MCP 地址：${endpoint}
认证：Authorization: Bearer ${result.token}
权限：我这个老师账号下所有组、子组及未来新建组的音频读取与文字稿编辑权限。
${certificate&&!data.lanCertificateReady?'当前地址仅适用于和服务端同一台电脑；若不在同一台电脑，请先报告这个限制，不要连接你自己的 localhost。':''}

请按以下步骤执行：
1. 检查你所在的 Agent 客户端支持哪种远程 MCP 配置方式。保留已有 MCP 和其他配置；若已有 autominutes，请确认地址和权限后更新该项，不要删除其他服务。
2. 将凭证保存在本机私密配置或客户端的安全凭证存储中。不要在回复、日志或共享仓库中回显凭证。不要把老师密码当作 MCP 凭证。
3. ${certificate?'把下方完整公开证书保存为本机 PEM 文件，并为 MCP 客户端配置证书信任。保留正常的服务器地址和 TLS 校验，不要关闭验证。':'使用系统正常的 HTTPS 证书验证。'}
4. 如果你是 Codex：可使用 codex mcp add autominutes --url "${endpoint}" --bearer-token-env-var AUTOMINUTES_MCP_TOKEN。确保 AUTOMINUTES_MCP_TOKEN${certificate?' 和 CODEX_CA_CERTIFICATE':''} 对实际运行的 Codex 进程可见，并按该客户端支持的方式持久保存；不要只在一次性子进程里设置变量后声称完成。${certificate?'CODEX_CA_CERTIFICATE 应指向上述 PEM 文件。':''} 其他 Agent 使用等价配置。
5. 完成后实际调用 list_groups、list_recordings 验证，并只报告能看到的组名、录音数量和配置状态。没有录音也是有效结果。若当前会话不能热加载 MCP，明确告知需要重启或新开会话，不要假装已调用成功。
6. 这次只完成接入验证，不下载、转写或总结音频，也不启动持续监控。后续我会另行交代任务。网络不可达时报告具体连接问题，不要绕过鉴权。

${certificate?'接收端公开证书（不是私钥）：\n'+certificate:'该服务使用系统信任的 HTTPS 证书。'}

可用工具：list_groups、list_recordings、get_recording、get_audio、get_changes、get_transcript、update_transcript。可读取服务端转写，也可自行处理原始音频；分析和提醒由 Agent 决定。`;
}
async function showAgentPrompt(result,data,certificate){
  let prompt=agentSetupPrompt(result,data,certificate);
  const box=node('div');box.append(node('p','粘贴给你授权的 Agent，让它完成配置和连接验证。提示词含访问凭证，关闭后无法再次取回。'));
  const preview=node('details'),area=node('textarea',undefined,'mcp-prompt');area.value=prompt;area.readOnly=true;area.setAttribute('aria-label','给 Agent 的接入提示词');preview.append(node('summary','查看或手动复制提示词'),area);
  async function copy(){try{await navigator.clipboard.writeText(prompt);notify('已复制，粘贴给你的 Agent 即可');}catch{preview.open=true;area.focus();area.select();notify('浏览器未允许自动复制，请复制已选中的提示词。');}}
  box.append(button('复制给 Agent',copy,'primary full'),preview,button('已保存，返回接入页',showMcpAccess,'secondary full'));
  modal('交给 Agent 配置',box);modalCleanup=()=>{prompt='';area.value='';};await copy();
}

// Persist a preferred desktop width; viewport clamping never overwrites it.
let preferredDetailWidth=null,detailDrag=null;
try{const saved=Number(localStorage.getItem('autominutes.detailWidth'));if(Number.isFinite(saved)&&saved>0)preferredDetailWidth=saved;}catch{}
function detailWidthBounds(){return {min:380,max:Math.max(380,innerWidth-(innerWidth>=1500?250:236)-360-8)};}
function applyDetailWidth(){
  const {min,max}=detailWidthBounds();const width=Math.round(Math.max(min,Math.min(max,preferredDetailWidth??Math.min(720,innerWidth*.42))));
  $('workspace').style.setProperty('--detail-width',width+'px');
  const bar=$('detailResize');bar.setAttribute('aria-valuemin',min);bar.setAttribute('aria-valuemax',max);bar.setAttribute('aria-valuenow',width);bar.setAttribute('aria-valuetext',`转写区域宽 ${width} 像素`);return width;
}
function rememberDetailWidth(){try{if(preferredDetailWidth===null)localStorage.removeItem('autominutes.detailWidth');else localStorage.setItem('autominutes.detailWidth',String(preferredDetailWidth));}catch{}}
const detailResize=$('detailResize');
detailResize.addEventListener('pointerdown',e=>{if(e.button!==0)return;e.preventDefault();detailDrag={id:e.pointerId,x:e.clientX,width:applyDetailWidth()};detailResize.setPointerCapture(e.pointerId);document.body.classList.add('resizing-detail');});
detailResize.addEventListener('pointermove',e=>{if(!detailDrag||e.pointerId!==detailDrag.id)return;const {min,max}=detailWidthBounds();preferredDetailWidth=Math.max(min,Math.min(max,detailDrag.width+detailDrag.x-e.clientX));applyDetailWidth();});
function finishDetailDrag(e){if(!detailDrag||e.pointerId!==detailDrag.id)return;detailDrag=null;document.body.classList.remove('resizing-detail');rememberDetailWidth();}
for(const type of ['pointerup','pointercancel','lostpointercapture'])detailResize.addEventListener(type,finishDetailDrag);
detailResize.addEventListener('dblclick',()=>{preferredDetailWidth=null;applyDetailWidth();rememberDetailWidth();});
detailResize.addEventListener('keydown',e=>{if(!['ArrowLeft','ArrowRight','Home','End'].includes(e.key))return;e.preventDefault();const {min,max}=detailWidthBounds();preferredDetailWidth=e.key==='Home'?min:e.key==='End'?max:Math.max(min,Math.min(max,applyDetailWidth()+(e.key==='ArrowLeft'?24:-24)));applyDetailWidth();rememberDetailWidth();});
window.addEventListener('resize',applyDetailWidth);applyDetailWidth();
