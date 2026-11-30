
(function(){
  function el(id){ return document.getElementById(id); }
  var toggle=el('chatToggle'), panel=el('chatPanel');
  if (!toggle || !panel) return;
  var nameInput=el('chatName'), ip=el('chatIP'), status=el('chatStatus'), log=el('chatLog'), myInfo=el('chatMyInfo');
  var renameBtn=el('chatRename'), saveColor=el('chatSaveColor');
  var offlineEl=el('chatOffline'), offlineText=el('chatOfflineText'), manualBtn=el('chatManualConnect');
  var text=el('chatText'), sendBtn=el('chatSend'), limitInput=el('chatLimit'), saveLimit=el('chatSaveLimit');
  var visibleLimitInput=el('chatVisibleLimit'), visibleSaveLimit=el('chatVisibleSaveLimit');
  var socket=null, phase='idle', clientID='', limit=1000, visibleLimit=200, lastReportedRead=0, unread=0, sequence=0, connectTimer=null, available=true;
  // 断线自动重连：指数退避，最多自动重试 MAX_RECONNECT 次，之后转为手动连接页
  var reconnectTimer=null, reconnectAttempts=0, autoStopped=false, MAX_RECONNECT=5, offlineReason='';
  var records=[], notices=[], seen=new Set(), pending={};
  var settingsToggle=el('chatSettingsToggle'), devicesToggle=el('chatDevicesToggle'), deviceList=el('chatDeviceList');
  var chatPage=el('chatPageChat'), deviceCount=el('chatDevicesCount');
  var swatchWrap=el('chatSwatches'), myColor=-1, chosenColor=-1;
  var logPosition=0, followLatest=true;
  function messagesVisible(){return !document.hidden && !panel.hidden && !chatPage.hidden && !document.querySelector('dialog[open]');}
  function maxVisibleId(){return records.length ? records[records.length-1].id : 0;}
  // 已读水位线上报：视图可见时防抖 500ms 后把本机已读最大 id 发回服务端持久化；sendRaw 不占 pending，避免无回执请求堆积
  var readTimer=null;
  function sendRaw(type,fields){
    if(!socket || socket.readyState!==WebSocket.OPEN || phase!=='ready') return false;
    var requestId=Date.now().toString(36)+'-'+(++sequence)+'-'+Math.random().toString(36).slice(2);
    try{socket.send(JSON.stringify(Object.assign({type:type,requestId:requestId},fields)));return true;}catch(e){return false;}
  }
  function reportRead(){
    var id=maxVisibleId();
    if(!id || id<=lastReportedRead) return;
    if(sendRaw('read',{lastId:id})) lastReportedRead=id;
  }
  function markRead(){if(messagesVisible()){unread=0;updateToggle();clearTimeout(readTimer);readTimer=setTimeout(reportRead,500);}}
  function restoreLog(){if(!panel.hidden && !chatPage.hidden) log.scrollTop=followLatest ? log.scrollHeight : logPosition;}
  log.addEventListener('scroll',function(){if(!panel.hidden && !chatPage.hidden){logPosition=log.scrollTop;followLatest=log.scrollHeight-log.scrollTop-log.clientHeight<60;}});
  document.addEventListener('canyou:beforelayout',function(){if(!panel.hidden){logPosition=log.scrollTop;followLatest=log.scrollHeight-log.scrollTop-log.clientHeight<60;}});
  document.addEventListener('canyou:layout',function(){restoreLog();markRead();});
    // 软键盘开合只触发 visualViewport resize（workspace 仅调整 .wrap 高度），不会派发 canyou:layout；
    // 这里补挂：仍处于跟随最新状态时重新贴底，修正键盘压缩视口造成的滚动错位
    if(window.visualViewport)visualViewport.addEventListener('resize',function(){if(followLatest)restoreLog();});
  document.addEventListener('canyou:visibility',markRead);
  document.addEventListener('visibilitychange',markRead);
  // 平级视图由工作区统一管理；聊天连接和数据更新不改变导航。
  function touchInput(){return window.matchMedia('(pointer:coarse)').matches || window.innerWidth<768;}
  function inputHint(){el('chatInputHint').textContent=touchInput() ? '回车换行 · 点击发送' : 'Enter 发送 · Shift+Enter 换行';}
  window.addEventListener('resize',inputHint);inputHint();
  // 头像底色按设备序号（allowed_devices 主键）散列取色，同一设备颜色稳定；无序号时退回设备指纹。
  function avatarHue(id){ var h=0; for(var i=0;i<id.length;i++){ h=(h*31+id.charCodeAt(i))>>>0; } return h%360; }
  function colorKey(no, clientId){ return no ? String(no) : clientId; }
  // 预设头像底色（数量须与后端 chatAvatarColors=8 一致）；设备登记时随机分配、设置页可手动改
  var AVATAR_COLORS=['#4f6ef7','#0ea5a4','#22a06b','#f2884b','#8b5cf6','#e5484d','#ec4899','#eab308'];
  // 有预设色(0..7)用之；否则(未登记/老设备 color=-1)回退按编号散列取色
  function avatarColor(color, no, clientId){ return (color>=0 && color<AVATAR_COLORS.length) ? AVATAR_COLORS[color] : ('hsl('+avatarHue(colorKey(no,clientId))+' 62% 52%)'); }
  // 设置页底色选择器：渲染 8 个色块，选中态用 chosenColor，连接就绪且无待处理请求时才可点击
  function renderSwatches(){
    if(!swatchWrap) return;
    swatchWrap.textContent='';
    var enabled=phase==='ready' && !pending.color;
    AVATAR_COLORS.forEach(function(color,i){
      var btn=document.createElement('button');
      btn.type='button';btn.className='chat-swatch';btn.style.background=color;
      btn.setAttribute('aria-label','头像颜色 '+(i+1));
      btn.setAttribute('aria-pressed',String(i===chosenColor));
      btn.disabled=!enabled;
      btn.addEventListener('click',function(){
        if(i===chosenColor || phase!=='ready' || pending.color) return;
        chosenColor=i;renderSwatches();controls();
      });
      swatchWrap.appendChild(btn);
    });
  }
  function deviceTag(no){ return no ? ' · #'+no : ''; }
    // 统一时间戳格式：2026-11-17 9:49:58 AM
    function fmtStamp(ts){
      var d=new Date(ts), p=function(n){ return (n<10?'0':'')+n; };
      var h=d.getHours(), ap=h<12?'AM':'PM'; h=h%12; if(h===0)h=12;
      return d.getFullYear()+'-'+p(d.getMonth()+1)+'-'+p(d.getDate())+' '+h+':'+p(d.getMinutes())+':'+p(d.getSeconds())+' '+ap;
    }
  function renderDevices(devices){
    deviceList.textContent='';deviceCount.textContent=devices.length;
    var label='在线设备('+devices.length+')';el('chatDevicesLabel').textContent=label;devicesToggle.title=label;
    var note=el('chatDevicesNote');note.hidden=!!devices.length;
    devices.forEach(function(device){
      var row=document.createElement('li');row.className='chat-device';
      var avatar=document.createElement('div');avatar.className='chat-avatar';
      var initial=device.no ? String(device.no) : (Array.from(device.name||'?')[0]||'?');
      avatar.textContent=initial.toUpperCase();
      avatar.style.background=avatarColor(device.color,device.no,device.clientId);
      var box=document.createElement('div');box.className='chat-device-info';
      var name=document.createElement('div');name.className='chat-device-name';name.textContent=device.name;
      if(device.clientId===clientID){var badge=document.createElement('span');badge.className='chat-badge';badge.textContent='我';name.appendChild(badge);}
      var meta=document.createElement('div');meta.className='chat-device-meta';meta.textContent=device.ip+deviceTag(device.no)+(device.clientId ? ' · '+device.clientId : '');
      box.appendChild(name);box.appendChild(meta);row.appendChild(avatar);row.appendChild(box);deviceList.appendChild(row);
    });
  }
  function appendNotice(message,time){
    var nearBottom=log.scrollHeight-log.scrollTop-log.clientHeight<60;
    var placeholder=log.querySelector('.chat-empty');if(placeholder)placeholder.remove();
    var row=document.createElement('div');row.className='chat-system';
    row.textContent=fmtStamp(time || Date.now())+(message ? ' · '+message : '');log.appendChild(row);notices.push(row);
    // 系统提示不占用户消息条数，单独限制数量以避免长时间连接累积。
    while(notices.length>100)notices.shift().remove();
    if(nearBottom)log.scrollTop=log.scrollHeight;
  }
  function defaultName(){
    var ua=navigator.userAgent;
    if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) return 'iPad';
    if (/iPhone|iPod/.test(ua)) return 'iPhone';
    if (/Android/.test(ua)) return /Mobile/.test(ua) ? 'Android 手机' : 'Android 平板';
    if (/Windows/.test(ua)) return 'Windows 电脑';
    if (/Macintosh|Mac OS/.test(ua)) return 'Mac';
    if (/Linux/.test(ua)) return 'Linux 电脑';
    return '未知设备';
  }
  // 设备唯一标识已由 identityScript 在页面加载时算好并挂到 window.CANYOU_DID，此处直接取用。
  var didEl=el('chatDID'); if(didEl) didEl.textContent=window.CANYOU_DID || '未知';
  var myNoEl=el('chatMyNo');
  try { nameInput.value=localStorage.getItem('canyou.chat.name') || defaultName(); }
  catch(e){ nameInput.value=defaultName(); }
  function rememberName(name){ try { localStorage.setItem('canyou.chat.name',name); } catch(e){} }
  function setStatus(message,kind,target){
    var node=target==='settings' ? el('settingsStatus') : status;
    node.textContent=message;node.className='chat-status '+(kind||'');
    if(!target){
      var devices=el('devicesStatus'), settings=el('settingsStatus');
      devices.textContent=phase==='ready' ? '设备列表实时更新' : '设备列表暂不可用 · '+message;
      devices.className='chat-status '+(kind||'');
      settings.textContent=phase==='ready' ? '设备设置已就绪' : '设备设置暂不可用，外观设置仍可使用';
      settings.className='chat-status '+(kind||'');
    }
  }
  function updateToggle(){
    document.querySelectorAll('[data-unread]').forEach(function(b){b.hidden=!unread;b.textContent=unread>99 ? '99+' : String(unread);b.setAttribute('aria-label',unread+' 条未读消息');});
  }
  function controls(){
    var ready=phase==='ready';
    // 未连接/断线时显示手动连接页（覆盖聊天区），ready/syncing 时隐藏
    var connected=phase==='ready'||phase==='syncing';
    if(!available || connected){ offlineEl.hidden=true; }
    else {
      offlineEl.hidden=false;
      if(phase==='connecting') offlineText.textContent='正在连接聊天室…';
      else if(autoStopped) offlineText.textContent=(offlineReason ? offlineReason+'：' : '')+'连接服务失败，请确认服务可用后手动连接';
      else offlineText.textContent='连接已断开，正在自动重连…';
      manualBtn.disabled=phase==='connecting';
    }
    // 在线设备入口始终占位，连接就绪前仅禁用，避免刷新或重连时顶栏跳动。
    devicesToggle.disabled=!ready;
    settingsToggle.hidden=false;
    nameInput.disabled=!ready || !!pending.rename;
    renameBtn.disabled=!ready || !!pending.rename;
    text.disabled=!ready || !!pending.message;
    sendBtn.disabled=!ready || !!pending.message || !text.value.trim();
    sendBtn.textContent=pending.message ? '发送中' : '发送';
    limitInput.disabled=!ready || !!pending.retention;
    saveLimit.disabled=!ready || !!pending.retention;
    if(visibleLimitInput) visibleLimitInput.disabled=!ready || !!pending.visible;
    if(visibleSaveLimit) visibleSaveLimit.disabled=!ready || !!pending.visible || Number(visibleLimitInput && visibleLimitInput.value)===visibleLimit;
    // 底色色块：连接就绪且无待处理改色请求时可点；保存按钮仅在选择与已保存值不同时可用
    var swatchEnabled=ready && !pending.color;
    swatchWrap.querySelectorAll('.chat-swatch').forEach(function(b){b.disabled=!swatchEnabled;});
    saveColor.disabled=!swatchEnabled || chosenColor<0 || chosenColor===myColor;
    saveColor.textContent=pending.color ? '保存中' : '保存颜色';
  }
  function resetPending(){ pending={}; controls(); }
  function clearReconnect(){ if(reconnectTimer){ clearTimeout(reconnectTimer); reconnectTimer=null; } }
  function dropSocket(){ var old=socket; socket=null; clearTimeout(connectTimer); phase='idle'; if(old){ try{ old.close(); }catch(e){} } }
  // 手动点击“连接/重新连接”：清零退避计数后重新尝试
  function manualConnect(){ reconnectAttempts=0; autoStopped=false; offlineReason=''; clearReconnect(); connect(true); }
  // 指数退避自动重连，超过上限则放弃自动、转手动连接页
  function scheduleReconnect(){
    clearReconnect();
    reconnectAttempts++;
    if(reconnectAttempts>MAX_RECONNECT){ autoStopped=true; setStatus('连接服务失败，请确认服务可用后手动连接','bad'); controls(); return; }
    var delay=Math.min(2000*Math.pow(2,reconnectAttempts-1),20000);
    setStatus('连接已断开，'+Math.round(delay/1000)+' 秒后自动重连（第 '+reconnectAttempts+'/'+MAX_RECONNECT+' 次）…','bad');
    reconnectTimer=setTimeout(function(){ reconnectTimer=null; if(socket || !available) return; connect(); }, delay);
    controls();
  }
  // 断线统一入口：仍可用且未放弃自动重连则退避重试，否则停在手动连接页
  function handleDisconnect(){
    renderDevices([]);
    if(!available || autoStopped){ controls(); return; }
    scheduleReconnect();
  }
  function prune(oldest){
    while(records.length && ((oldest && records[0].id<oldest) || records.length>visibleLimit)){
      var row=records.shift(); seen.delete(row.id); row.node.remove();
      // 被裁剪的行可能仍挂在待删除的勾选集合里，同步移除避免误删已不存在的 id
      if(selecting && selected[row.id]){ delete selected[row.id]; updateSelectCount(); }
    }
  }
  function appendMessages(messages,historical){
    var nearBottom=log.scrollHeight-log.scrollTop-log.clientHeight<60;
    var fragment=document.createDocumentFragment(), added=0;
    messages.forEach(function(m){
      if(seen.has(m.id)) return;
      seen.add(m.id); added++;
      var own=m.clientId===clientID;
      var row=document.createElement('div'); row.className='chat-msg-row'+(own ? ' own' : ''); row.dataset.mid=m.id;
      var avatar=document.createElement('div'); avatar.className='chat-avatar';
      var initial=m.no ? String(m.no) : (Array.from(m.name||'?')[0]||'?');
      avatar.textContent=initial.toUpperCase();
      avatar.dataset.cid=m.clientId; avatar.dataset.no=m.no;
      avatar.style.background=avatarColor(m.color,m.no,m.clientId);
      var msg=document.createElement('div'); msg.className='chat-message'+(own ? ' own' : '');
      var meta=document.createElement('div'); meta.className='chat-meta';
      meta.textContent=own ? fmtStamp(m.time) : (m.name+'（'+m.ip+'）\n'+fmtStamp(m.time));
      var body=document.createElement('div'); body.className='chat-body'; body.textContent=m.text;
      msg.appendChild(meta); msg.appendChild(body);
      row.appendChild(avatar); row.appendChild(msg);
      fragment.appendChild(row); records.push({id:m.id,node:row});
    });
    var placeholder=log.querySelector('.chat-empty'); if(placeholder && added) placeholder.remove();
    log.appendChild(fragment); prune(0);
    // 多选模式中新到达的自己的消息也要挂上勾选圈（他人消息不参与删除）
    if(selecting)fragment.querySelectorAll('.chat-msg-row.own').forEach(decorateRow);
    if(historical){followLatest=true;restoreLog();}
    else if(followLatest && nearBottom){restoreLog();}
    if(!historical && !messagesVisible()){unread+=added;updateToggle();}
    else if(!historical && messagesVisible()){clearTimeout(readTimer);readTimer=setTimeout(reportRead,500);}
  }
  // 头像颜色更新后，刷新聊天区已渲染历史消息的头像底色（按 clientId 匹配）
  function recolorMessages(clientId,color){
    var nodes=log.querySelectorAll('.chat-avatar');
    for(var i=0;i<nodes.length;i++){ var a=nodes[i];
      if(a.dataset.cid===clientId) a.style.background=avatarColor(color,Number(a.dataset.no)||0,clientId);
    }
  }
  // ===== 单击复制 + 气泡提示 + 长按多选删除 =====
  // toast 单节点复用：挂在聊天页正中（.chat-chat 自带相对定位），加 show 淡入，1.5s 后移除，靠 CSS 过渡慢慢淡出
  var toastNode=null,toastTimer=null;
  function showToast(message){
    if(!toastNode){ toastNode=document.createElement('div'); toastNode.className='chat-toast'; toastNode.setAttribute('role','status'); chatPage.appendChild(toastNode); }
    toastNode.textContent=message;
    toastNode.classList.remove('show'); void toastNode.offsetWidth; toastNode.classList.add('show');
    clearTimeout(toastTimer); toastTimer=setTimeout(function(){ toastNode.classList.remove('show'); },1500);
  }
  // 局域网 http 访问不是安全上下文，Clipboard API 不可用，回退隐藏 textarea + execCommand
  function copyText(value,done){
    if(navigator.clipboard && navigator.clipboard.writeText){
      navigator.clipboard.writeText(value).then(function(){ done(true); },function(){ legacyCopy(value,done); });
      return;
    }
    legacyCopy(value,done);
  }
  function legacyCopy(value,done){
    var box=document.createElement('textarea'); box.value=value; box.setAttribute('readonly','');
    box.style.position='fixed'; box.style.left='-9999px'; box.style.top='0'; document.body.appendChild(box);
    box.select(); var ok=false;
    try{ ok=document.execCommand('copy'); }catch(e){ ok=false; }
    box.remove(); done(ok);
  }
  // 多选状态：仅自己的消息（.own 行）可勾选删除
  var selecting=false, selected={};
  function decorateRow(row){
    if(row.querySelector('.chat-check')) return;
    row.classList.add('selectable');
    var check=document.createElement('span'); check.className='chat-check'; check.setAttribute('aria-hidden','true');
    row.appendChild(check);
  }
  function enterSelect(firstRow){
    if(selecting) return;
    selecting=true; panel.classList.add('chat-selecting');
    log.querySelectorAll('.chat-msg-row.own').forEach(decorateRow);
    el('chatSelectBar').hidden=false;
    if(firstRow) toggleSelect(firstRow); else updateSelectCount();
  }
  function exitSelect(){
    if(!selecting) return;
    selecting=false; selected={}; panel.classList.remove('chat-selecting');
    log.querySelectorAll('.chat-msg-row').forEach(function(row){
      row.classList.remove('selectable','selected');
      var check=row.querySelector('.chat-check'); if(check) check.remove();
    });
    el('chatSelectBar').hidden=true;
  }
  function toggleSelect(row){
    var id=Number(row.dataset.mid); if(!id) return;
    if(selected[id]){ delete selected[id]; row.classList.remove('selected'); }
    else { selected[id]=row; row.classList.add('selected'); }
    updateSelectCount();
  }
  // 全选/取消全选：own 行里若还有未勾选的则一次性勾满，否则清空
  function ownRows(){ return Array.prototype.slice.call(log.querySelectorAll('.chat-msg-row.own')); }
  function toggleSelectAll(){
    var rows=ownRows();
    var allSelected=rows.length>0 && rows.every(function(r){ return selected[Number(r.dataset.mid)]; });
    if(allSelected){ rows.forEach(function(r){ var id=Number(r.dataset.mid); if(selected[id]){ delete selected[id]; r.classList.remove('selected'); } }); }
    else { rows.forEach(function(r){ var id=Number(r.dataset.mid); if(!id) return; selected[id]=r; r.classList.add('selected'); }); }
    updateSelectCount();
  }
  function updateSelectCount(){
    var n=Object.keys(selected).length;
    var rows=ownRows();
    var allSelected=rows.length>0 && rows.every(function(r){ return selected[Number(r.dataset.mid)]; });
    el('chatSelectCount').textContent='已选 '+n+' 条';
    var allBtn=el('chatSelectAll');
    if(allBtn){
      allBtn.disabled=rows.length===0 || !!pending.delete;
      allBtn.textContent=allSelected ? '取消全选' : '全选';
    }
    el('chatSelectDelete').disabled=n===0 || !!pending.delete;
    el('chatSelectDelete').textContent=pending.delete ? '删除中' : '删除';
  }
  function removeMessages(ids){
    var set={}; ids.forEach(function(id){ set[id]=true; });
    for(var i=records.length-1;i>=0;i--){
      var row=records[i];
      if(set[row.id]){ row.node.remove(); seen.delete(row.id); records.splice(i,1); if(selecting && selected[row.id]) delete selected[row.id]; }
    }
    // 全删空后恢复空态占位
    if(!records.length && !notices.length && !log.querySelector('.chat-empty')){
      var empty=document.createElement('div'); empty.className='chat-empty'; empty.textContent='暂无聊天记录，发送第一条消息吧'; log.appendChild(empty);
    }
  }
  // 长按 550ms 进入多选；期间位移超 12px 视为滚动，取消计时。suppressClick 吞掉长按后浏览器补发的 click，避免刚勾选又被切换掉
  var pressTimer=null,pressPos=null,suppressClick=0;
  function clearPress(){ if(pressTimer){ clearTimeout(pressTimer); pressTimer=null; } pressPos=null; }
  log.addEventListener('pointerdown',function(e){
    if(e.pointerType==='mouse' && e.button!==0) return;
    var row=e.target.closest ? e.target.closest('.chat-msg-row') : null;
    if(!row || selecting) return; // 多选模式下勾选由 click 处理
    if(!row.classList.contains('own')) return; // 仅自己的消息可长按进入删除多选
    pressPos={x:e.clientX,y:e.clientY};
    pressTimer=setTimeout(function(){ pressTimer=null; suppressClick=Date.now(); enterSelect(row); },550);
  });
  log.addEventListener('pointermove',function(e){
    if(pressTimer && pressPos && Math.max(Math.abs(e.clientX-pressPos.x),Math.abs(e.clientY-pressPos.y))>12) clearPress();
  });
  log.addEventListener('pointerup',clearPress);
  log.addEventListener('pointercancel',clearPress);
  log.addEventListener('click',function(e){
    var row=e.target.closest ? e.target.closest('.chat-msg-row') : null;
    if(!row) return;
    if(Date.now()-suppressClick<800) return;
    if(selecting){ if(row.classList.contains('own')) toggleSelect(row); return; }
    var body=row.querySelector('.chat-body'); if(!body) return;
    copyText(body.textContent,function(ok){ showToast(ok ? '已复制' : '复制失败，请长按消息用系统方式复制'); });
  });
  function validName(){
    var name=nameInput.value.trim();
    if(!name || Array.from(name).length>32 || /[\u0000-\u001f\u007f-\u009f]/.test(name)){
      setStatus('设备名称须为 1–32 个字符，不能含控制字符','bad','settings'); return '';
    }
    return name;
  }
  function send(type,fields){
    if(!socket || socket.readyState!==WebSocket.OPEN || phase!=='ready') return false;
    var requestId=Date.now().toString(36)+'-'+(++sequence)+'-'+Math.random().toString(36).slice(2);
    var data=Object.assign({type:type,requestId:requestId},fields);
    try{socket.send(JSON.stringify(data));pending[type]={id:requestId};controls();return true;}
    catch(e){delete pending[type];controls();setStatus('发送失败，输入已保留，请重新连接','bad',type==='message'?'chat':'settings');return false;}
  }
  function connect(manual){
    if(socket || !available) return;
    if(manual){ reconnectAttempts=0; autoStopped=false; offlineReason=''; }
    clearReconnect();
    sequence++;
    var ws;
    var fp=window.CANYOU_DID||'';
    // 连接不再传 name：设备名由后台按 allowed_devices 登记下发，welcome 事件里采用并回显
    try{ws=new WebSocket((location.protocol==='https:' ? 'wss://' : 'ws://')+location.host+'/ws/chat?'+(fp ? 'id='+fp : ''));}
    catch(e){ setStatus('无法建立消息连接，请检查浏览器或网络','bad'); handleDisconnect(); return; }
    socket=ws;phase='connecting';resetPending();setStatus('正在连接…');controls();
    connectTimer=setTimeout(function(){ if(socket===ws && phase!=='ready'){ setStatus('连接超时，正在重试…','bad'); try{ws.close();}catch(e){} } },20000);
    ws.onopen=function(){if(socket===ws){phase='syncing';setStatus('正在加载历史…');controls();}};
    ws.onmessage=function(event){
      if(socket!==ws) return;
      var data; try{data=JSON.parse(event.data);}catch(e){setStatus('服务器消息格式错误','bad');return;}
      switch(data.type){
        case 'welcome':
          // 后端登记名是权威名：回显并缓存到本地仅供下次进页展示。
          // 解锁登记只上报设备类型（canyouDeviceType），不再读这个缓存，回写无堆叠风险
          clientID=data.clientId; nameInput.value=data.name; rememberName(data.name); ip.textContent=data.ip;
          myInfo.textContent=data.name+'（'+data.ip+'）'; myInfo.hidden=false;
          limit=data.limit;limitInput.value=limit;
          visibleLimit=data.visibleLimit||200;if(visibleLimitInput)visibleLimitInput.value=visibleLimit;
          unread=data.unread||0;lastReportedRead=data.lastRead||0;
          records=[];notices=[];seen.clear();log.textContent='';exitSelect();markRead();renderDevices(data.devices || []);
          myColor=data.color;chosenColor=data.color;renderSwatches();
          if(myNoEl) myNoEl.textContent=data.no ? '#'+data.no : '未登记';break;
        case 'history':appendMessages(data.messages || [],true);break;
        case 'ready':
          clearTimeout(connectTimer);clearReconnect();reconnectAttempts=0;autoStopped=false;offlineReason='';phase='ready';setStatus('已连接 · 公共聊天室','ok');
          if(!records.length){var empty=document.createElement('div');empty.className='chat-empty';empty.textContent='暂无聊天记录，发送第一条消息吧';log.appendChild(empty);}
          controls();restoreLog();markRead();break;
        case 'message':
          if(data.limit!==limit){limit=data.limit;limitInput.value=limit;}appendMessages([data.message],false);
          // 自己发出的消息强制滚动到底：键盘压缩视口后 nearBottom 用的是旧几何，不强制会看不到刚发的那条
          if(data.message.clientId===clientID && pending.message && pending.message.id===data.requestId){text.value='';autosize();delete pending.message;controls();followLatest=true;restoreLog();setStatus('消息已保存并发送','ok','chat');if(messagesVisible() && !touchInput())text.focus({preventScroll:true});}break;
        case 'presence':
          renderDevices(data.devices || []);
          if(data.action==='joined' || data.action==='left'){
            // 提示格式：时间 · #编号 · 名称 · IP · 动作（时间由 appendNotice 置于最前）
            var parts=[];
            if(data.no) parts.push('#'+data.no);
            parts.push(data.name+(data.clientId===clientID ? '（我）' : ''));
            parts.push(data.ip);
            parts.push(data.action==='joined' ? '已连接' : '已断开');
            appendNotice(parts.join(' · '),data.time);
          }
          break;
        case 'renamed':
          if(data.devices)renderDevices(data.devices);
          if(data.clientId===clientID){nameInput.value=data.name;rememberName(data.name);myInfo.textContent=data.name+'（'+(ip.textContent||'')+'）';delete pending.rename;controls();setStatus('设备名称已保存','ok','settings');}break;
        case 'recolored':
          if(data.devices)renderDevices(data.devices);
          recolorMessages(data.clientId,data.color);
          if(data.clientId===clientID){myColor=data.color;chosenColor=data.color;renderSwatches();delete pending.color;controls();setStatus('头像颜色已更新','ok','settings');}break;
        case 'settings':
          limit=data.limit;limitInput.value=limit;prune(data.oldestId);
          if(pending.retention && pending.retention.id===data.requestId) delete pending.retention;
          controls();setStatus('全局保留上限已更新：'+limit+' 条','ok','settings');break;
        case 'hidden':
          // 本机隐藏仅回执发起设备：本地移除气泡，其他设备视图不受影响
          removeMessages(data.ids||[]);
          if(pending.hide && pending.hide.id===data.requestId){ delete pending.hide; exitSelect(); showToast('已隐藏 '+(data.ids||[]).length+' 条（仅本设备）'); }
          else if(selecting) updateSelectCount();
          break;
        case 'deleted':
          // 删除由后端校验归属并广播：所有设备本地一并移除气泡，仅发起方结束选择态
          removeMessages(data.ids||[]);
          if(data.clientId===clientID && pending.delete && pending.delete.id===data.requestId){
            delete pending.delete; exitSelect(); showToast('已删除 '+(data.ids||[]).length+' 条');
          } else if(selecting) updateSelectCount();
          break;
        case 'visible':
          visibleLimit=data.visibleLimit;if(visibleLimitInput)visibleLimitInput.value=visibleLimit;prune(0);
          if(pending.visible && pending.visible.id===data.requestId) delete pending.visible;
          controls();setStatus('本机可见条数已更新：'+visibleLimit+' 条','ok','settings');break;
        case 'error':
          var failedType=Object.keys(pending).find(function(key){return pending[key].id===data.requestId;});
          var failedColor=failedType==='color';
          Object.keys(pending).forEach(function(key){if(pending[key].id===data.requestId)delete pending[key];});
          if(failedColor){chosenColor=myColor;renderSwatches();}
          controls();if(selecting)updateSelectCount();setStatus(data.error || '操作失败','bad',failedType&&failedType!=='message'?'settings':'chat');break;
        case 'disabled':
          offlineReason='主程序已关闭消息'; dropSocket(); resetPending(); handleDisconnect(); break;
      }
    };
    ws.onerror=function(){if(socket===ws)setStatus('消息连接失败，正在重试…','bad');};
    ws.onclose=function(event){
      if(socket!==ws) return;
      var wasReady=phase==='ready';socket=null;phase='idle';clearTimeout(connectTimer);resetPending();exitSelect();
      if(event.code===1000) return; // pagehide 主动关闭，不触发重连
      if(event.code===4001){ offlineReason='主程序已关闭消息'; }
      if(wasReady)appendNotice('你已断开聊天室连接');
      handleDisconnect();
    };
  }
  manualBtn.addEventListener('click',manualConnect);
  saveColor.addEventListener('click',function(){
    if(phase!=='ready' || pending.color || chosenColor<0 || chosenColor===myColor) return;
    send('color',{color:chosenColor});
  });
  // 离开页面只静默关连接、不写导航状态；重连由加载末尾自动接入完成
  window.addEventListener('pagehide',function(){ clearReconnect(); var old=socket; socket=null; clearTimeout(connectTimer); if(old){ try{old.close(1000,'page leaving');}catch(e){} } });
  renameBtn.addEventListener('click',function(){var name=validName();if(name)send('rename',{name:name});});
  // 输入框随内容自动增高（46–120px），替代手动拖拽调整大小。
  function autosize(){ text.style.height='auto'; text.style.height=Math.min(window.innerHeight<500 ? 64 : 120,Math.max(46,text.scrollHeight))+'px'; }
  text.addEventListener('input',function(){autosize();controls();});
  var composing=false;
  text.addEventListener('compositionstart',function(){composing=true;});
  text.addEventListener('compositionend',function(){composing=false;});
  function sendMessage(){
    if(pending.message) return;
    var body=text.value.trim();
    if(!body || Array.from(body).length>2000){setStatus('消息须为 1–2000 个字符','bad','chat');return;}
    send('message',{text:body});
  }
  el('chatForm').addEventListener('submit',function(e){e.preventDefault();sendMessage();});
    // 移动端轻点发送时，键盘收起引发视口重排，浏览器会吞掉按钮的合成 click（表现为只收键盘不发送）。
    // touchend 兜底：按下与抬起位移小于阈值即视为轻点，直接发送并阻止默认，避免与后续 click 双触发。
    var sendPress=null;
    sendBtn.addEventListener('touchstart',function(e){var t=e.touches[0];if(t)sendPress={x:t.clientX,y:t.clientY};},{passive:true});
    sendBtn.addEventListener('touchend',function(e){
      var t=e.changedTouches[0];
      if(t&&sendPress&&Math.abs(t.clientX-sendPress.x)<12&&Math.abs(t.clientY-sendPress.y)<12){e.preventDefault();sendPress=null;sendMessage();}
    });
  text.addEventListener('keydown',function(e){if(e.key==='Enter' && !touchInput() && !e.shiftKey && !e.isComposing && !composing && e.keyCode!==229){e.preventDefault();sendMessage();}});
  saveLimit.addEventListener('click',function(){
    var value=limitInput.value;
    if(!/^\d+$/.test(value) || Number(value)<1 || Number(value)>10000){setStatus('保留条数须为 1–10000 的整数','bad','settings');return;}
    var next=Number(value);
    if(next<limit && !window.confirm('减少全局主表上限将立即删除所有设备共享的超额旧记录，且无法恢复。确定保留最新 '+next+' 条吗？')){limitInput.value=limit;return;}
    send('retention',{limit:next});
  });
  // 本机可见条数：仅影响本设备的历史显示与未读统计，不涉及主表与他人
  if(visibleSaveLimit)visibleSaveLimit.addEventListener('click',function(){
    if(!visibleLimitInput) return;
    var value=visibleLimitInput.value;
    if(!/^\d+$/.test(value) || Number(value)<1 || Number(value)>10000){setStatus('可见条数须为 1–10000 的整数','bad','settings');return;}
    send('visible',{limit:Number(value)});
  });
  el('chatSelectCancel').addEventListener('click',exitSelect);
  el('chatSelectAll').addEventListener('click',toggleSelectAll);
  el('chatSelectDelete').addEventListener('click',function(){
    var ids=Object.keys(selected).map(Number);
    if(!ids.length || pending.delete) return;
    if(!window.confirm('确定删除选中的 '+ids.length+' 条消息吗？删除后所有设备都将不再看到这些记录。')) return;
    send('delete',{ids:ids});
    updateSelectCount();
  });
  controls();
  // 权威设备名来自门禁 allowed_devices：能打开本页说明已过门禁或未设密码，
  // 先用 /gate/check 拿登记名作为聊天昵称，再自动接入；工作区独立恢复导航状态；
  // check 失败（如网络异常）回退到已存昵称或平台默认名，一律不阻断自动接入
  function boot(){ connect(); }
  // /gate/check 下发的权威名同样回显并缓存（见 welcome 注释），仅供展示
  window.canyouDeviceReady
    .then(function(d){ if(d && d.allowed && d.name){ nameInput.value=d.name; rememberName(d.name); } boot(); })
    .catch(boot);
})();
