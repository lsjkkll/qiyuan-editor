'use strict';
/* 章节管理与文章目录：动态识别标题/编号、重命名、排序、复制、折叠、删除、自动编号。 */
(function (G) {
  const U = G.util, R = G.Runs;

  function active() { return G.App.active(); }
  function firstTextLeaf(n) {
    if (!n) return null;
    if (G.isText(n)) return n;
    if (G.isImage(n)) return null;
    for (const k of (n.kids || [])) { const r = firstTextLeaf(k); if (r) return r; }
    return null;
  }
  const NUM_RE = /^\s*0?(\d{1,2})\s*([—–\-·.、:：])\s*([\s\S]+)$/;
  const NUM_SPACE_RE = /^\s*0(\d)\s+([\s\S]+)$/;

  function headingText(ch) {
    if (!ch || ch.tag === 'cover') return '';
    if (G.isText(ch)) return R.plain(R.runsOf(ch)).trim();
    if (ch.kids && ch.kids.length && G.isText(ch.kids[0])) return R.plain(R.runsOf(ch.kids[0])).trim();
    return '';
  }
  /** 目录显示信息：{num, label, icon} */
  function display(ch, i) {
    if (ch.tag === 'cover') return { num: '', label: ch.name || '题图', icon: 'photo' };
    const name = (ch.name || '').trim();
    const ht = headingText(ch);
    let num = '', label = name, icon = '';
    const m = NUM_RE.exec(ht) || NUM_SPACE_RE.exec(ht);
    if (m) {
      num = ('0' + parseInt(m[1], 10)).slice(-2);
      label = name || m[3].trim();
    } else {
      const nm = /^(\d{1,2})\s*[—–\-·.、:：]\s*(.+)$/.exec(name);
      if (nm) { num = ('0' + parseInt(nm[1], 10)).slice(-2); label = nm[2].trim(); }
    }
    if (!num) {
      if (/导语|前言|引言|序言/.test(label)) icon = 'intro';
      else if (/合影|鸣谢|致谢|感谢/.test(label)) icon = 'users';
      else if (/结语|结束|尾声|后记/.test(label)) icon = 'flag';
      else if (/关注|扫码|二维码/.test(label)) icon = 'qr';
      else if (/编辑|审核|署名|校对/.test(label)) icon = 'pen';
      else icon = 'doc';
    }
    return { num, label: label || ('第' + (i + 1) + '节'), icon };
  }

  async function renameChapter(doc, i, newName) {
    const ch = doc.chapters[i];
    if (!ch || !newName || !newName.trim()) return;
    newName = newName.trim();
    const old = ch.name || '';
    if (newName === old) return;
    G.Model.remember(doc);
    ch.name = newName;
    if (ch.tag !== 'cover') {
      const head = firstTextLeaf(ch);
      if (head) {
        const text = R.plain(R.runsOf(head)).trim();
        const m = NUM_RE.exec(text);
        if (m && (m[3].trim() === old || m[3].trim() === newName || m[3].trim() === labelOf(old))) {
          setText(head, m[1] + m[2] + newName, true);
        } else if (text === old || text === newName) {
          setText(head, newName, true);
        }
      }
    }
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
  }
  function labelOf(name) {
    const nm = /^(\d{1,2})\s*[—–\-·.、:：]\s*(.+)$/.exec(name || '');
    return nm ? nm[2].trim() : (name || '');
  }
  function setText(leaf, text, keepPrefixStyle) {
    const runs = R.runsOf(leaf);
    if (runs.length === 1 && !runs[0].style && !runs[0].href) { leaf.text = text; return; }
    // 保留整体第一段样式，替换文字
    R.setRuns(leaf, [{ text: text, style: runs[0].style, href: runs[0].href }]);
  }

  function renumber(doc) {
    let n = 0, changed = false;
    doc.chapters.forEach(ch => {
      if (ch.tag === 'cover') return;
      const head = firstTextLeaf(ch);
      if (!head) return;
      const text = R.plain(R.runsOf(head));
      let m = NUM_RE.exec(text);
      if (m) {
        n++;
        const nn = ('0' + n).slice(-2);
        if (m[1] !== nn) {
          setText(head, text.replace(NUM_RE, (s, a, sep, rest) => nn + sep + rest.trim()));
          changed = true;
        }
        return;
      }
      m = NUM_SPACE_RE.exec(text);
      if (m) {
        n++;
        const nn = ('0' + n).slice(-2);
        if ('0' + m[1] !== nn) { setText(head, text.replace(NUM_SPACE_RE, (s, a, rest) => nn + ' ' + rest.trim())); changed = true; }
      }
    });
    return changed;
  }

  function newChapterNode(doc) {
    const titleP = { id: G.Model.newNodeId(doc, 'n'), tag: 'p', style: 'margin:0 0 14px;font-size:24px;line-height:1.3;font-weight:700;color:#1d1d1f;', orig: 'margin:0 0 14px;font-size:24px;line-height:1.3;font-weight:700;color:#1d1d1f;', text: '新章节' };
    const bodyP = { id: G.Model.newNodeId(doc, 'n'), tag: 'p', style: (doc.bodyStyle || 'margin:0 0 20px;font-size:16px;line-height:1.8;text-indent:2em;color:#1d1d1f;'), text: '' };
    bodyP.orig = bodyP.style;
    return { id: G.Model.newNodeId(doc, 'ch'), tag: 'section', name: '新章节', style: 'padding:30px 20px;', kids: [titleP, bodyP] };
  }
  function addAfter(doc, index) {
    index = index == null ? (G.App.activeChapter != null ? G.App.activeChapter : doc.chapters.length - 1) : index;
    if (index < 0) index = doc.chapters.length - 1;
    const ch = newChapterNode(doc);
    G.Model.remember(doc);
    doc.chapters.splice(index + 1, 0, ch);
    const head = ch.kids[0];
    doc.selected = head.id; doc.multi = [];
    G.Render.renderAll(doc);
    G.reveal(head.id);
    G.Edit.focusLeaf(doc, head, 0, R.runsLen(R.runsOf(head)));
    G.Model.changed(doc, 'structure');
    U.toast('已新增章节，可直接输入标题；在左侧目录中可重命名或拖动排序');
  }
  function newIdMap() { return G.uid('n'); }
  function deepCopyChapter(doc, ch) {
    const cp = G.copy(ch);
    G.Model.walk(cp, n => { n.id = G.Model.newNodeId(doc, 'n'); });
    if (cp.name) cp.name = cp.name.replace(/（副本\s*\d*）$/, '') + '（副本）';
    return cp;
  }
  function duplicate(doc, index) {
    const ch = doc.chapters[index];
    if (!ch) return;
    G.Model.remember(doc);
    const cp = deepCopyChapter(doc, ch);
    doc.chapters.splice(index + 1, 0, cp);
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已复制章节「' + (ch.name || '') + '」');
  }
  async function remove(doc, index) {
    const ch = doc.chapters[index];
    if (!ch) return;
    if (doc.chapters.length <= 1) { U.toast('至少保留一个章节'); return; }
    const ok = await U.confirm('删除章节', '<p>将删除章节「' + U.esc(ch.name || '') + '」及其中的全部内容。</p><p class="tip">此操作可以用 Ctrl + Z 撤销。</p>', '删除章节', true);
    if (!ok) return;
    G.Model.remember(doc);
    doc.chapters.splice(index, 1);
    if (doc.chapters[0] && doc.chapters[0].tag !== 'cover' && doc.chapters[0].name === '题图') { /* 保留 */ }
    doc.selected = null; doc.multi = [];
    G.Render.renderAll(doc);
    renumber(doc);
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('章节已删除，可用 Ctrl + Z 撤销');
  }
  function move(doc, from, to, opts) {
    opts = opts || {};
    if (from === to || from < 0 || to < 0 || from >= doc.chapters.length || to >= doc.chapters.length) return;
    if (doc.chapters[from].tag === 'cover') { U.toast('题图固定在文章开头，不能移动'); return; }
    if (doc.chapters[to].tag === 'cover') to = 1;
    if (to >= doc.chapters.length) to = doc.chapters.length - 1;
    if (from === to) return;
    if (!opts.noRemember) G.Model.remember(doc);
    const ch = doc.chapters.splice(from, 1)[0];
    doc.chapters.splice(to, 0, ch);
    if (opts.renumber !== false) renumber(doc);
    G.Render.renderAll(doc);
    if (opts.selectIndex != null) G.App.activeChapter = opts.selectIndex;
    G.Model.changed(doc, 'structure');
  }
  function toggleCollapse(doc, index) {
    const ch = doc.chapters[index];
    if (!ch) return;
    doc.collapsed[ch.id] = !doc.collapsed[ch.id];
    G.Render.renderAll(doc);
    G.Panels.drawOutline();
  }

  // ---------------- 目录渲染 ----------------
  function drawOutline() {
    const doc = active();
    const nav = G.$('outline');
    if (!doc || !nav) return;
    const items = doc.chapters.map((ch, i) => {
      const d = display(ch, i);
      const lead = d.num ? '<i class="num">' + d.num + '</i>' : '<i>' + G.icon(d.icon, 16) + '</i>';
      const collapsed = !!doc.collapsed[ch.id];
      const canCollapse = ch.tag !== 'cover' && (ch.kids || []).length > 0;
      const active = G.App.activeChapter === i;
      const hr = i > 0 && isBreakBefore(doc, i) ? '<hr>' : '';
      return hr + '<div class="out-item' + (active ? ' active' : '') + (collapsed ? ' collapsed' : '') + '" data-chap-item="' + i + '" draggable="' + (ch.tag !== 'cover') + '">' +
        '<button class="out-jump" data-act="jump" data-index="' + i + '" title="' + U.esc(d.label) + '"' + (ch.tag === 'cover' ? ' data-nodrag="1"' : '') + '>' + lead + '<span>' + U.esc(d.label) + '</span>' +
        (d.num ? '<small>' + U.esc(labelOf(ch.name || '') || '') + '</small>' : '') + '</button>' +
        '<button class="out-fold" data-act="toggleChap" data-index="' + i + '" title="' + (collapsed ? '展开章节' : '折叠章节') + '"' + (canCollapse ? '' : ' disabled') + '><i>' + G.icon(collapsed ? 'chevRight' : 'chevDown', 13) + '</i></button>' +
        '</div>';
    }).join('');
    nav.innerHTML = items + '<div class="out-actions"><button class="btn outline" data-act="chapAdd" title="在当前章节后新增章节">' + G.icon('plus', 15) + ' 新增章节</button></div>';
    markOutline();
  }
  function isBreakBefore(doc, i) {
    const ch = doc.chapters[i];
    const d = display(ch, i);
    const prev = doc.chapters[i - 1];
    const pd = prev ? display(prev, i - 1) : null;
    return (d.num && (!pd || !pd.num)) || (d.icon && ['users', 'flag', 'qr', 'pen'].indexOf(d.icon) >= 0);
  }
  function markOutline() {
    const nav = G.$('outline');
    if (!nav) return;
    nav.querySelectorAll('.out-item').forEach(el => {
      const i = +el.dataset.chapItem;
      el.classList.toggle('active', i === G.App.activeChapter);
    });
  }

  let dragFrom = null;
  function bind() {
    const nav = G.$('outline');
    if (!nav) return;
    nav.addEventListener('dragstart', e => {
      const item = e.target.closest ? e.target.closest('.out-item') : null;
      if (!item || item.getAttribute('draggable') !== 'true') return;
      dragFrom = +item.dataset.chapItem;
      e.dataTransfer.effectAllowed = 'move';
      e.dataTransfer.setData('text/plain', 'genesis-chap');
      item.classList.add('dragging');
    });
    nav.addEventListener('dragend', e => {
      nav.querySelectorAll('.out-item').forEach(el => el.classList.remove('dragging', 'drag-over'));
      dragFrom = null;
    });
    nav.addEventListener('dragover', e => {
      if (dragFrom == null) return;
      const item = e.target.closest ? e.target.closest('.out-item') : null;
      if (!item) return;
      e.preventDefault();
      nav.querySelectorAll('.out-item').forEach(el => el.classList.remove('drag-over'));
      item.classList.add('drag-over');
    });
    nav.addEventListener('drop', e => {
      if (dragFrom == null) return;
      e.preventDefault();
      const doc = active();
      const item = e.target.closest ? e.target.closest('.out-item') : null;
      const to = item ? +item.dataset.chapItem : doc.chapters.length - 1;
      const from = dragFrom; dragFrom = null;
      nav.querySelectorAll('.out-item').forEach(el => el.classList.remove('dragging', 'drag-over'));
      if (doc && from !== to) {
        const r = e.target.getBoundingClientRect ? item.getBoundingClientRect() : null;
        let target = to;
        if (r && e.clientY > r.top + r.height / 2 && to < doc.chapters.length - 1) target = to + 1 <= from ? to : to;
        move(doc, from, target, { selectIndex: target });
        U.toast('章节顺序已更新' + (hasNumbering(doc) ? '，编号已自动调整' : ''));
      }
    });
  }
  function hasNumbering(doc) {
    return doc.chapters.some(ch => ch.tag !== 'cover' && NUM_RE.test(headingText(ch)));
  }

  // ---------------- 命令 ----------------
  function command(doc, name, arg) {
    switch (name) {
      case 'chapAdd': addAfter(doc, arg == null ? undefined : arg); return true;
      case 'chapAddAfter': addAfter(doc, arg == null ? undefined : arg); return true;
      case 'chapRename': {
        const i = typeof arg === 'number' ? arg : (G.App.activeChapter || 0);
        const ch = doc.chapters[i];
        if (!ch) return true;
        U.prompt('重命名章节', '章节名称', ch.name || '', { maxlength: 40 }).then(v => { if (v != null && v.trim()) renameChapter(doc, i, v); });
        return true;
      }
      case 'chapDuplicate': duplicate(doc, typeof arg === 'number' ? arg : (G.App.activeChapter || 0)); return true;
      case 'chapDelete': {
        const i = typeof arg === 'number' ? arg : (G.App.activeChapter || 0);
        remove(doc, i); return true;
      }
      case 'chapMoveUp': {
        const i = typeof arg === 'number' ? arg : (G.App.activeChapter || 0);
        if (doc.chapters[i] && doc.chapters[i].tag === 'cover') return true;
        if (i - 1 >= 0 && doc.chapters[i - 1].tag === 'cover') { U.toast('题图固定在开头'); return true; }
        move(doc, i, i - 1, { selectIndex: i - 1 }); return true;
      }
      case 'chapMoveDown': {
        const i = typeof arg === 'number' ? arg : (G.App.activeChapter || 0);
        if (i + 1 < doc.chapters.length) move(doc, i, i + 1, { selectIndex: i + 1 });
        return true;
      }
      case 'chapToggleCollapse': toggleCollapse(doc, typeof arg === 'number' ? arg : (G.App.activeChapter || 0)); return true;
      case 'chapRenumber': {
        G.Model.remember(doc);
        const any = renumber(doc);
        G.Render.renderAll(doc);
        if (any) G.Model.changed(doc, 'structure');
        U.toast(any ? '已按顺序自动更新章节编号' : '没有需要更新的编号（标题需形如「01 — 标题」）');
        return true;
      }
      default: return false;
    }
  }

  G.Chapters = { display, renameChapter, renumber, addAfter, duplicate, remove, move, toggleCollapse, drawOutline, markOutline, bind, command, headingText, hasNumbering, firstTextLeaf, labelOf, newChapterNode, deepCopyChapter };
})(window.G = window.G || {});
