
(function(){
  var entry = document.getElementById('chatDownloadsToggle');
  var panel = document.getElementById('downloadsPanel');
  // 下载记录入口与面板均在聊天态下渲染，缺失时脚本静默退出，不影响文件页
  if (!entry || !panel) return;
  var status = document.getElementById('downloadsStatus');
  var badge = document.getElementById('chatDownloadsBadge');
  var activeEl = document.getElementById('downloadsActive');
  var summary = document.getElementById('downloadSummary');
  var list = document.getElementById('downloadList');
  var note = document.getElementById('downloadsNote');
  var filters = document.getElementById('downloadFilters');
  var limitInput = document.getElementById('downloadLimit');
  var saveLimitBtn = document.getElementById('downloadSaveLimit');
  var clearBtn = document.getElementById('downloadClear');
  var detailDialog = document.getElementById('downloadDetailDialog');
  var detailTitle = document.getElementById('downloadDetailTitle');
  var detailList = document.getElementById('downloadDetailList');
  var detailClose = document.getElementById('downloadDetailClose');
  var selectToggle = document.getElementById('downloadSelectToggle');
  var selectBar = document.getElementById('downloadSelectBar');
  var selectCount = document.getElementById('downloadSelectCount');
  var selectCancel = document.getElementById('downloadSelectCancel');
  var selectDelete = document.getElementById('downloadSelectDelete');
  var records = [], filter = 'all', loading = false, timer = null;
  // 多选删除状态：selecting 是否处于选择模式，selected 记录已选 id 集合；进行中的记录不可选
  var selecting = false, selected = {};

  function did() { return window.CANYOU_DID || ''; }

  // 统一的下载记录接口调用：X-Device-ID 头带身份，与 /api/list 一致；后端始终回灌最新状态
  function request(action, payload) {
    var body = Object.assign({ action: action || 'list' }, payload || {});
    return fetch('/api/downloads', {
      method: 'post', cache: 'no-store',
      headers: { 'Content-Type': 'application/json', 'X-Device-ID': did() },
      body: JSON.stringify(body)
    }).then(function (resp) {
      return resp.json().catch(function () { return { ok: false, message: '服务器响应异常' }; });
    });
  }

  function formatBytes(n) {
    n = Number(n) || 0;
    if (n < 1024) return n + ' B';
    var units = ['KB', 'MB', 'GB', 'TB'], value = n / 1024, i = 0;
    while (value >= 1024 && i < units.length - 1) { value /= 1024; i++; }
    return (value >= 100 ? Math.round(value) : value.toFixed(1)) + ' ' + units[i];
  }

  // 时间格式与用户示例对齐："2026-11-27 10:33:41 AM"。日期手写 yyyy-MM-dd，时分秒借 toLocaleTimeString
  // 保留 AM/PM 或 24 小时制的 locale 偏好，避免出现"11/27, 10:33:50 AM"这类带斜杠的旧样式。
  function pad2(n) { return (n < 10 ? '0' : '') + n; }

  function formatDateOnly(d) {
    return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate());
  }

  function formatDateTime(text) {
    var d = new Date(text);
    if (isNaN(d.getTime())) return '—';
    var clock = d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit' });
    return formatDateOnly(d) + ' ' + clock;
  }

  function formatDuration(start, end) {
    var a = new Date(start), b = new Date(end);
    if (isNaN(a.getTime()) || isNaN(b.getTime())) return '';
    var ms = b - a;
    if (ms < 0) ms = 0;
    if (ms < 1000) return ms + ' 毫秒';
    var sec = Math.round(ms / 1000);
    if (sec < 60) return sec + ' 秒';
    var min = Math.floor(sec / 60);
    return min + ' 分 ' + (sec % 60) + ' 秒';
  }

  var KIND_LABEL = { file: '文件下载', zip: '打包下载', preview: '预览打开' };

  function matches(record) {
    if (filter === 'all') return true;
    if (filter === 'file') return record.kind === 'file';
    if (filter === 'zip') return record.kind === 'zip';
    if (filter === 'preview') return record.kind === 'preview';
    return true;
  }

  // 文件名/清单均为服务端返回的不可信文本，一律 textContent 渲染，禁止 innerHTML 拼接
  function buildRow(record) {
    var running = record.status === 'running';
    var aborted = record.status === 'aborted';
    var done = record.status === 'done';
    var li = document.createElement('li');
    li.className = 'download-item kind-' + record.kind + (aborted ? ' aborted' : '') + (running ? ' running' : '');
    li.dataset.id = String(record.id);
    // 选择模式下每行挂复选框；进行中的记录复选框置灰不可选
    if (selecting) {
      li.classList.add('selectable');
      if (!running && selected[record.id]) li.classList.add('selected');
      var check = document.createElement('span'); check.className = 'download-check'; check.setAttribute('aria-hidden', 'true');
      li.appendChild(check);
    }
    var head = document.createElement('div'); head.className = 'download-item-head';
    var kind = document.createElement('span'); kind.className = 'download-kind';
    kind.textContent = KIND_LABEL[record.kind] || record.kind;
    var name = document.createElement('span'); name.className = 'download-name';
    name.textContent = record.name || '—'; name.title = record.name || '';
    head.appendChild(kind); head.appendChild(name);
    if (running) {
      var spin = document.createElement('span'); spin.className = 'download-flag running'; spin.textContent = '下载中';
      head.appendChild(spin);
    } else if (aborted) {
      var flag = document.createElement('span'); flag.className = 'download-flag'; flag.textContent = '中断';
      head.appendChild(flag);
    } else if (done) {
      var ok = document.createElement('span'); ok.className = 'download-flag done'; ok.textContent = '完成';
      head.appendChild(ok);
    }
    var meta = document.createElement('div'); meta.className = 'download-meta';
    var parts = [];
    if (record.kind === 'zip') { parts.push(record.count + ' 个文件'); parts.push(formatBytes(record.total || record.bytes)); }
    else if (record.kind === 'preview') { parts.push(record.count > 1 ? ('访问 ' + record.count + ' 次') : '预览'); parts.push(formatBytes(record.bytes)); }
    else { parts.push(formatBytes(record.total || record.bytes)); }
    var metaText = document.createElement('span'); metaText.className = 'download-meta-text';
    metaText.textContent = parts.join(' · ');
    var timeText = document.createElement('span'); timeText.className = 'download-time';
    var timeStr = formatDateTime(record.started);
    if (!running) {
      var dur = formatDuration(record.started, record.ended);
      if (dur) timeStr += ' ' + dur;
    }
    timeText.textContent = timeStr;
    meta.appendChild(metaText); meta.appendChild(timeText);
    li.appendChild(head); li.appendChild(meta);
    // 打包明细改为点击展开小弹窗，避免多文件记录把列表撑长；选择模式下改由整行点选，不绑定明细弹窗
    if (!selecting && record.kind === 'zip' && record.files && record.files.length) {
      name.classList.add('has-detail');
      name.setAttribute('role', 'button');
      name.setAttribute('tabindex', '0');
      name.title = (record.name || '') + '\n点击查看文件明细';
      name.addEventListener('click', function () { openDetail(record); });
      name.addEventListener('keydown', function (e) {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); openDetail(record); }
      });
    }
    return li;
  }

  function openDetail(record) {
    if (!detailDialog || !detailList) return;
    if (detailTitle) detailTitle.textContent = record.name || '文件明细';
    // detailList 本身即模板里那个 tbody（downloadDetailList），直接往里追加 <tr>，
    // 切勿再 createElement('tbody') 套一层，否则 tbody 嵌套会让表格渲染错乱。
    detailList.textContent = '';
    (record.files || []).forEach(function (file) {
      var tr = document.createElement('tr');
      var tdName = document.createElement('td'); tdName.className = 'detail-name';
      tdName.textContent = file.name || '—'; tdName.title = file.name || '';
      var tdTime = document.createElement('td'); tdTime.className = 'detail-time';
      tdTime.textContent = file.modified ? formatDateTime(file.modified) : '—';
      var tdSize = document.createElement('td'); tdSize.className = 'detail-size';
      tdSize.textContent = formatBytes(file.size || 0);
      tr.appendChild(tdName); tr.appendChild(tdTime); tr.appendChild(tdSize);
      detailList.appendChild(tr);
    });
    if (typeof detailDialog.showModal === 'function') {
      detailDialog.showModal();
      document.body && document.body.classList.add('modal-open');
    } else {
      detailDialog.setAttribute('open', '');
    }
  }

  function closeDetail() {
    if (!detailDialog) return;
    if (typeof detailDialog.close === 'function' && detailDialog.open) detailDialog.close();
    else detailDialog.removeAttribute('open');
    document.body && document.body.classList.remove('modal-open');
  }

  if (detailDialog) {
    detailDialog.addEventListener('close', function () {
      document.body && document.body.classList.remove('modal-open');
    });
    detailDialog.addEventListener('click', function (e) {
      // 点击遮罩区域关闭（dialog 本体接收到的点击都在框外）
      if (e.target === detailDialog) closeDetail();
    });
  }
  if (detailClose) detailClose.addEventListener('click', closeDetail);

  function renderList() {
    list.textContent = '';
    var items = records.filter(matches);
    if (!items.length) {
      note.hidden = false;
      note.textContent = records.length ? '该分类下暂无记录' : '尚无下载记录';
      return;
    }
    note.hidden = true;
    var frag = document.createDocumentFragment();
    items.forEach(function (record) { frag.appendChild(buildRow(record)); });
    list.appendChild(frag);
  }

  function updateBadge(active) {
    active = Number(active) || 0;
    if (badge) {
      badge.textContent = String(active);
      badge.hidden = active <= 0;
    }
    entry.setAttribute('title', active > 0 ? ('下载记录 · ' + active + ' 项传输中') : '下载记录');
  }

  function apply(data) {
    records = data.records || [];
    var active = Number(data.active) || 0;
    updateBadge(active);
    if (activeEl) activeEl.textContent = String(active);
    if (summary) summary.textContent = '当前 ' + active + ' 项传输中 · 共 ' + records.length + ' 条记录';
    if (typeof data.retention === 'number' && limitInput && document.activeElement !== limitInput) limitInput.value = String(data.retention);
    if (selecting) {
      // 轮询刷新后剔除已消失或转为不可选（进行中）的旧勾选，避免误删不存在的 id
      var selectable = {};
      records.forEach(function (r) { if (r.status !== 'running') selectable[r.id] = true; });
      Object.keys(selected).forEach(function (id) { if (!selectable[id]) delete selected[id]; });
    }
    renderList();
    if (selecting) updateSelectCount();
  }

  function refresh(showError) {
    if (loading) return;
    loading = true;
    request('list').then(function (data) {
      loading = false;
      if (!data || !data.ok) { if (showError && status) { status.textContent = (data && data.message) || '加载下载记录失败'; status.className = 'chat-status bad'; } return; }
      if (status) { status.textContent = active(data) > 0 ? ('正在下载 ' + active(data) + ' 项…') : '下载记录已同步'; status.className = 'chat-status ok'; }
      apply(data);
    }).catch(function () {
      loading = false;
      if (showError && status) { status.textContent = '无法连接服务器，下载记录暂不可用'; status.className = 'chat-status bad'; }
    });
  }
  function active(data) { return Number(data && data.active) || 0; }

  // 面板可见时高频轮询以逼近“下载中数量”，隐藏时低频，切到下载视图立刻刷新
  function schedule() {
    var open = window.canyouLayout && window.canyouLayout.currentView && window.canyouLayout.currentView() === 'downloads';
    var visible = document.visibilityState !== 'hidden';
    var interval = open && visible ? 2500 : (visible ? 10000 : 0);
    if (timer) { clearInterval(timer); timer = null; }
    if (interval) timer = setInterval(function () { refresh(false); }, interval);
  }
  document.addEventListener('canyou:layout', schedule);
  document.addEventListener('visibilitychange', schedule);
  window.addEventListener('focus', function () { refresh(false); });

  if (filters) {
    filters.addEventListener('click', function (e) {
      var btn = e.target.closest && e.target.closest('.download-filter');
      if (!btn || btn.classList.contains('download-select-toggle')) return;
      filter = btn.getAttribute('data-filter') || 'all';
      Array.prototype.forEach.call(filters.querySelectorAll('.download-filter'), function (b) {
        if (b.classList.contains('download-select-toggle')) return;
        b.classList.toggle('active', b === btn);
      });
      renderList();
    });
  }
  // 多选删除：进入/退出选择模式，整行点选切换，进行中的记录不可选
  function updateSelectCount() {
    var n = Object.keys(selected).length;
    if (selectCount) selectCount.textContent = '已选 ' + n + ' 条';
    if (selectDelete) selectDelete.disabled = n === 0;
  }
  function enterSelect() {
    if (selecting) return;
    selecting = true; selected = {};
    if (selectToggle) { selectToggle.classList.add('active'); selectToggle.setAttribute('aria-pressed', 'true'); selectToggle.textContent = '完成'; }
    if (selectBar) selectBar.hidden = false;
    renderList();
    updateSelectCount();
  }
  function exitSelect() {
    if (!selecting) return;
    selecting = false; selected = {};
    if (selectToggle) { selectToggle.classList.remove('active'); selectToggle.setAttribute('aria-pressed', 'false'); selectToggle.textContent = '选择'; }
    if (selectBar) selectBar.hidden = true;
    renderList();
  }
  function toggleRow(li) {
    var id = Number(li.dataset.id); if (!id) return;
    if (selected[id]) { delete selected[id]; li.classList.remove('selected'); }
    else { selected[id] = true; li.classList.add('selected'); }
    updateSelectCount();
  }
  // 选择模式下整行点击即勾选/取消；进行中的行不做切换
  if (list) {
    list.addEventListener('click', function (e) {
      if (!selecting) return;
      var li = e.target.closest && e.target.closest('.download-item');
      if (!li || li.classList.contains('running')) return;
      toggleRow(li);
    });
  }
  if (selectToggle) {
    selectToggle.addEventListener('click', function () { if (selecting) exitSelect(); else enterSelect(); });
  }
  if (selectCancel) selectCancel.addEventListener('click', exitSelect);
  if (selectDelete) {
    selectDelete.addEventListener('click', function () {
      var ids = Object.keys(selected).map(Number);
      if (!ids.length) return;
      selectDelete.disabled = true;
      request('delete', { ids: ids }).then(function (data) {
        if (!data || !data.ok) {
          if (status) { status.textContent = (data && data.message) || '删除失败'; status.className = 'chat-status bad'; }
          updateSelectCount();
          return;
        }
        selected = {};
        if (status) { status.textContent = '已删除 ' + ids.length + ' 条记录'; status.className = 'chat-status ok'; }
        apply(data);
      }).catch(function () {
        if (status) { status.textContent = '删除失败，请重试'; status.className = 'chat-status bad'; }
        updateSelectCount();
      });
    });
  }
  if (saveLimitBtn) {
    saveLimitBtn.addEventListener('click', function () {
      var limit = parseInt(limitInput.value, 10);
      if (isNaN(limit) || limit < 0 || limit > 100000) { if (status) { status.textContent = '保留条数须为 0–100000 的整数（0 为不自动删除）'; status.className = 'chat-status bad'; } return; }
      saveLimitBtn.disabled = true;
      request('retention', { limit: limit }).then(function (data) {
        saveLimitBtn.disabled = false;
        if (!data || !data.ok) { if (status) { status.textContent = (data && data.message) || '保存失败'; status.className = 'chat-status bad'; } return; }
        if (status) { status.textContent = limit > 0 ? ('已设置为保留最近 ' + limit + ' 条') : '已设置为不自动删除'; status.className = 'chat-status ok'; }
        apply(data);
      }).catch(function () { saveLimitBtn.disabled = false; if (status) { status.textContent = '保存失败，请重试'; status.className = 'chat-status bad'; } });
    });
  }
  if (clearBtn) {
    clearBtn.addEventListener('click', function () {
      clearBtn.disabled = true;
      request('clear').then(function (data) {
        clearBtn.disabled = false;
        if (!data || !data.ok) { if (status) { status.textContent = (data && data.message) || '清空失败'; status.className = 'chat-status bad'; } return; }
        if (status) { status.textContent = '已清空本机下载记录'; status.className = 'chat-status ok'; }
        apply(data);
      }).catch(function () { clearBtn.disabled = false; if (status) { status.textContent = '清空失败，请重试'; status.className = 'chat-status bad'; } });
    });
  }

  // 首次进入才拉取；页面存续期间由轮询维持
  refresh(false);
  if (!did()) { if (status) { status.textContent = '未能识别本设备标识，下载记录暂不可用'; status.className = 'chat-status bad'; } }
  schedule();
})();
