'use strict';
/* 应用主控：多文档标签、界面联动、模式切换（编辑/阅读/双栏/全屏）、自动保存、快捷键、宿主回调。 */
(function (G) {
  const U = G.util, S = U.style;
  const App = {
    docs: [], activeId: null, activeChapter: 0,
    splitOn: false, fullPreview: false,
    // 源代码模式是否打开：单一状态来源（委托 G.Source），不再单独维护一份布尔值
    get sourceOn() { return !!(G.Source && G.Source.isOpen && G.Source.isOpen()); },
    leftCollapsed: false, rightCollapsed: false,
    settings: {}, appInfo: { version: '1.0.2' }, lastMenu: '',
    pvReady: false, pvScrollGuard: null, _scrollRaf: 0, _pvTimer: null
  };
  const $ = G.$;

  function active() { return App.docs.find(d => d.id === App.activeId) || null; }
  App.active = active;

  // ============================================================
  // 文档注册 / 激活 / 关闭
  // ============================================================
  App.openDocBundle = function (bundle) {
    // 源代码模式有未应用的修改时：先让用户选择继续编辑 / 放弃 / 应用，再继续打开
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(() => App.openDocBundle(bundle), () => {
      // 用户选择继续编辑：宿主侧刚为该文件注册的会话不再需要（已存在的标签绝不能清理）
      try {
        const nid = bundle && bundle.meta && bundle.meta.docId;
        if (nid && !App.docs.some(d => d.id === nid)) G.Bridge.closedDoc(nid);
      } catch (e) { }
    })) return null;
    const model = bundle.doc;
    const doc = G.Model.createDocFromModel(model, {
      assets: bundle.assets || {},
      editorCss: bundle.editorCss || '',
      meta: bundle.meta || {},
      state: Object.assign({ paperWidth: App.settings.defaultWidth || 390, scrollY: 0, selectionId: null, mode: 'edit' }, bundle.state || {})
    });
    doc.dirty = !!doc.meta.dirty;
    doc.rev = 0;
    doc.saveStatus = doc.meta.filePath ? 'saved' : 'new';
    doc.meta.sourceType = doc.meta.sourceType || 'blank';
    const existing = App.docs.findIndex(d => d.id === doc.id);
    if (existing >= 0) {
      const ex = App.docs[existing];
      // 同一文档已在标签中打开：绝不静默替换（尤其原标签有未保存修改时），切换到已有标签
      activate(ex.id, false);
      U.toast('该文章已在标签页中打开，已切换到原标签', false, 2600);
      return ex;
    }
    App.docs.push(doc);
    activate(doc.id, true);
    if (bundle.report && doc.meta.showReport) setTimeout(() => G.App.showImportReport(bundle.report, doc), 120);
    if (doc.meta.showReport && !doc.meta.isRecovery && G.Versions && G.Versions.onImported && (doc.meta.sourceType === 'html' || doc.meta.sourceType === 'legacy' || doc.meta.sourceType === 'zip' || doc.meta.sourceType === 'paste'))
      setTimeout(() => { try { G.Versions.onImported(doc); } catch (e) { } }, 500);
    return doc;
  };

  App.registerBlankDoc = function (doc) {
    App.docs.push(doc);
    doc.assets = {}; doc.editorCss = ''; doc.meta = { docId: doc.id, sourceType: 'blank', filePath: null };
    doc.state.paperWidth = App.settings.defaultWidth || 390;
    doc.rev = 0;
    doc.saveStatus = 'new'; doc.dirty = true;
    G.Bridge.call('registerDoc', [doc.id, doc.title]);
    activate(doc.id, true);
    G.Model.changed(doc, 'structure');
    return doc;
  };

  App.newBlankDoc = function () {
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(App.newBlankDoc)) return null;
    const doc = G.Model.createBlank();
    return App.registerBlankDoc(doc);
  };

  function activate(id, fresh) {
    const doc = App.docs.find(d => d.id === id);
    if (!doc) return false;
    const prev = active();
    if (prev && prev.id !== id) {
      // 源代码模式有未应用修改时：先让用户选择继续编辑 / 放弃 / 应用，再继续切换
      if (App.sourceOn && !G.Source.promptApplyBeforeLeave(() => activate(id, fresh))) { updateTabs(); return false; }
      saveUiState(prev);
    }
    App.activeId = id;
    // 任何方式激活文档（欢迎页新建 / 菜单新建 / Ctrl+N / 粘贴导入 / 打开文件）都要收起欢迎页
    App.hideWelcome();
    App.fullPreview = false; document.body.classList.remove('fullpreview');
    if (prev && prev.id !== id) document.body.classList.toggle('read', doc.state.mode === 'read');
    else document.body.classList.toggle('read', doc.state.mode === 'read');
    if (doc.state.mode !== 'edit' && doc.state.mode !== 'read') doc.state.mode = 'edit';
    const paper = $('paper');
    if (paper) paper.style.setProperty('--paper', (doc.state.paperWidth || 390) + 'px');
    document.documentElement.style.setProperty('--paper', (doc.state.paperWidth || 390) + 'px');
    const sel = $('width');
    if (sel) sel.value = ['320', '375', '390', '414', '430', '680'].indexOf(String(doc.state.paperWidth)) >= 0 ? String(doc.state.paperWidth) : 'custom';
    if ($('widthS')) $('widthS').textContent = doc.state.paperWidth || 390;
    G.Render.renderAll(doc);
    requestAnimationFrame(() => { if (App.activeId === id) { G.scrollTo(fresh ? 0 : (doc.state.scrollY || 0)); scheduleScroll(); G.Chapters.markOutline(); } });
    G.Chrome.updateAll();
    pushPreviewFull();
    App.historyButtons();
    // 打开即为未保存状态的文档（导入/恢复）也安排一次自动保存草稿
    if (doc.dirty) scheduleAutosave(doc);
    return true;
  }
  App.activateDoc = activate;

  function saveUiState(doc) {
    if (!doc.docs) { }
    doc.state.scrollY = G.scrollY();
    doc.state.selectionId = doc.selected;
  }
  App.saveUiState = saveUiState;

  App.closeDoc = async function (id, opts) {
    const doc = App.docs.find(d => d.id === id);
    if (!doc) return true;
    // 源代码模式有未应用修改时：先让用户选择继续编辑 / 放弃 / 应用，再继续关闭
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(() => App.closeDoc(id, opts))) return false;
    if (opts && opts.force) { App.docs = App.docs.filter(d => d.id !== id); if (doc._autosaveTimer) { clearTimeout(doc._autosaveTimer); doc._autosaveTimer = null; } G.Bridge.closedDoc(id); App.activeId = null; if (App.docs.length) activate(App.docs[App.docs.length - 1].id, true); return true; }
    if (doc.imageJobs && doc.imageJobs.size) { U.toast('正在处理图片，请稍后关闭'); return false; }
    if (doc._writes && doc._writes.length) { U.toast('正在写入，请完成后再关闭'); return false; }
    if (App.activeId !== id) { activate(id); if (App.activeId !== id) return false; }
    if (doc.state.mode === 'read') App.setMode('edit');
    if (doc.exportTimer) { clearTimeout(doc.exportTimer); doc.exportTimer.cancel && doc.exportTimer.cancel(); }
    const ok = await confirmDiscardIfDirty(doc, '关闭');
    if (!ok || doc.dirty || (doc._writes && doc._writes.length)) return false;
    if (doc._autosaveTimer) { clearTimeout(doc._autosaveTimer); doc._autosaveTimer = null; }
    await G.Versions && G.Versions.autoSnapshotBeforeClose && G.Versions.autoSnapshotBeforeClose(doc);
    App.docs = App.docs.filter(d => d.id !== id);
    G.Bridge.closedDoc(id);
    App.activeId = null;
    if (App.docs.length) activate(App.docs[App.docs.length - 1].id, true);
    else { G.Render.drawPaper({ chapters: [], editorCss: '' }); $('inspector').innerHTML = ''; $('panelTitle').textContent = '文稿设置'; App.showWelcome(); G.Chrome.updateAll(); }
    return true;
  };

  async function confirmDiscardIfDirty(doc, verb) {
    if (!doc.dirty) return true;
    const choice = await new Promise(res => {
      let done = false;
      U.modal({
        title: '文章尚未保存',
        html: '<p>《' + G.esc(shortTitleOf(doc)) + '》有未保存到工程文件的修改。</p>' + (doc.meta.filePath ? '<p class="tip">工程文件：' + G.esc(doc.meta.filePath) + '</p>' : '<p class="tip">这篇文章还没有保存为工程文件。</p>'),
        buttons: [
          { label: '取消', cls: 'outline', onClick: () => { done = true; res('cancel'); } },
          { label: '不保存', cls: 'outline', onClick: () => { done = true; res('discard'); } },
          { label: '保存', cls: 'primary', onClick: () => { done = true; res('save'); } }
        ],
        onClose: () => { if (!done) res('cancel'); }
      });
    });
    if (choice === 'cancel') return false;
    if (choice === 'discard') {
      // 有写入在途时先等它结束，避免刚丢弃内容又被迟到的保存/草稿写回或误报状态
      if (doc._writes && doc._writes.length) {
        await Promise.all(doc._writes.map(job => job.promise));
        if (doc._writes && doc._writes.length) return false;
      }
      doc.dirty = false;
      return true;
    }
    const saved = await App.saveDoc(doc, false);
    return saved;
  }
  App.confirmDiscardIfDirty = confirmDiscardIfDirty;

  // ============================================================
  // 保存（每篇文档单一写队列：手动保存与自动草稿串行执行）
  // ============================================================
  // 同一篇文档的“保存工程”和“自动写入草稿”共用一条队列：同一时刻只允许一个写入请求在途，
  // 草稿不会越过正在进行的保存，保存也不会与草稿并发写盘。每个请求带唯一 id，宿主回执原样带回，
  // 过期、重复或不属于当前请求的回执一律忽略。
  let writeSeq = 0;
  function truthy(v) { return v === true || v === 'true'; }
  function draftStateJson(doc) {
    return JSON.stringify({ scrollY: App.activeId === doc.id ? G.scrollY() : (doc.state.scrollY || 0), paperWidth: doc.state.paperWidth || 390, selected: doc.selected, mode: doc.state.mode });
  }
  function enqueueWrite(doc, draft, saveAs) {
    if (!doc || !App.docs.includes(doc)) return Promise.resolve(false);
    const queue = doc._writes || (doc._writes = []);
    const last = queue[queue.length - 1];
    // 同一版本的同类型写入已在排队：复用同一个 Promise，避免重复写盘
    if (last && last.draft === draft && !saveAs && !last.saveAs && (queue.length > 1 || last.rev === (doc.rev || 0))) return last.promise;
    const job = { draft, saveAs, id: 'w' + (++writeSeq), rev: doc.rev || 0 };
    job.promise = new Promise(resolve => { job.resolve = resolve; });
    queue.push(job);
    if (queue.length === 1) startWrite(doc);
    return job.promise;
  }
  function startWrite(doc) {
    const job = doc._writes[0];
    if (!job) return;
    if (!App.docs.includes(doc) || (job.draft && !doc.dirty)) { finishWrite(doc, job, job.draft ? !doc.dirty : false); return; }
    job.rev = doc.rev || 0;
    try {
      let accepted;
      if (job.draft) {
        if (doc._autosaveTimer) { clearTimeout(doc._autosaveTimer); doc._autosaveTimer = null; }
        doc.autoStatus = 'saving';
        accepted = G.Bridge.autosave(doc.id, G.Model.serialize(doc), draftStateJson(doc), job.id);
      } else {
        doc.saveStatus = 'saving';
        job.snapshot = G.Model.serialize(doc);   // 本次实际写入的内容快照（用于历史版本）
        accepted = G.Bridge.saveDoc(doc.id, !!job.saveAs, job.id);
      }
      if (!truthy(accepted) && doc._writes[0] === job) throw new Error('保存服务未响应，请重试');
      if (doc === active()) updateStatus();
    } catch (error) {
      receiveWrite(doc.id, job.draft, false, '', (error && error.message) || String(error), job.id);
    }
  }
  function finishWrite(doc, job, ok) {
    const q = doc._writes || [];
    if (q[0] === job) q.shift(); else { const i = q.indexOf(job); if (i >= 0) q.splice(i, 1); }
    try { job.resolve(ok); } catch (e) { }
    if (q.length) Promise.resolve().then(() => startWrite(doc));
  }
  function receiveWrite(docId, draft, ok, value, error, id) {
    const doc = App.docs.find(d => d.id === docId);
    const job = doc && doc._writes && doc._writes[0];
    if (!doc || !job || job.id !== id || job.draft !== draft) return;   // 过期 / 重复 / 不匹配的回执
    const current = job.rev === (doc.rev || 0);
    try {
      if (draft) {
        if (ok) {
          doc.autoSavedAt = value; doc.autoError = ''; doc._draftErrShown = false;
          // 草稿对应的是写入时刻的内容；如果之后又有新输入，回到“等待下一次自动保存”状态
          doc.autoStatus = current ? 'saved' : 'pending';
        } else {
          doc.autoStatus = 'error';
          doc.autoError = error || '未知错误';
          if (!doc._draftErrShown) { doc._draftErrShown = true; U.toast('草稿自动保存失败：' + doc.autoError + '（点击底部状态栏可重试）', true, 5200); }
        }
      } else {
        if (ok && value) { doc.meta.filePath = value; doc.meta.fileName = String(value).split(/[\\/]/).pop(); }
        if (!ok) doc.saveStatus = 'dirty';
        else doc.saveStatus = doc.meta.filePath ? 'saved' : 'new';
        if (ok && current) {
          // 只有“保存的内容版本”仍是当前版本时才能清除未保存标记；
          // 保存期间继续输入的文字保持 dirty，并等待排队中的下一次保存（或稍后自动写入草稿 / 再次 Ctrl+S）
          doc.dirty = false; doc.autoStatus = ''; doc.autoError = '';
          doc.savedTime = U.nowStr();
          if (doc._autosaveTimer) { clearTimeout(doc._autosaveTimer); doc._autosaveTimer = null; }
          U.toast('已保存工程：' + String(value || '').split(/[\\/]/).pop(), false, 2600);
        } else if (ok) {
          doc.dirty = true; doc.autoStatus = 'pending';
          scheduleAutosave(doc);
          U.toast('已保存（不含保存期间的新修改）；当前还有更新的内容尚未保存，可稍候自动写入草稿，或再按一次 Ctrl+S', true, 4200);
        } else if (error) U.toast('保存失败：' + error, true, 5000);
        // 历史版本记录“实际写入的内容快照”：即使保存期间又继续输入，也不会把未写入的修改记进版本
        if (ok && G.Versions) { try { G.Versions.onSaved(doc, job.snapshot); } catch (e) { } }
      }
      if (doc === active()) G.Chrome.updateAll(); else updateTabs();
    } finally {
      finishWrite(doc, job, ok && current);
      if (ok && doc.dirty && !(doc._writes && doc._writes.length)) scheduleAutosave(doc);
    }
  }
  App.saveDoc = (doc, saveAs) => enqueueWrite(doc, false, saveAs);
  App.saveActive = function (saveAs) {
    const doc = active();
    if (!doc) return;
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(() => App.saveActive(saveAs))) return;
    return App.saveDoc(doc, saveAs);
  };
  App.onSaveResult = (docId, ok, path, error, id) => receiveWrite(docId, false, ok === true || ok === 'true', path || '', error || '', id);
  App.onAutosaveResult = (docId, ok, timeText, error, id) => receiveWrite(docId, true, ok === true || ok === 'true', timeText || '', error || '', id);

  // ============================================================
  // 自动保存
  // ============================================================
  function scheduleAutosave(doc) {
    if (!doc || !doc.loaded) return;
    if (doc._autosaveTimer) clearTimeout(doc._autosaveTimer);
    const delay = Math.max(300, App.settings.autosaveDelay || 1000);
    doc._autosaveTimer = setTimeout(() => { doc._autosaveTimer = null; runAutosave(doc); }, delay);
  }
  /** 把草稿写入排入写队列（不阻塞调用方）；返回的 Promise 在草稿实际写完（或失败）后 resolve */
  function runAutosave(doc) {
    if (!doc || !App.docs.includes(doc)) return Promise.resolve(false);
    return enqueueWrite(doc, true, false);
  }
  App.runAutosave = runAutosave;
  /** 立即写入一次草稿并等待宿主完成（退出“保留草稿并退出”时使用） */
  function flushDraft(doc) { return enqueueWrite(doc, true, false); }
  App.flushDraft = flushDraft;

  // ============================================================
  // 变更通知
  // ============================================================
  App.onDocChanged = function (doc, kind) {
    doc.dirty = true;
    doc.rev = (doc.rev || 0) + 1;   // 内容版本号：保存回调据此判断保存期间是否又有新修改
    // 只有已成功保存的草稿状态会回到“等待下一次自动保存”；失败状态保持可见，直到重试成功或再次保存成功
    if (doc.autoStatus === 'saved') doc.autoStatus = 'pending';
    if (App.activeId === doc.id) {
      if (!App._statsTimer) App._statsTimer = U.debounce(() => { if (App.active()) G.Chrome.updateStats(); }, 120);
      App._statsTimer();
      updateStatus();
      scheduleAutosave(doc);
      if (kind !== 'meta' && G.Panels) {
        if (kind === 'structure') { G.Panels.drawOutline(); G.Panels.drawGallery(); }
        if (kind === 'assets') { G.Panels.drawGallery(); }
      }
      if (kind === 'meta') G.Chrome.updateTitle();
      schedulePreview(kind);
      if (G.Bridge.available) G.Bridge.docDirty(doc.id, kind);
    } else {
      scheduleAutosave(doc);
    }
    updateTabs();
  };

  // ============================================================
  // 标题 / 标签 / 状态栏
  // ============================================================
  function shortTitleOf(doc) {
    const t = (doc.title || '').trim() || '未命名文章';
    return t.split(/\s*——\s*/)[0].trim() || t;
  }
  App.shortTitleOf = shortTitleOf;

  const Chrome = {
    updateAll() { this.updateTitle(); updateTabs(); this.updateStats(); updateStatus(); App.historyButtons(); updateModeButtons(); },
    updateTitle() {
      const doc = active();
      const t = doc ? shortTitleOf(doc) : '起源图文编辑器';
      document.title = t + ' · 起源图文编辑器';
      const el = $('shortTitle');
      if (el) el.textContent = doc ? t : '起源图文编辑器';
      G.Bridge.titleChanged(doc ? (doc.title || '未命名文章') : '', doc ? doc.id : '');
    },
    updateStats() {
      const doc = active();
      if (!doc) return;
      const words = G.Render.wordCount(doc);
      const imgs = doc.photos.length;
      if ($('words')) $('words').textContent = words.toLocaleString('zh-CN');
      if ($('num')) $('num').textContent = imgs;
      if ($('picCount')) $('picCount').textContent = imgs;
      if ($('readTime')) $('readTime').textContent = Math.max(1, Math.round(words / 350));
      if ($('widthS')) $('widthS').textContent = doc.state.paperWidth || 390;
      const fb = $('fbW'); if (fb) fb.textContent = (doc.state.paperWidth || 390) + ' px';
    }
  };
  G.Chrome = Chrome;

  function updateStatus() {
    const doc = active();
    const st = $('status'), txt = $('saveText'), info = $('autosaveInfo');
    if (!doc) { if (txt) txt.textContent = '就绪'; if (info) info.textContent = ''; return; }
    let text = '', warn = false, auto = '';
    const moreQueued = (doc._writes && doc._writes.length > 1);
    if (doc.saveStatus === 'saving') { text = moreQueued ? '正在保存…（还有新的修改等待保存）' : '正在保存…'; }
    else if (!doc.dirty && doc.meta.filePath) { text = '已保存到工程 · ' + (doc.savedTime || U.nowStr()); auto = '工程已保存'; }
    else if (doc.autoStatus === 'error') { text = '草稿自动保存失败，点击此处重试'; warn = true; auto = '草稿保存失败：' + (doc.autoError || ''); }
    else if (doc.autoStatus === 'saving') { text = '正在自动保存草稿…'; auto = '自动保存中…'; }
    else if (doc.autoStatus === 'saved') { text = '草稿已自动保存 · ' + (doc.autoSavedAt || U.nowStr()); warn = false; auto = '草稿已自动保存 ' + (doc.autoSavedAt || ''); }
    else if (doc.saveStatus === 'new' && doc.dirty) { text = '新文章 · 尚未保存工程'; auto = ''; }
    else if (doc.dirty) { text = '有未保存的修改'; auto = ''; }
    else { text = '就绪'; }
    if (txt) txt.textContent = text;
    if (st) { st.classList.toggle('warn', warn); st.classList.toggle('clickable', doc.autoStatus === 'error'); st.title = text + (doc.autoStatus === 'error' ? '（点击重试保存草稿）' : ''); }
    if (info) info.textContent = auto;
  }
  App.updateStatus = updateStatus;

  function updateTabs() {
    const box = $('tabs');
    if (!box) return;
    box.innerHTML = App.docs.map(d => {
      const on = d.id === App.activeId;
      return '<div class="tab' + (on ? ' active' : '') + '" data-doc="' + G.esc(d.id) + '" title="' + G.esc(d.title || '') + '">' +
        '<span class="tab-title">' + G.esc(shortTitleOf(d)) + '</span>' + (d.dirty ? '<i class="tab-dot" title="有未保存的修改"></i>' : '') +
        '<button class="tab-x" data-tabclose="' + G.esc(d.id) + '" title="关闭 (Ctrl+W)">' + G.icon('x', 12) + '</button></div>';
    }).join('');
    G.Bridge.tabState(JSON.stringify({ activeId: App.activeId, tabs: App.docs.map(d => ({ id: d.id, title: d.title, dirty: d.dirty })) }));
  }
  function updateModeButtons() {
    const doc = active();
    const read = doc && doc.state.mode === 'read';
    const pv = $('btnPreview'); if (pv) pv.classList.toggle('active', !!(read || App.fullPreview));
    const sp = $('btnSplit'); if (sp) sp.classList.toggle('active', !!App.splitOn);
    const fp = $('btnFullPreview'); if (fp) fp.classList.toggle('active', !!App.fullPreview);
    const src = $('btnSource'); if (src) src.classList.toggle('active', !!(G.Source && G.Source.isOpen ? G.Source.isOpen() : App.sourceOn));
    document.body.classList.toggle('split-on', !!App.splitOn);
    document.body.classList.toggle('fullpreview', !!App.fullPreview);
    const sp2 = $('splitPane'); if (sp2) sp2.hidden = !App.splitOn;
    const fpBar = $('fullBar'); if (fpBar) fpBar.hidden = !App.fullPreview;
  }

  App.refreshModeButtons = updateModeButtons;
  App.historyButtons = function () {
    const doc = active();
    const u = $('undoBtn'), r = $('redoBtn');
    if (u) u.disabled = !doc || !doc.before.length;
    if (r) r.disabled = !doc || !doc.after.length;
  };

  // ============================================================
  // 滚动 / 章节定位
  // ============================================================
  App.jumpToChapter = function (i) {
    const doc = active();
    if (!doc) return;
    const ch = doc.chapters[i];
    if (!ch) return;
    if (doc.collapsed[ch.id]) { delete doc.collapsed[ch.id]; G.Render.renderAll(doc); }
    App.activeChapter = i;
    G.Chapters.markOutline();
    const scroller = $('scroller');
    const els = Array.from(document.querySelectorAll('#paper > main > [data-chap]')).filter(el => +el.dataset.chap === i);
    const first = els[0];
    if (first) scroller.scrollTop += first.getBoundingClientRect().top - scroller.getBoundingClientRect().top - 24;
    if (doc.state.mode !== 'read') G.Edit.choose(doc, null);
  };
  function scheduleScroll() {
    if (App._scrollRaf) return;
    App._scrollRaf = requestAnimationFrame(() => {
      App._scrollRaf = 0;
      const doc = active();
      const scroller = $('scroller');
      if (!doc || !scroller || App.sourceOn) return;
      const els = Array.from(scroller.querySelectorAll('#paper > main > [data-chap]'));
      if (!els.length) return;
      const edge = scroller.getBoundingClientRect().top + Math.min(115, scroller.clientHeight * 0.25);
      let i = +els[0].dataset.chap;
      for (const c of els) { if (c.getBoundingClientRect().top <= edge) i = +c.dataset.chap; }
      if (scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 2) i = doc.chapters.length - 1;
      if (i !== App.activeChapter) { App.activeChapter = i; G.Chapters.markOutline(); }
      if (App.splitOn && App.pvReady) {
        const max = Math.max(1, scroller.scrollHeight - scroller.clientHeight);
        postPreview({ type: 'scrollTo', ratio: scroller.scrollTop / max, from: 'main' });
      }
    });
  }
  App.scheduleScroll = scheduleScroll;
  G.scheduleScroll = scheduleScroll;
  G.scrollY = function () { const s = $('scroller'); return s ? s.scrollTop : 0; };
  G.scrollTo = function (y) { const s = $('scroller'); if (s) s.scrollTop = Math.max(0, y || 0); };
  /** 把正文中指定节点滚动到可见区域（居中）。 */
  G.reveal = function (id, center) {
    const scroller = $('scroller');
    if (!scroller || !id) return;
    const key = String(id).replace(/["\\]/g, '\\$&');
    const el = scroller.querySelector('#paper [data-key="' + key + '"]');
    if (!el) return;
    const er = el.getBoundingClientRect(), sr = scroller.getBoundingClientRect();
    if (er.top >= sr.top + 60 && er.bottom <= sr.bottom - 40 && !center) return;
    const target = scroller.scrollTop + (er.top - sr.top) - Math.max(60, (scroller.clientHeight - er.height) / 2);
    scroller.scrollTop = Math.max(0, target);
  };

  function stayHere(fn) {
    const scroller = $('scroller');
    const top = scroller.getBoundingClientRect().top, edge = top + 70;
    const anchor = Array.from($('paper').querySelectorAll('[data-key]')).find(el => el.getBoundingClientRect().bottom > edge);
    const key = anchor ? anchor.dataset.key : null;
    const offset = anchor ? anchor.getBoundingClientRect().top : 0;
    const home = scroller.scrollTop < 3;
    fn();
    if (home) { scroller.scrollTop = 0; return; }
    if (key && G.Edit.leaf(key)) scroller.scrollTop += G.Edit.leaf(key).getBoundingClientRect().top - offset;
  }

  // ============================================================
  // 模式：编辑 / 阅读 / 双栏 / 全屏 / 宽度
  // ============================================================
  App.setMode = function (mode) {
    const doc = active();
    if (!doc) return;
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(() => App.setMode(mode))) return;
    if (App.fullPreview && mode !== 'full') { App.fullPreview = false; }
    const target = mode === 'full' ? 'read' : mode;
    stayHere(() => {
      doc.state.mode = target;
      document.body.classList.toggle('read', target === 'read');
      G.Render.drawPaper(doc, target === 'read' ? 'read' : 'edit');
      G.Edit.markSelection();
    });
    if (target !== 'read') G.Inspector.render();
    updateModeButtons(); updateStatus();
    if (target === 'read' && App.splitOn) { App.splitOn = false; updateModeButtons(); }
    if (G.Find) G.Find.onModeChange();
  };
  App.toggleSplit = function () {
    const doc = active();
    if (!doc) return;
    if (doc.state.mode === 'read') App.setMode('edit');
    App.splitOn = !App.splitOn;
    updateModeButtons();
    if (App.splitOn) {
      const frame = $('previewFrame');
      if (frame) { App.pvReady = false; try { frame.src = 'genesis://app/preview.html'; } catch (e) { } }
    }
  };
  App.toggleFullPreview = function () {
    const doc = active();
    if (!doc) return;
    if (App.fullPreview) { App.fullPreview = false; App.setMode('edit'); document.body.classList.remove('fullpreview'); updateModeButtons(); return; }
    App.fullPreview = true;
    stayHere(() => {
      doc.state.mode = 'read';
      document.body.classList.add('read');
      G.Render.drawPaper(doc, 'read');
    });
    document.body.classList.add('fullpreview');
    updateModeButtons();
  };
  App.setPaperWidth = function (px) {
    const doc = active();
    if (!doc) return;
    px = Math.max(280, Math.min(1200, Math.round(px)));
    stayHere(() => {
      doc.state.paperWidth = px;
      document.documentElement.style.setProperty('--paper', px + 'px');
      const paperEl = $('paper');
      if (paperEl) paperEl.style.setProperty('--paper', px + 'px');
    });
    const sel = $('width');
    if (sel) sel.value = ['320', '375', '390', '414', '430', '680'].indexOf(String(px)) >= 0 ? String(px) : 'custom';
    if ($('widthS')) $('widthS').textContent = px;
    if ($('splitW')) $('splitW').textContent = px + ' px';
    postPreview({ type: 'width', width: px });
    if (App.activeId) schedulePreview('width');
  };
  App.nudgeWidth = function (delta) {
    const doc = active(); if (!doc) return;
    App.setPaperWidth((doc.state.paperWidth || 390) + delta);
  };

  App.toggleLeft = function () {
    App.leftCollapsed = !App.leftCollapsed;
    document.body.classList.toggle('no-left', App.leftCollapsed);
  };
  App.toggleRight = function () {
    App.rightCollapsed = !App.rightCollapsed;
    document.body.classList.toggle('no-right', App.rightCollapsed);
  };
  App.openLeftPanel = function () { if (App.leftCollapsed) App.toggleLeft(); document.body.classList.remove('mobile-left'); };
  App.openRightPanel = function () { if (App.rightCollapsed) App.toggleRight(); };
  App.closePanels = function () { document.body.classList.remove('mobile-left', 'mobile-right'); };

  // ============================================================
  // 双栏预览通信（iframe postMessage，同源策略下 custom scheme 为不透明源）
  // ============================================================
  function pvFrame() { return $('previewFrame'); }
  function postPreview(msg) {
    const f = pvFrame();
    if (!f || !f.contentWindow) return;
    try { f.contentWindow.postMessage(msg, '*'); } catch (e) { }
  }
  function pushPreviewFull() {
    const doc = active();
    if (!doc || !App.splitOn) return;
    if ($('splitW')) $('splitW').textContent = (doc.state.paperWidth || 390) + ' px';
    postPreview({ type: 'doc', doc: G.Model.modelObject(doc), css: doc.editorCss || '', docId: doc.docId, assets: doc.assets, width: doc.state.paperWidth || 390 });
  }
  function pushPreviewPatch(kind) {
    const doc = active();
    if (!doc || !App.splitOn) return;
    if (kind === 'text' && doc.selected) {
      const n = doc.nodes.get(doc.selected);
      if (n && G.isText(n)) {
        // 发送当前选区所在段落（可能是正在输入的段落）
        const el = document.activeElement && document.activeElement.closest ? document.activeElement.closest('[data-key]') : null;
        const tn = el ? doc.nodes.get(el.dataset.key) : n;
        if (tn && G.isText(tn)) {
          postPreview({ type: 'patch', id: tn.id, text: tn.text, runs: tn.runs, style: tn.style });
          return;
        }
      }
    }
    pushPreviewFull();
  }
  function schedulePreview(kind) {
    if (!App.splitOn) return;
    if (App._pvPending && App._pvPending !== 'text') return;
    App._pvPending = kind === 'text' ? 'text' : 'full';
    if (App._pvTimer) clearTimeout(App._pvTimer);
    App._pvTimer = setTimeout(() => {
      const k = App._pvPending; App._pvPending = null; App._pvTimer = null;
      if (!App.splitOn) return;
      if (k === 'text') pushPreviewPatch('text'); else pushPreviewFull();
    }, kind === 'text' ? 140 : 60);
  }
  App.pushPreviewFull = function () { if (App.pvReady) pushPreviewFull(); };
  function onPreviewMessage(e) {
    const d = e.data;
    if (!d || typeof d !== 'object') return;
    if (d.type === 'pv-ready') {
      App.pvReady = true;
      pushPreviewFull();
      const scroller = $('scroller');
      const max = Math.max(1, scroller.scrollHeight - scroller.clientHeight);
      postPreview({ type: 'scrollTo', ratio: scroller.scrollTop / max, from: 'main' });
    } else if (d.type === 'userScroll' && App.splitOn) {
      const scroller = $('scroller');
      const max = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
      if (App.pvScrollGuard) return;
      App.pvScrollGuard = true;
      scroller.scrollTop = d.ratio * max;
      setTimeout(() => { App.pvScrollGuard = false; }, 60);
    }
  }
  window.addEventListener('message', onPreviewMessage);

  // ============================================================
  // 导入报告
  // ============================================================
  const REASON_LABEL = { remote: '网络图片（未下载）', 'missing-local': '本地文件未找到', unsupported: '格式不支持', 'too-large': '文件过大' };
  App.showImportReport = function (report, doc) {
    if (!report) return;
    const missing = report.missingImages || [];
    const dropped = report.dropped || {};
    const droppedList = Object.keys(dropped).map(k => '<' + k + '> × ' + dropped[k]);
    const remoteCount = missing.filter(m => m.reason === 'remote').length;
    let html = '<div class="report-summary"><div><b>' + report.chapters + '</b><span>章节</span></div><div><b>' + report.textCount + '</b><span>可编辑文字</span></div><div><b>' + report.imageCount + '</b><span>图片</span></div><div><b>' + (report.assetCount || 0) + '</b><span>已本地化资源</span></div></div>';
    html += '<p class="tip">导入方式：' + ({ legacy: '旧版起源图文编辑器文件（已识别 seed 数据，未加载旧界面与脚本）', html: '通用 HTML（保留原始结构与内联样式）', zip: 'ZIP 压缩包（安全读取，不解压到磁盘）', project: '起源图文工程文件' }[report.mode] || report.mode) + '。原始文件保持不变。</p>';
    if (missing.length) {
      html += '<h4 class="rep-h">缺失 / 未本地化的图片（' + missing.length + '）</h4><ul class="rep-list">' + missing.slice(0, 12).map(m => '<li><span class="rep-tag ' + G.esc(m.reason) + '">' + G.esc(REASON_LABEL[m.reason] || m.reason) + '</span>' + G.esc(m.name || m.src || '') + '</li>').join('') + (missing.length > 12 ? '<li>… 等共 ' + missing.length + ' 张</li>' : '') + '</ul>';
      html += '<p class="tip">缺失的图片在正文中以占位框显示：点击占位框可以重新关联本地图片' + (remoteCount ? '，或联网后选择「下载并本地化」' : '') + '。也可以稍后在「发布前检查」中集中处理。</p>';
    }
    if (droppedList.length) html += '<h4 class="rep-h">已忽略的不兼容元素</h4><p class="tip">' + G.esc(droppedList.join('、')) + '（脚本、表单、嵌入框架等不会被执行，也不会进入文章）</p>';
    if (report.warnings && report.warnings.length) html += '<h4 class="rep-h">提示</h4><ul class="rep-list warn">' + report.warnings.slice(0, 8).map(w => '<li>' + G.esc(w) + '</li>').join('') + '</ul>';
    const buttons = [];
    if (remoteCount) buttons.push({ label: '下载并本地化 ' + remoteCount + ' 张网络图片…', cls: 'outline', act: 'dl', onClick: () => {
        setTimeout(async () => {
          const ok = await U.confirm('下载网络图片', '<p>将联网下载 ' + remoteCount + ' 张网络图片并保存进工程。</p><p class="tip">只下载文章引用的图片，不会上传任何内容。若电脑离线或图片源受限，下载可能失败，可稍后重试或手动关联本地图片。</p>', '开始下载');
          if (!ok) return;
          const list = missing.filter(m => m.reason === 'remote').map(m => ({ nodeId: m.nodeId, src: m.src }));
          G.Bridge.downloadRemoteImages(doc.docId, JSON.stringify(list));
          U.toast('正在后台下载 ' + list.length + ' 张图片…', false, 3000);
        }, 200);
      } });
    buttons.push({ label: '开始编辑', cls: 'primary' });
    U.modal({ title: '导入完成 · ' + (report.title || doc.title || ''), html, buttons, wide: true });
  };

  // ============================================================
  // 欢迎页 / 帮助 / 关于 / 设置
  // ============================================================
  App.showWelcome = function () {
    const w = $('welcome');
    if (!w) return;
    const recents = G.Bridge.getRecents() || [];
    w.innerHTML = '<div class="welcome-card">' +
      '<div class="welcome-brand">' + G.brandSvg(52) + '<div><h1>起源图文编辑器</h1><p>Genesis Editor · 微信公众号图文可视化排版</p></div></div>' +
      '<div class="welcome-actions">' +
      '<button class="btn primary big" data-wl="open">' + G.icon('folderOpen', 18) + ' 打开 HTML / 工程文件</button>' +
      '<button class="btn outline big" data-wl="new">' + G.icon('docPlus', 18) + ' 新建空白文章</button>' +
      '<button class="btn outline big" data-wl="paste">' + G.icon('code', 18) + ' 粘贴 HTML 源代码</button>' +
      '</div>' +
      '<p class="tip">支持：普通 HTML、内嵌 Base64 图片文章、HTML + 图片文件夹、ZIP 压缩包、微信公众号排版 HTML、旧版起源图文编辑器文件（.html / .geditor）。也可以把文件拖到 GenesisEditor.exe 图标上，或作为命令行参数打开。</p>' +
      (recents.length ? '<h4 class="wl-h">最近打开</h4><div class="wl-recents">' + recents.slice(0, 8).map(r => '<button class="wl-recent" data-wl-open="' + G.esc(r.path) + '">' + G.icon('recent', 15) + '<span class="wl-name">' + G.esc(r.name) + '</span><span class="wl-dir">' + G.esc(r.dir || '') + '</span></button>').join('') + '</div>' : '') +
      '</div>';
    w.hidden = false;
    w.onclick = (e) => {
      const b = e.target.closest ? e.target.closest('[data-wl],[data-wl-open]') : null;
      if (!b) return;
      if (b.dataset.wl === 'open') G.Bridge.openFileDialog();
      else if (b.dataset.wl === 'new') App.newBlankDoc();
      else if (b.dataset.wl === 'paste') App.openPasteHtmlDialog();
      else if (b.dataset.wlOpen) G.Bridge.openPath(b.dataset.wlOpen);
    };
  };
  App.hideWelcome = function () { const w = $('welcome'); if (w) w.hidden = true; };

  App.openPasteHtmlDialog = function () {
    let m;
    m = U.modal({
      title: '粘贴 HTML 源代码', wide: true,
      html: '<p class="tip">粘贴 AI 生成或其他工具导出的 HTML 源代码，将转换为可编辑的可视化文章。支持完整 HTML 文档或正文片段。</p>' +
        '<textarea id="pasteHtmlArea" rows="12" placeholder="在此粘贴 HTML 源代码…（Ctrl+V）" spellcheck="false" style="font-family:Consolas,monospace;font-size:12.5px"></textarea>',
      buttons: [
        { label: '取消', cls: 'outline' },
        { label: '转换为文章', cls: 'primary', onClick: (api) => {
            const html = api.body.querySelector('#pasteHtmlArea').value;
            if (!html || !html.trim()) { U.toast('请先粘贴 HTML 源代码', true); return false; }
            const res = G.Bridge.uploadImportHtmlText(html, '粘贴的 HTML');
            if (!res) { U.toast('导入失败：无法解析内容', true); return false; }
            if (res.error) { U.toast('导入失败：' + res.error, true, 4500); return false; }
            api.close();
            App.openDocBundle(res);
          } }
      ],
      onOpen(api) { setTimeout(() => { const t = api.body.querySelector('#pasteHtmlArea'); if (t) t.focus(); }, 50); }
    });
    return m;
  };

  // ============================================================
  // 检查更新（GitHub Releases）：启动时自动检查一次（可关闭），也可在设置菜单手动检查
  // ============================================================
  App.checkUpdate = function (manual) {
    if (manual) U.toast('正在检查更新…', false, 2500);
    G.Bridge.checkUpdate(!!manual);
  };
  function pickUpdateAsset(info) {
    const assets = info.assets || [];
    const ver = String(info.latestVersion || '');
    let a = assets.find(x => x.name === 'GenesisEditor-Setup-' + ver + '.exe');
    if (!a) a = assets.find(x => /^GenesisEditor-Setup-.*\.exe$/i.test(x.name));
    if (!a) a = assets.find(x => /^GenesisEditor-Portable-.*\.zip$/i.test(x.name));
    return a || null;
  }
  App.onUpdateInfo = function (info) {
    if (!info) return;
    const cur = info.currentVersion || (App.appInfo && App.appInfo.version) || '';
    if (info.error) {
      if (info.manual) U.modal({
        title: '检查更新失败',
        html: '<p>无法获取最新版本信息：' + G.esc(info.error) + '</p><p class="tip">请检查网络连接后重试；也可以直接访问 Releases 页面查看最新版本。</p>',
        buttons: [{ label: '关闭', cls: 'outline' }, { label: '打开 Releases 页面', cls: 'primary', onClick: () => G.Bridge.openUrl('https://github.com/lsjkkll/qiyuan-editor/releases') }]
      });
      return;
    }
    if (!info.hasUpdate) {
      if (info.manual) U.toast('当前已是最新版本 v' + cur, false, 2800);
      return;
    }
    if (!info.manual && App.settings && App.settings.ignoredUpdateVersion === info.latestVersion) return;
    App.showUpdateDialog(info);
  };
  App.showUpdateDialog = function (info) {
    const asset = pickUpdateAsset(info);
    const dlUrl = asset ? asset.url : info.htmlUrl;
    const cur = info.currentVersion || (App.appInfo && App.appInfo.version) || '';
    const notes = String(info.notes || '').trim();
    const html = '<div class="upd-head"><div class="upd-ico">' + G.icon('download', 26) + '</div><div><b>发现新版本 v' + G.esc(info.latestVersion || '') + '</b><span>当前版本 v' + G.esc(cur) + ' → 最新版本 v' + G.esc(info.latestVersion || '') + (info.publishedAt ? ' · ' + G.esc(String(info.publishedAt).slice(0, 10)) : '') + '</span></div></div>' +
      (notes ? '<div class="upd-notes">' + G.esc(notes) + '</div>' : '') +
      '<p class="tip">' + (asset ? '将打开浏览器下载 ' + G.esc(asset.name) + (asset.size ? '（' + G.formatSize(asset.size) + '）' : '') + '。安装新版本不会删除你的工程文件与本机数据（设置、素材库、模板、历史版本均保留）。' : '将打开 GitHub Releases 页面选择对应附件下载。') + '</p>';
    U.modal({
      title: '软件更新', wide: true, className: 'update-modal', html,
      buttons: [
        { label: '稍后提醒', cls: 'outline' },
        { label: '忽略此版本', cls: 'outline', onClick: () => {
            App.settings.ignoredUpdateVersion = info.latestVersion || '';
            G.Bridge.setSettings(JSON.stringify({ ignoredUpdateVersion: App.settings.ignoredUpdateVersion }));
            U.toast('已忽略 v' + (info.latestVersion || '') + '，可在「设置 → 检查更新…」中再次检查');
          } },
        { label: '打开 Release 页面', cls: 'outline', onClick: () => { G.Bridge.openUrl(info.htmlUrl || 'https://github.com/lsjkkll/qiyuan-editor/releases'); } },
        { label: '下载更新', cls: 'primary', onClick: () => { G.Bridge.openUrl(dlUrl); U.toast('已在浏览器中打开下载链接，下载完成后运行安装包或解压新版便携版即可', false, 4200); } }
      ]
    });
  };

  App.showHelp = function () {
    U.modal({
      title: '使用说明', wide: true,
      html:
        '<h4 class="rep-h">导入文章</h4><p>点击「文件 → 打开文件」、按 Ctrl + O，或把 HTML / ZIP / .geditor 文件拖到 GenesisEditor.exe 图标上打开。旧版起源图文编辑器的单文件 HTML 会被自动识别并取出文章数据与图片，不会加载其中的脚本或界面。</p>' +
        '<h4 class="rep-h">修改文章</h4><p>点击段落、标题或表格单元格直接输入，按 Enter 分段，Shift + Enter 段内换行，在段首按 Backspace 可与上一段合并。拖选一段文字后，右侧「文字」设置只作用于选中的文字；未选中文字时作用于整段。按住 Shift 点击另一段，或直接拖选跨段文字，可批量设置多个段落。</p>' +
        '<h4 class="rep-h">整理图片</h4><p>点击图片可替换、裁剪、压缩、调整宽度、圆角、上下间距和说明。左侧「图片」栏中点击定位，拖动缩略图交换位置，按住 Ctrl 多选后可以一键组合排版（两张并排、三张并排、四宫格、九宫格、左图右文等）。删除文章内图片不会删除电脑上的原始文件。</p>' +
        '<h4 class="rep-h">保存与恢复</h4><p>按 Ctrl + S 保存为 .geditor 工程文件（包含全部图片，可拷走继续编辑）；Ctrl + Shift + S 另存为。编辑后约 1 秒自动保存草稿，异常关闭后重新打开软件会提示恢复。</p>' +
        '<h4 class="rep-h">预览</h4><p>顶部可选择手机宽度（320 / 375 / 390 / 414 / 430 / 680 px 或自定义）。工具栏可切换「预览」（纯阅读）、「双栏」（编辑 + 手机预览同步）和「全屏预览」。预览中不显示任何编辑辅助框。</p>' +
        '<h4 class="rep-h">导出与复制到公众号</h4><p>Ctrl + E 打开导出：单文件 HTML（离线可看）、HTML + 素材文件夹、微信公众号粘贴版、可编辑工程文件、高清长图 PNG/JPG、PDF。「复制到公众号」会把带内联样式的正文写入系统剪贴板，在公众号编辑器正文区 Ctrl + V 即可。若平台过滤了图片，请使用导出的「公众号粘贴版」压缩包：正文 + 按顺序编号的图片 + 清单，按编号在公众号中补传即可。</p>'
    });
  };

  App.showAbout = function () {
    const info = Object.assign({}, App.appInfo || {}, (G.Bridge && G.Bridge.getAppInfo ? G.Bridge.getAppInfo() : null) || {});
    const build = [];
    if (info.buildTime) build.push('构建于 ' + info.buildTime);
    if (info.gitCommit && info.gitCommit !== 'dev') build.push('提交 ' + info.gitCommit);
    U.modal({
      title: '关于起源图文编辑器',
      html: '<div style="text-align:center;padding:6px 0 14px">' + G.brandSvg(56) + '<h3 style="margin:10px 0 4px">起源图文编辑器 Genesis Editor</h3><p class="tip">版本 ' + G.esc(info.version || '1.0.2') + ' · 华东交通大学 Genesis 起源智能车队' + (build.length ? '<br>' + G.esc(build.join(' · ')) : '') + '</p></div>' +
        '<p class="tip">完全本地运行的微信公众号图文可视化编辑器：无需注册登录；不包含遥测，不上传任何内容（仅检查更新时访问 GitHub 公共接口，可在设置中关闭）。</p>' +
        '<p class="tip">技术架构：Java 21 + JavaFX WebView（界面与编辑内核为 HTML / CSS / JavaScript），Jsoup 解析 HTML，Jackson 处理 JSON，PDFBox 导出 PDF。</p>' +
        '<p class="tip">数据目录：' + G.esc(info.dataDir || '') + '</p>'
    });
  };

  App.openSettingsDialog = function () {
    const s = App.settings || {};
    const widths = [320, 375, 390, 414, 430, 680];
    U.modal({
      title: '设置',
      html: '<div class="row"><label>默认预览宽度</label><select id="setWidth">' + widths.map(w => '<option value="' + w + '"' + (+s.defaultWidth === w ? ' selected' : '') + '>' + w + ' px</option>').join('') + '</select></div>' +
        '<div class="row"><label>自动保存草稿（停止输入后）</label><input id="setAutosave" type="number" min="300" max="10000" step="100" value="' + (s.autosaveDelay || 1000) + '" class="num-s"><span class="unit">毫秒</span></div>' +
        '<div class="row"><label>导出图片默认质量</label><select id="setQuality"><option value="0.85"' + (+s.exportQuality === 0.85 ? ' selected' : '') + '>85%（推荐）</option><option value="0.92"' + (+s.exportQuality === 0.92 ? ' selected' : '') + '>92%</option><option value="1"' + (+s.exportQuality >= 0.999 ? ' selected' : '') + '>原图（不压缩）</option></select></div>' +
        '<div class="row"><label>软件更新</label><label class="chk"><input type="checkbox" id="setAutoUpdate"' + (s.autoCheckUpdate !== false ? ' checked' : '') + '> 启动时自动检查 GitHub 更新</label></div>' +
        '<p class="tip">设置保存在本机用户数据目录，下一次启动继续生效。自动检查更新只会访问 GitHub 公共接口获取最新版本号，不会上传任何本地数据；也可以在「设置 → 检查更新…」中手动检查。</p>',
      buttons: [{ label: '取消', cls: 'outline' }, { label: '保存设置', cls: 'primary', onClick: (api) => {
          const next = Object.assign({}, App.settings, {
            defaultWidth: +api.body.querySelector('#setWidth').value,
            autosaveDelay: Math.min(10000, Math.max(300, Math.round(+api.body.querySelector('#setAutosave').value || 1000))),
            exportQuality: +api.body.querySelector('#setQuality').value,
            autoCheckUpdate: api.body.querySelector('#setAutoUpdate').checked
          });
          // 宿主先把设置原子写入磁盘，成功后才更新界面内存状态；失败时保持对话框打开并提示
          if (!G.Bridge.setSettings(JSON.stringify(next))) { U.toast('设置写入失败，请检查数据目录的权限和剩余空间', true, 5000); return false; }
          App.settings = next;
          App.docs.filter(d => d.dirty).forEach(scheduleAutosave);
          U.toast('设置已保存');
        } }]
    });
  };

  // ============================================================
  // 快捷键
  // ============================================================
  function isTypingTarget(t) {
    if (!t || !t.tagName) return false;
    const tag = t.tagName.toLowerCase();
    if (tag === 'input' || tag === 'textarea' || tag === 'select') return true;
    if (t.isContentEditable) return true;
    return false;
  }
  function bindKeys() {
    document.addEventListener('keydown', e => {
      const key = (e.key || '').toLowerCase();
      const code = e.code || '';
      const ctrl = e.ctrlKey || e.metaKey;
      // 组合键按物理键位（code）与传统 keyCode 兜底匹配，避免不同键盘布局 / 输入法下 e.key 为空或异常
      const KC = { a: 65, b: 66, e: 69, f: 70, h: 72, i: 73, k: 75, n: 78, o: 79, p: 80, s: 83, u: 85, w: 87, y: 89, z: 90 };
      const kc = e.keyCode || e.which || 0;
      const K = (ch) => key === ch || code === 'Key' + ch.toUpperCase() || kc === KC[ch];
      const isPlus = key === '=' || key === '+' || code === 'Equal' || code === 'NumpadAdd' || kc === 187 || kc === 107;
      const isMinus = key === '-' || key === '_' || code === 'Minus' || code === 'NumpadSubtract' || kc === 189 || kc === 109;
      if (U.isModalOpen()) {
        if (key === 'escape') { e.preventDefault(); U.closeTopModal(); }
        return;
      }
      if (e.isComposing || e.keyCode === 229) return;
      const doc = active();
      if (key === 'f11') { e.preventDefault(); G.Bridge.toggleFullscreen(); return; }
      if (key === 'escape') {
        if (App.fullPreview) { e.preventDefault(); App.toggleFullPreview(); return; }
        if (G.Find && G.Find.isOpen()) { e.preventDefault(); G.Find.close(); return; }
        if (G.Source && G.Source.isOpen && G.Source.isOpen()) { e.preventDefault(); if (G.Source.cancel) G.Source.cancel(); else G.Source.close(); return; }
        if (doc && doc.painter && doc.painter.active) { doc.painter = null; G.Inspector.render(); return; }
        if (doc && doc.state.mode === 'read' && !App.splitOn) { e.preventDefault(); App.setMode('edit'); return; }
        U.closeMenus();
        if (isTypingTarget(e.target)) { e.target.blur(); }
        if (doc) { if (doc.multi && doc.multi.length) G.Edit.setMulti(doc, []); else G.Edit.choose(doc, null); }
        return;
      }
      // 新建 / 打开在首页（没有活动文档）时也必须可用
      if (ctrl && K('n')) { e.preventDefault(); App.newBlankDoc(); return; }
      if (ctrl && K('o')) { e.preventDefault(); G.Bridge.openFileDialog(); return; }
      if (!doc) return;
      const typing = isTypingTarget(e.target);
      if (ctrl && K('s')) {
        e.preventDefault();
        // 源代码框内按 Ctrl+S 只在这里处理一次：先把源码应用到文章，再保存工程
        if (App.sourceOn && e.target === $('srcArea') && !G.Source.apply()) return;
        App.saveActive(e.shiftKey);
        return;
      }
      if (ctrl && K('e')) { e.preventDefault(); G.ExportUI.open(); return; }
      if (ctrl && K('w')) { e.preventDefault(); App.closeDoc(doc.id); return; }
      if (ctrl && K('p')) { e.preventDefault(); App.setMode(doc.state.mode === 'read' ? 'edit' : 'read'); return; }
      if (ctrl && isPlus) { e.preventDefault(); App.nudgeWidth(20); return; }
      if (ctrl && isMinus) { e.preventDefault(); App.nudgeWidth(-20); return; }
      if (typing) return;
      if (G.Source && G.Source.isOpen && G.Source.isOpen()) return;
      if (ctrl && (K('z') || K('y'))) { e.preventDefault(); G.Model[K('y') || e.shiftKey ? 'redo' : 'undo'](doc); return; }
      if (ctrl && K('b')) { e.preventDefault(); G.Cmd.run('bold'); return; }
      if (ctrl && K('i')) { e.preventDefault(); G.Cmd.run('italic'); return; }
      if (ctrl && K('u')) { e.preventDefault(); G.Cmd.run('underline'); return; }
      if (ctrl && K('f')) { e.preventDefault(); G.Find.open(false); return; }
      if (ctrl && K('h')) { e.preventDefault(); G.Find.open(true); return; }
      if (ctrl && K('k')) { e.preventDefault(); const b = document.querySelector('#inspector [data-cmd="link"]'); if (b) b.click(); else U.toast('请先选中一段文字'); return; }
      if (ctrl && K('a')) {
        const el = document.activeElement;
        if (!(el && el.isContentEditable)) { e.preventDefault(); }
        return;
      }
      if (key === 'delete' || key === 'backspace') {
        const n = doc.nodes.get(doc.selected);
        const el = document.activeElement;
        const editing = el && el.isContentEditable;
        if (!editing && n && (G.isImage(n) || n.tag === 'hr')) { e.preventDefault(); G.Cmd.run('removeNode'); return; }
      }
    }, true);
  }

  // ============================================================
  // 用户交互绑定（工具栏 / 标签）
  // ============================================================
  function bindUI() {
    const scroller = $('scroller');
    scroller.addEventListener('scroll', () => { scheduleScroll(); }, { passive: true });
    window.addEventListener('resize', () => { scheduleScroll(); });
    $('paper').addEventListener('load', scheduleScroll, true);

    $('tabs').addEventListener('click', e => {
      const x = e.target.closest('[data-tabclose]');
      if (x) { e.stopPropagation(); App.closeDoc(x.dataset.tabclose); return; }
      const tab = e.target.closest('.tab');
      if (tab && tab.dataset.doc !== App.activeId) { const doc = App.docs.find(d => d.id === tab.dataset.doc); if (doc) activate(doc.id); }
    });
    $('tabs').addEventListener('auxclick', e => { const tab = e.target.closest('.tab'); if (tab && e.button === 1) { e.preventDefault(); App.closeDoc(tab.dataset.doc); } });
    $('addTab').addEventListener('click', () => App.newBlankDoc());

    $('status').addEventListener('click', () => { const d = active(); if (d && d.autoStatus === 'error') { U.toast('正在重试保存草稿…', false, 1800); runAutosave(d); } });
    $('undoBtn').addEventListener('click', () => { const d = active(); if (d) G.Model.undo(d); });
    $('redoBtn').addEventListener('click', () => { const d = active(); if (d) G.Model.redo(d); });
    $('btnAddText').addEventListener('click', () => G.Cmd.run('addText'));
    $('btnAddPic').addEventListener('click', () => { const d = active(); if (d) G.Images.requestInsert(d, null); });
    $('btnAddTable').addEventListener('click', () => { const d = active(); if (d) G.Tables.promptCreate(d); });
    $('btnFind').addEventListener('click', () => G.Find.open(false));
    $('btnCheck').addEventListener('click', () => G.Check.open());
    $('btnSave').addEventListener('click', () => App.saveActive(false));
    $('btnExport').addEventListener('click', (e) => G.ExportUI.openMenu(e.currentTarget));
    $('btnWechat').addEventListener('click', () => G.ExportUI.copyWechat());
    $('titleBtn').addEventListener('click', async () => {
      const doc = active(); if (!doc) return;
      if (doc.state.mode === 'read') App.setMode('edit');
      const v = await U.prompt('编辑网页标题', '标题（用于导出网页的 <title> 与工程名）', doc.title || '', { maxlength: 180, multiline: true, rows: 3 });
      if (v != null) { doc.title = v.trim() || '未命名文章'; G.Chrome.updateTitle(); G.Model.changed(doc, 'meta'); G.Inspector.render(); }
    });
    $('btnPreview').addEventListener('click', () => { const d = active(); if (!d) return; App.setMode(d.state.mode === 'read' ? 'edit' : 'read'); });
    $('btnSplit').addEventListener('click', () => App.toggleSplit());
    $('btnFullPreview').addEventListener('click', () => App.toggleFullPreview());
    $('btnSource').addEventListener('click', () => { if (G.Source) G.Source.open(); });
    $('btnNavToggle').addEventListener('click', () => App.toggleLeft());
    $('btnRightToggle').addEventListener('click', () => App.toggleRight());
    $('width').addEventListener('change', () => {
      const v = $('width').value;
      if (v === 'custom') {
        const cur = active() ? active().state.paperWidth : 390;
        U.prompt('自定义预览宽度', '宽度（280 – 1200 px）', String(cur), { maxlength: 5 }).then(val => {
          const px = parseInt(val, 10);
          if (val == null) { const s = $('width'); const d = active(); if (d) s.value = ['320', '375', '390', '414', '430', '680'].indexOf(String(d.state.paperWidth)) >= 0 ? String(d.state.paperWidth) : 'custom'; return; }
          if (isNaN(px) || px < 280 || px > 1200) { U.toast('请输入 280 到 1200 之间的数字', true); return; }
          App.setPaperWidth(px);
        });
      } else App.setPaperWidth(+v);
    });
    // 全屏预览浮动条
    const fb = $('fullBar');
    if (fb) fb.addEventListener('click', e => {
      const b = e.target.closest('[data-full]');
      if (!b) return;
      if (b.dataset.full === 'exit') App.toggleFullPreview();
    });
    // 查找栏
    if (G.Find) G.Find.bind();
    // 双击图片查看原图
    $('paper').addEventListener('dblclick', e => {
      const doc = active();
      if (!doc || doc.state.mode === 'read') return;
      const img = e.target.closest('img[data-key]');
      if (img) { const n = doc.nodes.get(img.dataset.key); if (n && n.pic) G.Images.viewOriginal(doc, n); }
    });
    $('lightbox').addEventListener('click', () => { $('lightbox').hidden = true; });
  }

  // ============================================================
  // 宿主 API（Java 调用）
  // ============================================================
  /** 图片结果投递：仅当任务仍在途、目标位置一致且目标节点未被替换时，才把结果应用到发起请求的文档 */
  function deliverImage(multi, action, data, docId, target, job) {
    const doc = App.docs.find(d => d.id === docId);
    const pending = doc && doc.imageJobs && doc.imageJobs.get(job);
    if (!pending || pending.target !== (target || '')) return;
    doc.imageJobs.delete(job);
    if (target && (!pending.node || doc.nodes.get(target) !== pending.node)) {
      U.toast('原图片位置已变化，请重新选择插入位置', true);
      return;
    }
    let parsed = data;
    try { if (typeof data === 'string') parsed = JSON.parse(data); } catch (e) { console.error(e); return; }
    const receive = multi ? G.Images.onImagesChosen : G.Images.onImageChosen;
    try { receive(doc, action, parsed, target || '', pending.chapter); } catch (e) { console.error(e); }
  }

  function installApi() {
    window.__genesisAPI = {
      boot(json) {
        try {
          const info = typeof json === 'string' ? JSON.parse(json) : (json || {});
          // 宿主 settings.jsonWithInfo 返回的是平铺对象（defaultWidth/autosaveDelay/exportQuality/autoCheckUpdate… + dataDir/appVersion）
          const st = (info.settings && typeof info.settings === 'object') ? info.settings : info;
          App.settings = Object.assign({}, App.settings || {}, st);
          App.appInfo = Object.assign({}, App.appInfo, info.appInfo || {}, {
            version: (info.appInfo && info.appInfo.version) || info.appVersion || info.version || App.appInfo.version,
            dataDir: info.dataDir || (info.appInfo && info.appInfo.dataDir) || ''
          });
          const ver = $('verTag'); if (ver) ver.textContent = 'v' + App.appInfo.version;
        } catch (e) { console.error(e); }
      },
      openDoc(json) {
        try {
          const bundle = typeof json === 'string' ? JSON.parse(json) : json;
          App.hideWelcome();
          App.openDocBundle(bundle);
          return true;
        } catch (e) { console.error('openDoc failed', e); U.toast('打开文档失败：' + e.message, true, 5000); return false; }
      },
      closeDoc(docId) { const i = App.docs.findIndex(d => d.id === docId); if (i >= 0) { App.docs.splice(i, 1); if (App.activeId === docId) { if (App.docs.length) activate(App.docs[App.docs.length - 1].id, true); else { App.activeId = null; App.showWelcome(); } } } },
      activateDoc(docId) { activate(docId); },
      onSaveResult(docId, ok, path, error, id) { App.onSaveResult(docId, ok, path || '', error || '', id); },
      onAutosaveResult(docId, ok, timeText, error, id) { App.onAutosaveResult(docId, ok, timeText || '', error || '', id); },
      onImageChosen(docId, action, metaJson, target, job) { deliverImage(false, action, metaJson, docId, target, job); },
      onImagesChosen(docId, action, metasJson, target, job) { deliverImage(true, action, metasJson, docId, target, job); },
      onImageEnd(docId, job) { const doc = App.docs.find(d => d.id === docId); if (doc && doc.imageJobs) doc.imageJobs.delete(job); },
      onRemoteImage(docId, nodeId, payloadJson, job, src) {
        const doc = App.docs.find(d => d.id === docId);
        if (!doc || !doc.imageJobs || !doc.imageJobs.has(job)) return;   // 不在途 / 过期任务的结果无效
        const n = doc.nodes.get(nodeId);
        if (!n || n.remoteSrc !== src) return;                            // 节点已变化或来源地址不匹配的结果无效
        try { const p = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson; G.Images.onRemoteImage(doc, nodeId, p); } catch (e) { console.error(e); }
      },
      onRemoteDone(docId, ok, fail) {
        const doc = App.docs.find(d => d.id === docId); if (!doc) return;
        if (G.Images && G.Images.onRemoteDone) G.Images.onRemoteDone(doc, ok === true || ok === 'true' ? +ok : +ok || 0, +fail || 0);
        U.toast('网络图片处理完成：成功 ' + ok + ' 张' + (fail ? '，失败 ' + fail + ' 张（可点击占位框重试或重新关联本地图片）' : ''), fail > 0, 5200);
      },
      showToast(text, bad, ms) { U.toast(text, bad === true || bad === 'true', +ms || 3200); },
      onLibraryChanged() { G.Panels.refreshLibrary(); },
      onTemplatesChanged() { },
      onSettings(json) { try { App.settings = Object.assign({}, App.settings, JSON.parse(json)); } catch (e) { } },
      onRecents() { },
      onUpdateInfo(json) { try { const p = typeof json === 'string' ? JSON.parse(json) : json; App.onUpdateInfo(p); } catch (e) { console.error(e); } },
      requestClose() { requestCloseFlow(); },
      onRemoteStart(docId, count) { U.toast('正在下载 ' + count + ' 张网络图片…', false, 2500); },
      importHtmlResult(ok, payload) { /* 预留 */ },
      // 测试 / 自动化入口
      evalInPage(code) { try { return String((0, eval)(code)); } catch (e) { return 'ERR:' + e; } },
      getState() { const d = active(); return JSON.stringify({ activeId: App.activeId, docs: App.docs.map(x => ({ id: x.id, title: x.title, dirty: x.dirty, file: x.meta.filePath || null })), splitOn: App.splitOn, mode: d ? d.state.mode : null }); },
      onCommand(json) { return G.App.handleCommand(json); }
    };
  }

  App.handleCommand = function (json) {
    let c; try { c = typeof json === 'string' ? JSON.parse(json) : json; } catch (e) { return 'ERR'; }
    const doc = active();
    if (!c || !c.cmd) return 'ERR';
    try {
      switch (c.cmd) {
        case 'run': G.Cmd.run(c.name, c.arg); return 'ok';
        case 'setMode': App.setMode(c.mode); return 'ok';
        case 'setWidth': App.setPaperWidth(c.width); return 'ok';
        case 'toggleSplit': App.toggleSplit(); return 'ok';
        case 'save': App.saveActive(false); return 'ok';
        case 'undo': if (doc) G.Model.undo(doc); return 'ok';
        case 'redo': if (doc) G.Model.redo(doc); return 'ok';
        case 'jump': App.jumpToChapter(c.index); return 'ok';
        case 'select': if (doc && c.id) G.Edit.choose(doc, c.id); return 'ok';
        default: return 'UNKNOWN';
      }
    } catch (e) { return 'ERR:' + e.message; }
  };

  let exiting = false;
  async function requestCloseFlow() {
    // 源代码模式有未应用修改：先让用户选择继续编辑 / 放弃 / 应用，再继续退出流程
    if (App.sourceOn && !G.Source.promptApplyBeforeLeave(requestCloseFlow)) return;
    if (exiting) return;
    exiting = true;
    try {
      if (App.docs.some(d => d.imageJobs && d.imageJobs.size)) { U.toast('正在处理图片，请稍后退出'); return; }
      const dirty = App.docs.filter(d => d.dirty);
      if (!dirty.length) { G.Bridge.confirmExit(false); return; }
      const choice = await new Promise(res => {
        let done = false;
        const list = dirty.map(d => '<li>' + G.esc(shortTitleOf(d)) + (d.meta.filePath ? ' <span class="tip inline-tip">' + G.esc(d.meta.filePath.split(/[\\/]/).pop()) + '</span>' : ' <span class="tip inline-tip">新文章</span>') + '</li>').join('');
        U.modal({
          title: '退出起源图文编辑器',
          html: '<p>以下 ' + dirty.length + ' 篇文章有尚未保存到工程文件的修改：</p><ul class="rep-list">' + list + '</ul>' +
            '<p class="tip"><b>保存工程并退出</b>：逐篇保存为 .geditor 正式工程后退出。<br><b>保留草稿并退出</b>：立即把最新内容（含图片）写入本机草稿后退出，下次启动会自动恢复。<br><b>放弃修改并退出</b>：丢弃以上修改并清除这些文章的草稿。</p>',
          buttons: [
            { label: '取消', cls: 'outline', onClick: () => { done = true; res('cancel'); } },
            { label: '放弃修改并退出', cls: 'outline danger-txt', onClick: () => { done = true; res('discard'); } },
            { label: '保留草稿并退出', cls: 'outline', onClick: () => { done = true; res('draft'); } },
            { label: '保存工程并退出', cls: 'primary', onClick: () => { done = true; res('save'); } }
          ],
          onClose: () => { if (!done) res('cancel'); }
        });
      });
      if (choice === 'cancel') return;
      if (choice === 'discard') {
        // 丢弃修改前再次确认：未保存内容与本机草稿都会被清除，无法恢复
        const sure = await U.confirm('确认放弃修改', '<p>未保存的修改和本机草稿将被清除，无法恢复。</p><p class="tip">如果只是暂时不保存，请选择「保留草稿并退出」。</p>', '确认放弃', true);
        if (!sure) return;
        G.Bridge.confirmExit(false);
        return;
      }
      if (choice === 'draft') {
        // 逐篇立即写入最新草稿（含未保存为工程的新文章及其图片），全部成功后才退出
        U.toast('正在写入草稿…', false, 2500);
        let allOk = true;
        for (const d of dirty) {
          const ok = await flushDraft(d);
          if (!ok) allOk = false;
        }
        if (!allOk) { U.toast('草稿写入失败，已取消退出。请检查磁盘空间后重试，或选择「保存工程并退出」', true, 5500); return; }
        if (App.docs.some(d => d.imageJobs && d.imageJobs.size)) { U.toast('仍有图片正在处理，已取消退出，请稍后重试', true, 4500); return; }
        G.Bridge.confirmExit(true);
        return;
      }
      if (choice === 'save') {
        for (const d of dirty) {
          const ok = await App.saveDoc(d, false);
          if (!ok) { U.toast('部分文章保存失败，已取消退出', true); return; }
        }
        // 保存期间若又有新修改，提醒用户并取消退出
        const stillDirty = App.docs.filter(d => d.dirty);
        if (stillDirty.length) {
          U.toast('保存期间有新的修改尚未写入工程，已取消退出，请再次保存并退出', true, 5200);
          return;
        }
        G.Bridge.confirmExit(false);
      }
    } finally { exiting = false; }
  }

  // ============================================================
  // 启动
  // ============================================================
  function initChrome() {
    const set = (id, html) => { const el = $(id); if (el) el.innerHTML = html; };
    set('brandMark', G.brandSvg(26));
    set('btnSave', G.icon('save', 15) + ' <span>保存</span>');
    set('btnExport', G.icon('download', 15) + ' <span>导出</span>');
    set('btnWechat', G.icon('copy', 15) + ' <span>复制到公众号</span>');
    set('addTab', G.icon('plus', 15));
    set('btnPreview', G.icon('eye', 15) + ' <span>预览</span>');
    set('btnFullPreview', G.icon('fullscreen', 15) + ' <span>全屏预览</span>');
    set('btnSplit', G.icon('split', 15) + ' <span>双栏</span>');
    set('btnSource', G.icon('code', 15) + ' <span>源代码</span>');
    set('undoBtn', G.icon('undo', 16));
    set('redoBtn', G.icon('redo', 16));
    set('btnAddText', G.icon('textPlus', 16) + ' <span>段落</span>');
    set('btnAddPic', G.icon('plusPic', 16) + ' <span>图片</span>');
    set('btnAddTable', G.icon('table', 16) + ' <span>表格</span>');
    set('btnFind', G.icon('search', 16) + ' <span>查找</span>');
    set('btnCheck', G.icon('checkList', 16) + ' <span>发布前检查</span>');
    set('btnNavToggle', G.icon('list', 16));
    set('btnRightToggle', G.icon('columns', 15));
    set('findPrev', G.icon('up', 15));
    set('findNext', G.icon('down', 15));
    set('findClose', G.icon('x', 15));
    set('rootBtn', G.icon('arrowLeft', 14) + ' 返回文稿设置');
    const ver = $('verTag'); if (ver && App.appInfo) ver.textContent = 'v' + (App.appInfo.version || '1.0.2');
    const fb = $('fbW'); if (fb && active()) fb.textContent = (active().state.paperWidth || 390) + ' px';
  }
  App.initChrome = initChrome;

  App.boot = function () {
    installApi();
    initChrome();
    bindKeys();
    bindUI();
    G.Edit.bind();
    G.Images.bindDnD();
    G.Chapters.bind();
    G.Panels.bind();
    G.Inspector.bind();
    if (G.Check) G.Check.bind();
    if (G.Find) G.Find.bind();
    if (G.ExportUI) G.ExportUI.bind();
    App.showWelcome();
    G.Bridge.ready();
    U.toast('欢迎使用起源图文编辑器', false, 1800);
    // 启动后自动检查一次更新（设置中可关闭；自检模式不联网）
    setTimeout(() => {
      try {
        if (App.settings && App.settings.autoCheckUpdate === false) return;
        if (G.Bridge.isTestMode && G.Bridge.isTestMode()) return;
        App.checkUpdate(false);
      } catch (e) { }
    }, 3500);
  };

  G.App = App;
})(window.G = window.G || {});
