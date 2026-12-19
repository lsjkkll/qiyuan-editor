'use strict';
/* 历史版本：手动/自动快照、对比当前、恢复、标记重要、备注、删除。 */
(function (G) {
  const U = G.util, esc = G.esc;
  const KIND = { manual: '手动保存', auto: '自动快照', save: '保存时快照', close: '关闭前快照', restore: '恢复前快照', import: '导入时快照' };

  function doc() { return G.App.active(); }

  /** 文档内容签名：使用完整模型序列化（标题、全局 CSS、全部节点的文字/图片引用/样式/表格属性），
   *  因此换图、改颜色、改标题、改表格、改章节样式等都会被视为新版本。 */
  function fullSig(doc) { try { return G.Model.serialize(doc); } catch (e) { return ''; } }

  /** 创建历史快照。snapshot 为实际写入的内容（保存工程时由写队列记录）；未提供时取当前文档序列化。 */
  function create(doc, kind, note, silent, snapshot) {
    if (!doc) return null;
    const content = snapshot || G.Model.serialize(doc);
    // 保存时快照：内容与上一次快照完全相同则不重复生成（比较的是实际写入磁盘的内容，而非此刻编辑区状态）
    if (kind === 'save' && doc._lastVersionSig === content) return null;
    const meta = G.Bridge.createVersion(doc.id, content, kind || 'manual', note || '');
    if (meta && meta.id) {
      doc._lastVersionSig = content;
      if (!silent) U.toast('已保存为历史版本');
      return meta;
    }
    if (!silent) U.toast('保存历史版本失败', true);
    return null;
  }

  /** 关闭/切换文档前：内容与上次版本不同则自动快照 */
  function autoSnapshotBeforeClose(doc) {
    if (!doc) return;
    try {
      if (doc.dirty && doc._lastVersionSig !== fullSig(doc) && (doc.chapters || []).length) create(doc, 'close', '关闭前自动快照', true);
    } catch (e) { console.warn('auto snapshot failed', e); }
  }
  /** 保存工程成功后自动快照（仅在内容变化时）；snapshot 为本次实际写入的内容快照 */
  function onSaved(doc, snapshot) {
    if (!doc) return;
    try {
      const content = snapshot || fullSig(doc);
      if (doc._lastVersionSig !== content) create(doc, 'save', '保存工程时自动快照', true, content);
    } catch (e) { }
  }
  function onImported(doc) {
    if (!doc) return;
    try { create(doc, 'import', '导入完成时的初始版本', true); } catch (e) { }
  }

  function flatten(d) {
    const lines = [];
    const visit = (n) => {
      if (G.isImage(n)) { lines.push('〔图片〕' + (n.alt || n.missingName || '')); return; }
      if (G.isText(n)) {
        const t = G.Runs.plain(G.Runs.runsOf(n));
        t.split('\n').forEach(x => lines.push(x));
        return;
      }
      (n.kids || []).forEach(visit);
    };
    (d.chapters || []).forEach(ch => { if (ch.tag === 'cover') (ch.kids || []).forEach(visit); else visit(ch); });
    return lines.join('\n');
  }
  function countImgs(d) {
    let c = 0;
    (d.chapters || []).forEach(ch => G.Model.walk(ch, n => { if (G.isImage(n)) c++; }));
    return c;
  }

  // ---------- 版本对比 ----------
  function compare(ver, verDoc) {
    const cur = doc();
    if (!cur) return;
    const oldText = flatten(verDoc.doc), newText = flatten(cur);
    const r = G.Diff.diffHtml(oldText, newText);
    const oldImgs = countImgs(verDoc.doc), newImgs = countImgs(cur);
    const meta = verDoc.meta || ver;
    U.modal({
      title: '版本对比 · ' + (meta.timeText || '') + ' → 当前编辑内容', xwide: true, className: 'diff-modal',
      html: '<div class="diff-sum"><span class="pill del">删除 ' + r.dels + ' 行</span><span class="pill ins">新增 ' + r.adds + ' 行</span><span class="pill">图片 ' + oldImgs + ' → ' + newImgs + '</span><span class="pill">标题：「' + esc((verDoc.doc.title || '').slice(0, 30)) + '」 → 「' + esc((cur.title || '').slice(0, 30)) + '」</span></div>' +
        (r.dels === 0 && r.adds === 0 && (verDoc.doc.title || '') === (cur.title || '') ? '<div class="empty-tip"><p>文字内容与标题完全一致。</p></div>' : '<div class="diff-body">' + r.html + '</div>') +
        '<p class="tip">红色删除线为旧版本中删除的内容，绿色为当前新增的内容；未着色的段落未发生变化。</p>',
      buttons: [
        { label: '关闭', cls: 'outline' },
        { label: '恢复为此版本', cls: 'primary', onClick: () => { setTimeout(() => restore(ver, verDoc), 120); } }
      ]
    });
  }

  // ---------- 恢复 ----------
  async function restore(ver, verDoc) {
    const cur = doc();
    if (!cur || !verDoc || !verDoc.doc) return;
    const ok = await U.confirm('恢复历史版本', '<p>将把当前文章恢复为 <b>' + esc((verDoc.meta && verDoc.meta.timeText) || ver.timeText || '所选版本') + '</b> 的内容。</p><p class="tip">恢复前会自动把当前内容保存为一个「恢复前快照」版本；恢复后仍可用 Ctrl+Z 撤销或再次从历史版本恢复。</p>', '恢复此版本');
    if (!ok) return;
    create(cur, 'restore', '恢复历史版本前的自动快照', true);
    try {
      G.Model.remember(cur);
      const m = verDoc.doc;
      cur.title = m.title || cur.title || '';
      cur.exportCss = m.exportCss || '';
      if (m.bodyStyle !== undefined) cur.bodyStyle = m.bodyStyle; else delete cur.bodyStyle;
      cur.chapters = G.copy(m.chapters || []);
      cur.selected = null; cur.multi = []; cur.collapsed = {};
      cur.styleRefs = new Map();
      (function rec(n) { if (n && n.orig !== undefined) cur.styleRefs.set(n.id, n.orig); if (n && n.kids) n.kids.forEach(rec); })({ kids: cur.chapters });
      G.Render.renderAll(cur);
      G.Model.changed(cur, 'structure');
      G.Chrome.updateTitle();
      U.toast('已恢复为所选历史版本（Ctrl+Z 可撤销）');
    } catch (e) { U.toast('恢复失败：' + e.message, true); }
  }

  // ---------- 对话框 ----------
  function open() {
    const cur = doc();
    if (!cur) { U.toast('请先打开或新建一篇文章', true); return; }
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(open)) return;
    let list = [], filter = 'all';
    const api = U.modal({
      title: '历史版本 · ' + G.App.shortTitleOf(cur), wide: true, className: 'ver-modal',
      html: '<div class="loading">正在读取…</div>',
      buttons: [{ label: '关闭', cls: 'outline' }]
    });
    function load() { list = G.Bridge.listVersions(cur.id) || []; render(); }
    function render() {
      const shown = list.filter(v => filter === 'all' || (filter === 'mark' ? v.marked : v.kind !== 'manual'));
      let html = '<div class="ver-top">' +
        '<button class="btn primary sm" id="verCreate">' + G.icon('plus', 14) + ' 将当前内容保存为新版本</button>' +
        '<div class="ver-filter">' +
        [['all', '全部'], ['manual', '手动保存'], ['auto', '自动快照'], ['mark', '重要版本']].map(([k, t]) => '<button class="chk-chip' + (filter === k ? ' on' : '') + '" data-vf="' + k + '">' + t + '</button>').join('') +
        '</div><span class="ver-hint">共 ' + list.length + ' 个版本，按时间倒序</span></div>';
      if (!shown.length) {
        html += '<div class="empty-tip big">' + G.icon('history', 36) + '<p>' + (list.length ? '该筛选条件下没有版本。' : '还没有历史版本。<br>导入文章、保存工程、关闭文章时会自动创建快照；也可以随时手动保存重要版本，之后可对比差异或一键恢复。') + '</p></div>';
      } else {
        html += '<div class="ver-list">' + shown.map((v, i) => {
          const idx = list.indexOf(v);
          return '<div class="ver-item' + (v.marked ? ' marked' : '') + '">' +
            '<div class="ver-ico ' + esc(v.kind || 'manual') + '">' + G.icon(v.kind === 'manual' ? 'flag' : 'history', 17) + '</div>' +
            '<div class="ver-main"><div class="ver-line1"><b>' + esc(v.timeText || '') + '</b><span class="ver-kind">' + esc(KIND[v.kind] || v.kind || '版本') + '</span>' + (v.marked ? '<span class="ver-star">' + G.icon('star', 12) + ' 重要</span>' : '') + '<span class="ver-meta">' + (v.chars || 0) + ' 字 · ' + (v.images || 0) + ' 图' + (v.size ? ' · ' + G.formatSize(v.size) : '') + '</span></div>' +
            '<div class="ver-note">' + (v.note ? esc(v.note) : '<span class="muted">（无备注）</span>') + '</div></div>' +
            '<div class="ver-acts">' +
            '<button class="btn outline sm" data-vcmp="' + idx + '" title="与当前编辑内容逐段对比">' + G.icon('compare', 13) + ' 对比</button>' +
            '<button class="btn outline sm" data-vrest="' + idx + '" title="把文章恢复为此版本">' + G.icon('restore', 13) + ' 恢复</button>' +
            '<button class="btn outline sm' + (v.marked ? ' on' : '') + '" data-vmark="' + idx + '" title="标记 / 取消重要">' + G.icon('star', 13) + '</button>' +
            '<button class="btn outline sm" data-vnote="' + idx + '" title="编辑备注">' + G.icon('pen', 13) + '</button>' +
            '<button class="btn outline sm danger-txt" data-vdel="' + idx + '" title="删除该版本">' + G.icon('trash', 13) + '</button>' +
            '</div></div>';
        }).join('') + '</div>';
      }
      api.body.innerHTML = html;
      api.body.querySelector('#verCreate').addEventListener('click', async () => {
        const note = await U.prompt('保存为新版本', '版本备注（可选）', '', { maxlength: 80, yes: '保存版本' });
        if (note == null) return;
        if (create(cur, 'manual', note.trim(), false)) load();
      });
      api.body.querySelectorAll('[data-vf]').forEach(b => b.addEventListener('click', () => { filter = b.dataset.vf; render(); }));
      api.body.querySelectorAll('[data-vcmp]').forEach(b => b.addEventListener('click', () => {
        const v = list[+b.dataset.vcmp];
        const vd = G.Bridge.readVersion(cur.id, v.id);
        if (vd && vd.doc) { api.close(); compare(v, vd); } else U.toast('读取版本失败', true);
      }));
      api.body.querySelectorAll('[data-vrest]').forEach(b => b.addEventListener('click', () => {
        const v = list[+b.dataset.vrest];
        const vd = G.Bridge.readVersion(cur.id, v.id);
        if (vd && vd.doc) { api.close(); restore(v, vd); } else U.toast('读取版本失败', true);
      }));
      api.body.querySelectorAll('[data-vmark]').forEach(b => b.addEventListener('click', () => {
        const v = list[+b.dataset.vmark];
        const r = G.Bridge.updateVersionNote(cur.id, v.id, v.marked ? '0' : '1', v.note || '');
        if (r !== false) { v.marked = !v.marked; render(); }
      }));
      api.body.querySelectorAll('[data-vnote]').forEach(b => b.addEventListener('click', async () => {
        const v = list[+b.dataset.vnote];
        const note = await U.prompt('版本备注', '备注（例如：发给老师审阅的版本）', v.note || '', { maxlength: 80 });
        if (note == null) return;
        const r = G.Bridge.updateVersionNote(cur.id, v.id, v.marked ? '1' : '0', note.trim());
        if (r !== false) { v.note = note.trim(); render(); }
      }));
      api.body.querySelectorAll('[data-vdel]').forEach(b => b.addEventListener('click', async () => {
        const v = list[+b.dataset.vdel];
        const ok = await U.confirm('删除历史版本', '<p>确定删除 ' + esc(v.timeText || '') + ' 的版本吗？此操作不可撤销。</p>', '删除', true);
        if (!ok) return;
        const r = G.Bridge.deleteVersion(cur.id, v.id);
        if (r !== false) { U.toast('已删除版本'); load(); }
      }));
    }
    load();
  }

  G.Versions = { open, create, compare, restore, autoSnapshotBeforeClose, onSaved, onImported, flatten };
})(window.G = window.G || {});
