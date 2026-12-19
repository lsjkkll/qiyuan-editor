'use strict';
/* 左侧面板（目录 / 图片 / 素材库）、顶部菜单、工具栏与标签页交互。 */
(function (G) {
  const U = G.util, S = U.style, esc = G.esc;
  let leftTab = 'outline';

  function active() { return G.App.active(); }

  // ============================================================
  // 图片栏
  // ============================================================
  function gallerySel(doc) { if (!Array.isArray(doc.gallerySel)) doc.gallerySel = []; return doc.gallerySel; }
  function drawGallery() {
    const box = G.$('gallery');
    if (!box || box.hidden) return;
    const doc = active();
    if (!doc) return;
    const thumbs = G.$('thumbs');
    const sel = gallerySel(doc);
    let html = '';
    doc.photos.forEach((n, i) => {
      const missing = G.Render.isMissingImg(doc, n);
      const title = n.alt || ('配图 ' + (i + 1));
      const on = sel.indexOf(n.id) >= 0 || (!sel.length && doc.selected === n.id);
      html += '<button data-act="locate" data-id="' + esc(n.id) + '" draggable="' + (!missing) + '" title="' + esc(title) + (missing ? '（缺失）' : '') + '" class="' + (on ? 'active' : '') + '">' +
        (missing ? '<span class="thumb-missing">' + G.icon('photo', 20) + '<small>' + (n.remoteSrc ? '待下载' : '缺失') + '</small></span>' : '<img src="' + G.Model.thumbUrl(doc, n.pic) + '" alt="' + esc(title) + '" draggable="false">') +
        '<small class="badge">' + String(i + 1).padStart(2, '0') + '</small>' + (sel.indexOf(n.id) >= 0 ? '<i class="tick">' + G.icon('check', 11) + '</i>' : '') + '</button>';
    });
    if (!doc.photos.length) html = '<div class="empty-tip">' + G.icon('images', 26) + '<p>当前文章还没有图片。<br>点击工具栏「图片」或在正文中粘贴截图即可插入。</p></div>';
    thumbs.innerHTML = html;
    const bar = G.$('galleryBar');
    if (bar) {
      if (sel.length > 1) {
        bar.hidden = false;
        bar.innerHTML = '<span>已选 ' + sel.length + ' 张</span><button class="btn outline sm" data-act="layoutMenu">' + G.icon('layout2', 14) + ' 组合排版</button><button class="btn outline sm" data-act="galleryClear">取消</button>';
      } else if (sel.length === 1) {
        bar.hidden = false;
        bar.innerHTML = '<span>已选 1 张</span><button class="btn outline sm" data-act="galleryLayoutSingle">组合排版</button><button class="btn outline sm" data-act="galleryClear">取消</button>';
      } else bar.hidden = true;
    }
  }
  function markGallerySelection() {
    const doc = active();
    if (!doc) return;
    const box = G.$('gallery');
    if (!box || box.hidden) return;
    const sel = gallerySel(doc);
    box.querySelectorAll('#thumbs button').forEach(b => {
      const id = b.dataset.id;
      b.classList.toggle('active', sel.indexOf(id) >= 0 || (!sel.length && doc.selected === id));
    });
  }

  // ============================================================
  // 素材库
  // ============================================================
  let libraryItems = [];
  function refreshLibrary() {
    libraryItems = G.Bridge.libraryList() || [];
    if (leftTab === 'library') drawLibrary();
  }
  function drawLibrary() {
    const box = G.$('library');
    if (!box) return;
    const doc = active();
    let html = '<div class="lib-actions">' +
      '<button class="btn outline sm" data-act="libAddSelection" title="把当前选中的图片或文字块存入素材库">' + G.icon('plus', 14) + ' 收藏当前选中</button>' +
      '<button class="btn outline sm" data-act="libAddHtml">' + G.icon('code', 14) + ' 添加 HTML 片段</button>' +
      '</div>';
    if (!libraryItems.length) {
      html += '<div class="empty-tip">' + G.icon('library', 26) + '<p>素材库用于长期保存车队常用素材：<br>Logo、二维码、署名、排版组件、文章结尾等。<br>选中文章中的图片或文字块后点击「收藏当前选中」即可添加，之后可在任意文章中一键插入。</p></div>';
    } else {
      const groups = {};
      libraryItems.forEach(it => { (groups[it.category || '其他'] = groups[it.category || '其他'] || []).push(it); });
      Object.keys(groups).forEach(cat => {
        html += '<h4 class="lib-cat">' + esc(cat) + ' <small>' + groups[cat].length + '</small></h4><div class="lib-grid">';
        groups[cat].forEach(it => {
          const isImg = it.type === 'image';
          html += '<div class="lib-item" data-lib="' + esc(it.id) + '" title="点击插入到当前文章">' +
            (isImg ? '<img src="genesis://lib/' + encodeURIComponent(it.id) + '" alt="' + esc(it.name) + '">' : '<span class="lib-text">' + G.icon(it.type === 'doc' ? 'template' : 'code', 18) + '<b>' + esc(it.name) + '</b></span>') +
            '<span class="lib-name">' + esc(it.name) + '</span>' +
            '<button class="lib-del" data-act="libRemove" data-id="' + esc(it.id) + '" title="从素材库移除">' + G.icon('x', 12) + '</button></div>';
        });
        html += '</div>';
      });
    }
    box.innerHTML = html;
  }
  async function addSelectionToLibrary(doc) {
    const n = doc.nodes.get(doc.selected);
    if (!n) { U.toast('请先在文章中选择一张图片或一段文字', true); return; }
    if (G.isImage(n)) {
      if (!n.pic) { U.toast('该图片缺失，无法收藏', true); return; }
      const name = await U.prompt('存入素材库', '素材名称', n.alt || '图片素材', { maxlength: 40 });
      if (!name) return;
      const res = G.Bridge.libraryAddImage(doc.docId, n.pic, name.trim(), '图片');
      if (res && res.ok) { U.toast('已存入素材库'); refreshLibrary(); } else U.toast('收藏失败', true);
      return;
    }
    if (G.isText(n) || n.tag === 'section' || n.tag === 'div' || n.tag === 'table') {
      const name = await U.prompt('存入素材库', '素材名称', G.isText(n) ? G.Runs.plain(G.Runs.runsOf(n)).slice(0, 12) || '文字模块' : (n.name || '排版模块'), { maxlength: 40 });
      if (!name) return;
      // 以 HTML 片段形式保存（保持样式）
      const html = G.Render.nodeHtml(doc, n).replace(/src="genesis:\/\/asset\/[^"]+"/g, 'src=""');
      const res = G.Bridge.libraryAddHtml(name.trim(), '<section>' + html + '</section>', G.isText(n) ? '文字' : '模块');
      if (res && res.ok) { U.toast('已存入素材库'); refreshLibrary(); } else U.toast('收藏失败：' + ((res && res.error) || ''), true);
      return;
    }
    U.toast('请选择图片、文字或章节模块后再收藏', true);
  }
  async function insertLibraryItem(doc, itemId) {
    const item = libraryItems.find(x => x.id === itemId);
    if (!item) return;
    if (item.type === 'image') {
      const meta = G.Bridge.jcall('libraryInsert', [doc.docId, item.id, doc.selected || '']);
      if (meta && meta.id) G.Images.onImageChosen(doc, 'library', meta, doc.selected || '', G.App.activeChapter);
      else U.toast('插入素材失败', true);
      return;
    }
    const full = G.Bridge.libraryGet(item.id);
    if (!full) return;
    let nodes = [];
    if (full.type === 'html') {
      const res = G.Bridge.importFragment(full.html || '');
      nodes = (res && res.nodes) || [];
    } else if (full.type === 'doc') {
      nodes = full.nodes || [];
    }
    if (!nodes.length) { U.toast('素材内容为空', true); return; }
    insertNodesAfterSelection(doc, nodes);
  }
  /** 把一批节点（来自素材/模板）插入到当前选中之后并重新分配 id。 */
  function insertNodesAfterSelection(doc, nodes) {
    G.Model.remember(doc);
    const place = G.Cmd.placement(doc);
    const fresh = G.copy(nodes);
    G.Model.walkAll ? null : null;
    const reid = (n) => { n.id = G.Model.newNodeId(doc, 'n'); if (n.kids) n.kids.forEach(reid); };
    fresh.forEach(reid);
    // strip chapter-level names
    fresh.forEach(n => { if (n.name && n.tag !== 'cover') delete n.name; });
    const wrapped = fresh.map(n => ({ id: G.Model.newNodeId(doc, 'n'), tag: 'section', style: 'margin:22px 0 0;', kids: [n] }));
    const at = Math.max(0, Math.min(place.at, place.ctx.kids.length));
    place.ctx.kids.splice.apply(place.ctx.kids, [at, 0].concat(wrapped));
    doc.selected = null; doc.multi = [];
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已插入素材');
  }

  // ============================================================
  // 左侧标签切换
  // ============================================================
  function showLeftTab(tab) {
    leftTab = tab;
    const doc = active();
    document.querySelectorAll('#leftTabs [data-ltab]').forEach(b => b.classList.toggle('active', b.dataset.ltab === tab));
    G.$('outline').hidden = tab !== 'outline';
    G.$('gallery').hidden = tab !== 'gallery';
    G.$('library').hidden = tab !== 'library';
    if (tab === 'gallery' && doc) drawGallery();
    if (tab === 'library') { refreshLibrary(); drawLibrary(); }
    if (tab === 'outline' && doc) G.Chapters.drawOutline();
    G.$('listArea').scrollTop = 0;
  }
  function showLibraryTab() { const d = active(); if (d) G.App.openLeftPanel(); showLeftTab('library'); refreshLibrary(); }

  // ============================================================
  // 顶部菜单
  // ============================================================
  function openMenu(name, anchor) {
    const doc = active();
    const items = [];
    const add = (label, icon, shortcut, fn, extra) => items.push(Object.assign({ label, icon, shortcut, onClick: fn }, extra || {}));
    const sep = () => items.push({ separator: true });
    if (name === 'file') {
      add('新建文章', 'docPlus', 'Ctrl+N', () => G.App.newBlankDoc());
      add('打开文件…', 'folderOpen', 'Ctrl+O', () => G.Bridge.openFileDialog());
      add('粘贴 HTML 源代码…', 'code', '', () => G.App.openPasteHtmlDialog());
      sep();
      const recents = G.Bridge.getRecents() || [];
      if (recents.length) {
        items.push({ html: '<div class="menu-heading">最近打开</div>' });
        recents.slice(0, 10).forEach(r => items.push({ label: r.name, icon: 'recent', shortcut: r.dir || '', onClick: () => G.Bridge.openPath(r.path) }));
        sep();
      }
      add('保存工程', 'save', 'Ctrl+S', () => G.App.saveActive(false));
      add('另存为…', 'disk', 'Ctrl+Shift+S', () => G.App.saveActive(true));
      add('导出分享副本（仅含正文使用的图片）…', 'archive', '', () => { const d = G.App.active(); if (d) G.Bridge.exportSlimCopy(d.id); });
      sep();
      add('历史版本…', 'history', '', () => G.Versions && G.Versions.open());
      add('导出…', 'download', 'Ctrl+E', () => G.ExportUI.open());
      sep();
      add('关闭当前文章', 'x', 'Ctrl+W', () => G.App.closeDoc(doc.docId));
    } else if (name === 'edit') {
      add('撤销', 'undo', 'Ctrl+Z', () => G.App.active() && G.Model.undo(G.App.active()), { disabled: !doc.before.length });
      add('重做', 'redo', 'Ctrl+Y', () => G.App.active() && G.Model.redo(G.App.active()), { disabled: !doc.after.length });
      sep();
      add('剪切', 'eraser', 'Ctrl+X', () => document.execCommand('cut'));
      add('复制', 'copy', 'Ctrl+C', () => document.execCommand('copy'));
      add('粘贴', 'paste', 'Ctrl+V', () => document.execCommand('paste'));
      add('粘贴纯文本', 'textPlus', 'Ctrl+Shift+V', () => document.execCommand('paste'));
      sep();
      add('查找', 'search', 'Ctrl+F', () => G.Find.open(false));
      add('替换', 'replace', 'Ctrl+H', () => G.Find.open(true));
      sep();
      add('格式刷', 'brush', '', () => G.Cmd.run('formatPainter'));
      add('清除格式', 'eraser', '', () => G.Cmd.run('clearFormat'));
    } else if (name === 'insert') {
      add('正文段落', 'textPlus', '', () => G.Cmd.run('addText'));
      add('图片…', 'plusPic', '', () => G.Images.requestInsert(G.App.active(), null));
      add('从素材库插入…', 'library', '', () => showLibraryTab());
      add('表格…', 'table', '', () => G.Tables.promptCreate(doc));
      add('分割线', 'minus', '', () => G.Inspector.render() || document.querySelector('#inspector [data-cmd="addHr"]') && document.querySelector('#inspector [data-cmd="addHr"]').click());
      add('超链接…', 'link', 'Ctrl+K', () => { const b = document.querySelector('#inspector [data-cmd="link"]'); if (b) b.click(); else U.toast('请先选中一段文字'); });
      sep();
      add('新增章节', 'docPlus', '', () => G.Chapters.addAfter(doc));
      add('插入模板…', 'template', '', () => G.Templates && G.Templates.open());
    } else if (name === 'view') {
      add('可视化编辑', 'pen', '', () => G.App.setMode('edit'), { checked: doc.state.mode === 'edit' });
      add('纯阅读预览', 'eye', 'Ctrl+P', () => G.App.setMode(doc.state.mode === 'read' ? 'edit' : 'read'), { checked: doc.state.mode === 'read' });
      add('编辑 + 手机预览双栏', 'split', '', () => G.App.toggleSplit(), { checked: !!G.App.splitOn });
      add('全屏预览', 'fullscreen', '', () => G.App.toggleFullPreview());
      sep();
      add('HTML 源代码模式', 'code', '', () => G.Source && G.Source.open(), { checked: !!G.App.sourceOn });
      sep();
      add('放大预览纸张', 'zoomIn', 'Ctrl+=', () => G.App.nudgeWidth(20));
      add('缩小预览纸张', 'zoomOut', 'Ctrl+-', () => G.App.nudgeWidth(-20));
      sep();
      add('折叠 / 展开左侧栏', 'list', '', () => G.App.toggleLeft());
      add('折叠 / 展开右侧栏', 'settings', '', () => G.App.toggleRight());
      add('切换全屏窗口', 'fullscreen', 'F11', () => G.Bridge.toggleFullscreen());
    } else if (name === 'tools') {
      add('发布前检查', 'checkList', '', () => G.Check && G.Check.open());
      add('历史版本…', 'history', '', () => G.Versions && G.Versions.open());
      sep();
      add('模板管理…', 'template', '', () => G.Templates && G.Templates.open());
      add('素材库…', 'library', '', () => showLibraryTab());
      sep();
      add('AI 润色辅助…', 'sparkles', '', () => G.AI && G.AI.open());
    } else if (name === 'settings') {
      add('自动保存草稿间隔…', 'history', '', () => G.App.openSettingsDialog());
      add('默认预览宽度…', 'phone', '', () => G.App.openSettingsDialog());
      sep();
      add('检查更新…', 'refresh', '', () => G.App.checkUpdate(true));
      add('打开数据目录', 'folderOpen', '', () => { const s = G.Bridge.getSettings() || {}; if (s.dataDir) G.Bridge.openFolder(s.dataDir); });
      add('关于起源图文编辑器', 'info', '', () => G.App.showAbout());
    }
    const sub = name === 'file' && G.App.lastMenu === 'file';
    U.showMenu(anchor, items, { alignRight: name === 'file' || name === 'settings' });
    G.App.lastMenu = name;
  }

  // ============================================================
  // 事件绑定
  // ============================================================
  function bind() {
    document.addEventListener('click', e => {
      const t = e.target.closest ? e.target.closest('[data-act],[data-ltab],[data-menu],[data-lib],[data-libdel]') : null;
      if (!t) return;
      const doc = active();
      if (t.dataset.menu) { openMenu(t.dataset.menu, t); return; }
      if (t.dataset.ltab) { showLeftTab(t.dataset.ltab); return; }
      if (t.dataset.lib && t.classList.contains('lib-item')) {
        if (e.target.closest('.lib-del')) return;
        if (doc) insertLibraryItem(doc, t.dataset.lib);
        return;
      }
      const act = t.dataset.act;
      if (!act) return;
      switch (act) {
        case 'jump': if (doc) { G.App.jumpToChapter(+t.dataset.index); G.App.closePanels(); } break;
        case 'toggleChap': e.stopPropagation(); if (doc) G.Chapters.toggleCollapse(doc, +t.dataset.index); break;
        case 'chapAdd': if (doc) G.Chapters.addAfter(doc); break;
        case 'locate': {
          if (!doc) break;
          const id = t.dataset.id;
          const sel = gallerySel(doc);
          if (e.ctrlKey || e.metaKey || e.shiftKey) {
            const i = sel.indexOf(id);
            if (i >= 0) sel.splice(i, 1); else sel.push(id);
            G.Render.renderAll(doc, { keepSelection: true });
            doc.selected = sel.length ? sel[sel.length - 1] : null;
            G.Edit.markSelection(); G.Inspector.render(); drawGallery();
          } else {
            sel.length = 0;
            G.Edit.choose(doc, id);
            G.App.closePanels();
            G.App.openRightPanel();
            G.reveal(id);
          }
          break;
        }
        case 'galleryClear': if (doc) { gallerySel(doc).length = 0; drawGallery(); markGallerySelection(); } break;
        case 'galleryLayoutSingle': case 'layoutMenu': {
          if (!doc) break;
          let photos = gallerySel(doc).map(id => doc.nodes.get(id)).filter(n => n && G.isImage(n));
          if (!photos.length && doc.selected) photos = [doc.nodes.get(doc.selected)];
          if (G.Layouts) G.Layouts.openDialog(doc, photos);
          break;
        }
        case 'libAddSelection': if (doc) addSelectionToLibrary(doc); break;
        case 'libAddHtml': {
          U.prompt('添加 HTML 片段到素材库', '素材名称', '', { maxlength: 40 }).then(async name => {
            if (!name) return;
            const html = await U.prompt('添加 HTML 片段到素材库', '粘贴 HTML 片段（纯文本或简单排版，不含脚本）', '', { multiline: true, rows: 8, maxlength: 20000, yes: '保存素材' });
            if (!html || !html.trim()) return;
            const res = G.Bridge.libraryAddHtml(name.trim(), html, '模块');
            if (res && res.ok) { U.toast('已添加素材'); refreshLibrary(); } else U.toast('添加失败：' + ((res && res.error) || ''), true);
          });
          break;
        }
        case 'libRemove': e.stopPropagation(); {
          const res = G.Bridge.libraryRemove(t.dataset.id);
          if (res && res.ok !== false) { U.toast('已从素材库移除'); refreshLibrary(); }
          break;
        }
        case 'help': G.App.showHelp(); break;
        case 'closePanels': G.App.closePanels(); break;
        default: break;
      }
    });
    // 目录右键菜单
    const nav = G.$('outline');
    if (nav) nav.addEventListener('contextmenu', e => {
      const item = e.target.closest ? e.target.closest('.out-item') : null;
      if (!item) return;
      e.preventDefault();
      const doc = active(); if (!doc) return;
      const i = +item.dataset.chapItem;
      U.showMenu(item, [
        { label: '重命名章节', icon: 'pen', onClick: () => G.Chapters.command(doc, 'chapRename', i) },
        { label: '复制章节', icon: 'copy', onClick: () => G.Chapters.duplicate(doc, i) },
        { label: '上移', icon: 'up', onClick: () => G.Chapters.command(doc, 'chapMoveUp', i), disabled: i <= 0 || (doc.chapters[i - 1] && doc.chapters[i - 1].tag === 'cover') },
        { label: '下移', icon: 'down', onClick: () => G.Chapters.command(doc, 'chapMoveDown', i), disabled: i >= doc.chapters.length - 1 },
        { separator: true },
        { label: '自动更新章节编号', icon: 'sortUp', onClick: () => G.Chapters.command(doc, 'chapRenumber') },
        { label: '在该章节后新增章节', icon: 'plus', onClick: () => G.Chapters.addAfter(doc, i) },
        { separator: true },
        { label: '删除章节', icon: 'trash', onClick: () => G.Chapters.remove(doc, i) }
      ]);
      item.parentNode._ctxFor = item;
    });
  }

  G.Panels = { drawOutline: () => G.Chapters.drawOutline(), drawGallery, markGallerySelection, drawLibrary, refreshLibrary, showLeftTab, showLibraryTab, openMenu, bind, insertNodesAfterSelection, insertLibraryItem, libraryItems: () => libraryItems };
})(window.G = window.G || {});
