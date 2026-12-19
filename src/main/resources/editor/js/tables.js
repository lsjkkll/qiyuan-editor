'use strict';
/* 表格编辑：增删行列、合并拆分、表头、列宽、边框/背景、整行排序、Excel/CSV 粘贴与导入。 */
(function (G) {
  const U = G.util, S = U.style;
  const TH_STYLE = 'font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f1f6fc;border-bottom:1px solid #bdd5f1;box-sizing:border-box;padding:10px 7px;line-height:1.55;text-align:left;';
  const TD_STYLE = 'font-size:15px;font-weight:400;color:#1d1d1f;background-color:#fff;border-bottom:1px solid #dfe4ec;box-sizing:border-box;padding:10px 7px;line-height:1.55;text-align:left;';
  const TABLE_STYLE = 'width:100%;border-collapse:collapse;table-layout:fixed;font-family:-apple-system,BlinkMacSystemFont,Microsoft YaHei,sans-serif;';

  function active() { return G.App.active(); }
  function isCell(n) { return !!n && (n.tag === 'td' || n.tag === 'th'); }
  function nattr(n, k) { return n && n.attrs && n.attrs[k] != null ? String(n.attrs[k]) : ''; }
  function setNattr(n, k, v) { if (!n) return; if (!n.attrs) n.attrs = {}; if (v == null || v === '') delete n.attrs[k]; else n.attrs[k] = String(v); if (!Object.keys(n.attrs).length) delete n.attrs; }

  function tableOf(doc, n) {
    let cur = n;
    while (cur) {
      if (cur.tag === 'table') return cur;
      cur = doc.ancestors.get(cur.id);
    }
    return null;
  }
  /** 行列表：[{tr, section, isHeader}] */
  function rowsOf(table) {
    const out = [];
    (table.kids || []).forEach(k => {
      if (k.tag === 'tr') out.push({ tr: k, section: null, isHeader: false });
      else if (['thead', 'tbody', 'tfoot'].indexOf(k.tag) >= 0) (k.kids || []).forEach(r => { if (r.tag === 'tr') out.push({ tr: r, section: k, isHeader: k.tag === 'thead' }); });
    });
    return out;
  }
  function cellAt(tr, idx) { return (tr.kids || [])[idx] || null; }
  function cellPos(doc, cell) {
    const tr = doc.ancestors.get(cell.id);
    if (!tr || tr.tag !== 'tr') return null;
    const section = doc.ancestors.get(tr.id);
    const table = tableOf(doc, cell);
    const rows = rowsOf(table);
    const ri = rows.findIndex(r => r.tr === tr);
    const ci = (tr.kids || []).indexOf(cell);
    return { table, tr, section, rows, rowIndex: ri, cellIndex: ci, isHeader: section && section.tag === 'thead' };
  }
  function maxCols(table) {
    let m = 0;
    rowsOf(table).forEach(r => { let c = 0; (r.tr.kids || []).forEach(cell => { c += parseInt((nattr(cell, 'colspan') || '1'), 10) || 1; }); if (c > m) m = c; });
    return m;
  }
  function newId(doc) { return G.Model.newNodeId(doc, 'n'); }
  function newCell(doc, tag, style, text) {
    const c = { id: newId(doc), tag: tag, style: style || (tag === 'th' ? TH_STYLE : TD_STYLE), orig: style || (tag === 'th' ? TH_STYLE : TD_STYLE), text: text == null ? '' : text };
    return c;
  }
  function newRow(doc, cells) {
    return { id: newId(doc), tag: 'tr', style: '', kids: cells };
  }
  function ensureBody(table) {
    let body = (table.kids || []).find(k => k.tag === 'tbody');
    if (!body) {
      body = { id: 'tb-' + Math.random().toString(36).slice(2), tag: 'tbody', style: '', kids: [] };
      const firstTr = (table.kids || []).findIndex(k => k.tag === 'tr');
      if (firstTr >= 0) {
        // 把散落的 tr 收进 tbody
        const loose = (table.kids || []).filter(k => k.tag === 'tr');
        table.kids = table.kids.filter(k => k.tag !== 'tr');
        body.kids = loose;
      }
      table.kids.push(body);
    }
    return body;
  }
  function findSectionFor(doc, pos, wantBelow) {
    // 在表头下方插入 → tbody 开头
    if (pos.section && pos.section.tag === 'thead' && wantBelow) return { parent: ensureBody(pos.table), index: 0 };
    if (pos.section) return { parent: pos.section, index: pos.section.kids.indexOf(pos.tr) + (wantBelow ? 1 : 0) };
    return { parent: ensureBody(pos.table), index: 0 };
  }

  function rerender(doc, selectId) {
    if (selectId !== undefined) doc.selected = selectId;
    doc.multi = [];
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
  }

  // ---------------- 行列增删 ----------------
  function addRow(doc, cell, below) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    G.Model.remember(doc);
    const cells = (pos.tr.kids || []).map(c => newCell(doc, (pos.isHeader || (pos.section && pos.section.tag === 'thead')) ? 'th' : 'td', c.style, ''));
    const row = newRow(doc, cells);
    const target = findSectionFor(doc, pos, below);
    target.parent.kids.splice(target.index, 0, row);
    rerender(doc, row.kids[0].id);
  }
  function delRow(doc, cell) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    const total = pos.rows.length;
    if (total <= 1) { U.toast('表格至少保留一行'); return; }
    G.Model.remember(doc);
    if (pos.section) {
      const i = pos.section.kids.indexOf(pos.tr);
      if (i >= 0) pos.section.kids.splice(i, 1);
      if (!pos.section.kids.length && (pos.table.kids || []).length > 1) pos.table.kids.splice(pos.table.kids.indexOf(pos.section), 1);
    }
    const next = pos.rows[Math.min(pos.rowIndex, pos.rows.length - 1)];
    rerender(doc, next && next.tr.kids && next.tr.kids[0] ? next.tr.kids[0].id : null);
  }
  function addCol(doc, cell, right) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    G.Model.remember(doc);
    const col = pos.cellIndex + (right ? 1 : 0);
    let newCellNode = null;
    pos.rows.forEach(r => {
      const ref = r.tr.kids[Math.min(pos.cellIndex, r.tr.kids.length - 1)];
      const tag = (r.isHeader || r.tr.kids.length && r.tr.kids[0].tag === 'th') ? 'th' : 'td';
      const c = newCell(doc, tag, ref ? ref.style : null, '');
      const at = Math.max(0, Math.min(col, r.tr.kids.length));
      r.tr.kids.splice(at, 0, c);
      if (r.tr === pos.tr) newCellNode = c;
    });
    rerender(doc, newCellNode ? newCellNode.id : cell.id);
  }
  function delCol(doc, cell) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    const cols = maxCols(pos.table);
    if (cols <= 1) { U.toast('表格至少保留一列'); return; }
    G.Model.remember(doc);
    pos.rows.forEach(r => { if (r.tr.kids.length > 1) r.tr.kids.splice(Math.min(pos.cellIndex, r.tr.kids.length - 1), 1); });
    const next = pos.tr.kids[Math.min(pos.cellIndex, pos.tr.kids.length - 1)];
    rerender(doc, next ? next.id : null);
  }

  // ---------------- 合并 / 拆分 ----------------
  function mergeRight(doc, cell) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    const next = pos.tr.kids[pos.cellIndex + 1];
    if (!next) { U.toast('右侧没有可合并的单元格'); return; }
    G.Model.remember(doc);
    const cs = (parseInt((nattr(cell, 'colspan') || '1'), 10) || 1) + (parseInt((nattr(next, 'colspan') || '1'), 10) || 1);
    const a = G.Runs.runsOf(cell), b = G.Runs.runsOf(next);
    const merged = a.concat((G.Runs.plain(a) && G.Runs.plain(b)) ? [{ text: '\n' }] : [], b);
    G.Runs.setRuns(cell, merged);
    setNattr(cell, 'colspan', cs > 1 ? String(cs) : null);
    pos.tr.kids.splice(pos.cellIndex + 1, 1);
    rerender(doc, cell.id);
  }
  function mergeDown(doc, cell) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    const nextRow = pos.rows[pos.rowIndex + 1];
    if (!nextRow || nextRow.tr === pos.rows[0].tr && nextRow.isHeader && !pos.isHeader) { U.toast('下方没有可合并的单元格'); return; }
    const below = cellAt(nextRow.tr, pos.cellIndex);
    if (!below) { U.toast('下方没有可合并的单元格'); return; }
    G.Model.remember(doc);
    const rs = (parseInt((nattr(cell, 'rowspan') || '1'), 10) || 1) + (parseInt((nattr(below, 'rowspan') || '1'), 10) || 1);
    const a = G.Runs.runsOf(cell), b = G.Runs.runsOf(below);
    G.Runs.setRuns(cell, a.concat([{ text: '\n' }], b));
    setNattr(cell, 'rowspan', rs > 1 ? String(rs) : null);
    nextRow.tr.kids.splice(pos.cellIndex, 1);
    if (!nextRow.tr.kids.length) {
      const sec = nextRow.section;
      if (sec) { sec.kids.splice(sec.kids.indexOf(nextRow.tr), 1); if (!sec.kids.length) pos.table.kids.splice(pos.table.kids.indexOf(sec), 1); }
    }
    rerender(doc, cell.id);
  }
  function splitCell(doc, cell) {
    const cs = parseInt((nattr(cell, 'colspan') || '1'), 10) || 1;
    const rs = parseInt((nattr(cell, 'rowspan') || '1'), 10) || 1;
    if (cs <= 1 && rs <= 1) { U.toast('当前单元格未合并，无需拆分'); return; }
    const pos = cellPos(doc, cell);
    if (!pos) return;
    G.Model.remember(doc);
    setNattr(cell, 'colspan', null); setNattr(cell, 'rowspan', null);
    for (let i = 1; i < cs; i++) pos.tr.kids.splice(pos.cellIndex + i, 0, newCell(doc, cell.tag, cell.style, ''));
    for (let r = 1; r < rs; r++) {
      const row = pos.rows[pos.rowIndex + r];
      if (!row) break;
      for (let i = 0; i < cs; i++) row.tr.kids.splice(Math.min(pos.cellIndex + i, row.tr.kids.length), 0, newCell(doc, cell.tag, cell.style, ''));
    }
    rerender(doc, cell.id);
  }

  // ---------------- 表头 ----------------
  function toggleHeader(doc, cell) {
    const table = tableOf(doc, cell);
    if (!table) return;
    G.Model.remember(doc);
    const thead = (table.kids || []).find(k => k.tag === 'thead');
    if (thead) {
      // 取消表头：thead → tbody，th → td
      const body = ensureBody(table);
      thead.kids.forEach(r => { (r.kids || []).forEach(c => { if (c.tag === 'th') { c.tag = 'td'; c.style = S.set(c.style || '', 'font-weight', '400'); c.orig = c.style; } }); });
      const list = thead.kids.splice(0);
      const ti = table.kids.indexOf(thead);
      table.kids.splice(ti, 1);
      const bi = table.kids.indexOf(body);
      body.kids.unshift.apply(body.kids, list);
    } else {
      const body = ensureBody(table);
      const first = body.kids.shift();
      if (!first) return;
      (first.kids || []).forEach(c => { if (c.tag === 'td') { c.tag = 'th'; c.style = S.setMany(c.style || '', { 'font-weight': '600', 'color': '#0a6cd6', 'background-color': '#f1f6fc' }); c.orig = c.style; } });
      const head = { id: newId(doc), tag: 'thead', style: '', kids: [first] };
      table.kids.splice(table.kids.indexOf(body), 0, head);
    }
    rerender(doc, cell.id);
  }

  // ---------------- 颜色 / 列宽 ----------------
  function eachCell(table, fn) { rowsOf(table).forEach(r => (r.tr.kids || []).forEach((c, i) => fn(c, r, i))); }
  function replaceBorderColor(cell, color) {
    const cur = S.get(cell.style || '', 'border-bottom');
    if (cur) {
      const next = cur.replace(/(#[0-9a-fA-F]{3,8}|rgba?\([^)]*\)|[a-zA-Z]+)\s*$/, color);
      cell.style = S.set(cell.style || '', 'border-bottom', next);
    } else cell.style = S.set(cell.style || '', 'border-bottom', '1px solid ' + color);
  }
  function setBorderColor(doc, cell, color) {
    const table = tableOf(doc, cell);
    if (!table || !color) return;
    G.Model.remember(doc);
    eachCell(table, c => replaceBorderColor(c, color));
    rerender(doc, cell.id);
  }
  function setHeaderBg(doc, cell, color) {
    const table = tableOf(doc, cell);
    if (!table) return;
    G.Model.remember(doc);
    rowsOf(table).forEach(r => { if (r.isHeader) (r.tr.kids || []).forEach(c => { c.style = S.set(c.style || '', 'background-color', color || ''); }); });
    rerender(doc, cell.id);
  }
  function setRowBg(doc, cell, color) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    G.Model.remember(doc);
    (pos.tr.kids || []).forEach(c => { c.style = S.set(c.style || '', 'background-color', color || ''); });
    rerender(doc, cell.id);
  }
  function setCellTextAlign(doc, cell, align) {
    const pos = cellPos(doc, cell);
    if (!pos) return;
    G.Model.remember(doc);
    (pos.tr.kids || []).forEach(c => { c.style = S.set(c.style || '', 'text-align', align || 'left'); });
    rerender(doc, cell.id);
  }
  function setColWidthPct(doc, cell, pct) {
    const table = tableOf(doc, cell);
    const pos = cellPos(doc, cell);
    if (!table || !pos) return;
    pct = Math.max(5, Math.min(95, Math.round(pct)));
    G.Model.remember(doc);
    const colsN = Math.max(maxCols(table), pos.cellIndex + 1);
    let cg = (table.kids || []).find(k => k.tag === 'colgroup');
    if (!cg) {
      cg = { id: newId(doc), tag: 'colgroup', style: '', kids: [] };
      for (let i = 0; i < colsN; i++) cg.kids.push({ id: newId(doc), tag: 'col', style: '' });
      table.kids.unshift(cg);
      table.style = S.set(table.style || '', 'table-layout', 'fixed');
    }
    while (cg.kids.length < colsN) cg.kids.push({ id: newId(doc), tag: 'col', style: '' });
    // 当前列设为 pct，其余列均分剩余（保持总和 100%）
    const rest = 100 - pct;
    const others = cg.kids.length - 1;
    cg.kids.forEach((col, i) => {
      const w = i === pos.cellIndex ? pct : (others > 0 ? Math.round(rest / others) : 100);
      col.style = 'width:' + w + '%;';
    });
    // 清除单元格上的 width，避免与 colgroup 冲突
    eachCell(table, c => { c.style = S.remove(c.style || '', ['width']); });
    rerender(doc, cell.id);
  }

  // ---------------- 排序（整行保持对应） ----------------
  function numOf(s) {
    const m = String(s || '').replace(/,/g, '').match(/-?\d+(\.\d+)?/);
    return m ? parseFloat(m[0]) : NaN;
  }
  function sortRows(doc, cell, colIndex, dir) {
    const table = tableOf(doc, cell);
    if (!table) return;
    const pos = cellPos(doc, cell);
    let body = (table.kids || []).find(k => k.tag === 'tbody');
    if (!body) {
      // 无 tbody：取最后一个 section 或全部非表头行
      const rows = rowsOf(table).filter(r => !r.isHeader);
      if (rows.length < 2) { U.toast('没有足够的数据行可排序'); return; }
      body = ensureBody(table);
    }
    if (body.kids.length < 2) { U.toast('没有足够的数据行可排序'); return; }
    G.Model.remember(doc);
    const rows = body.kids.slice();
    const key = (tr) => {
      let ci = 0, cellNode = null;
      for (const c of (tr.kids || [])) { const span = parseInt((nattr(c, 'colspan') || '1'), 10) || 1; if (colIndex >= ci && colIndex < ci + span) { cellNode = c; break; } ci += span; }
      return cellNode ? G.Runs.plain(G.Runs.runsOf(cellNode)).trim() : '';
    };
    const decorated = rows.map((tr, i) => ({ tr, i, key: key(tr), num: numOf(key(tr)) }));
    decorated.sort((a, b) => {
      let cmp;
      const an = a.num, bn = b.num;
      if (!isNaN(an) && !isNaN(bn)) cmp = an - bn;
      else if (!isNaN(an)) cmp = -1; else if (!isNaN(bn)) cmp = 1;
      else cmp = a.key.localeCompare(b.key, 'zh-CN', { numeric: true });
      if (cmp === 0) cmp = a.i - b.i;
      return dir === 'desc' ? -cmp : cmp;
    });
    body.kids = decorated.map(d => d.tr);
    U.toast('已按第 ' + (colIndex + 1) + ' 列' + (dir === 'desc' ? '降序' : '升序') + '排列，整行数据保持对应。');
    rerender(doc, cell.id);
  }

  // ---------------- 粘贴 TSV / 导入 ----------------
  function clearAndSetText(cell, text) {
    delete cell.runs;
    cell.text = String(text == null ? '' : text).replace(/\r/g, '').trim();
  }
  function pasteTSV(doc, cellNode, tsv) {
    const pos = cellPos(doc, cellNode);
    if (!pos) return false;
    const lines = String(tsv).replace(/\r\n?/g, '\n').replace(/\n+$/, '').split('\n');
    if (lines.length === 1 && lines[0].indexOf('\t') < 0) return false;
    const grid = lines.map(l => l.split('\t'));
    if (grid.length === 1 && grid[0].length === 1 && grid[0][0].trim() === '') return false;
    G.Model.remember(doc);
    const table = pos.table;
    const body = ensureBody(table);
    // 定位起始单元格所在行在 body 中的位置
    let startRowIdx = body.kids.indexOf(pos.tr);
    if (startRowIdx < 0) {
      // 当前在表头：数据从 tbody 起始、列从当前列开始
      startRowIdx = 0;
    }
    const startCol = pos.cellIndex;
    let caretId = cellNode.id;
    for (let r = 0; r < grid.length; r++) {
      const ri = startRowIdx + r;
      while (body.kids.length <= ri) {
        const refRow = body.kids[body.kids.length - 1];
        const refCells = refRow ? refRow.kids : (pos.tr.kids || []);
        body.kids.push(newRow(doc, refCells.map(c => newCell(doc, c.tag === 'th' ? 'td' : c.tag || 'td', c.style, ''))));
      }
      const tr = body.kids[ri];
      const rowData = grid[r];
      for (let c = 0; c < rowData.length; c++) {
        const ci = startCol + c;
        while (tr.kids.length <= ci) {
          const ref = tr.kids[tr.kids.length - 1] || pos.tr.kids[pos.tr.kids.length - 1];
          tr.kids.push(newCell(doc, 'td', ref ? ref.style : TD_STYLE, ''));
        }
        clearAndSetText(tr.kids[ci], rowData[c]);
        if (r === 0 && c === 0) caretId = tr.kids[ci].id;
      }
    }
    doc.selected = caretId;
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已粘贴 ' + grid.length + ' 行 × ' + Math.max.apply(null, grid.map(g => g.length)) + ' 列数据');
    return true;
  }

  async function importTableData(doc, table) {
    const res = G.Bridge.readTableFile();
    if (!res) return;
    if (res.canceled) return;
    if (!res.ok) { U.toast('导入失败：' + (res.error || '未知错误'), true, 4500); return; }
    const rows = res.rows || [];
    if (!rows.length) { U.toast('文件中没有数据', true); return; }
    const cols = Math.max.apply(null, rows.map(r => r.length));
    if (cols < 1) { U.toast('文件中没有数据', true); return; }
    const ok = await U.confirm('导入表格数据', '<p>文件：' + U.esc(res.name || '') + '</p><p>共 ' + rows.length + ' 行 × ' + cols + ' 列。将替换当前表格的内容，第一行作为表头。</p><p class="tip">此操作可用 Ctrl + Z 撤销。</p>', '替换当前表格');
    if (!ok) return;
    // 模板样式：取现有表头/数据单元格样式
    const existing = rowsOf(table);
    let thStyle = TH_STYLE, tdStyle = TD_STYLE;
    existing.forEach(r => (r.tr.kids || []).forEach(c => { if (c.tag === 'th' && !thStyle.manual) thStyle = c.style || TH_STYLE; if (c.tag === 'td') tdStyle = c.style || TD_STYLE; }));
    G.Model.remember(doc);
    const headRow = newRow(doc, []);
    for (let c = 0; c < cols; c++) headRow.kids.push(newCell(doc, 'th', thStyle, rows[0][c] == null ? '' : rows[0][c]));
    const thead = { id: newId(doc), tag: 'thead', style: '', kids: [headRow] };
    const body = { id: newId(doc), tag: 'tbody', style: '', kids: [] };
    for (let r = 1; r < rows.length; r++) {
      const tr = newRow(doc, []);
      for (let c = 0; c < cols; c++) tr.kids.push(newCell(doc, 'td', tdStyle, rows[r][c] == null ? '' : rows[r][c]));
      body.kids.push(tr);
    }
    table.kids = [thead, body];
    if (table.attrs) delete table.attrs.colgroup;
    doc.selected = headRow.kids[0] ? headRow.kids[0].id : null;
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已导入 ' + rows.length + ' 行 × ' + cols + ' 列');
  }

  // ---------------- 创建 / 删除表格 ----------------
  function createTable(doc, rows, cols) {
    rows = Math.max(1, Math.min(40, rows | 0));
    cols = Math.max(1, Math.min(10, cols | 0));
    const table = { id: newId(doc), tag: 'table', style: TABLE_STYLE, kids: [] };
    const headRow = newRow(doc, []);
    for (let c = 0; c < cols; c++) headRow.kids.push(newCell(doc, 'th', TH_STYLE, c === 0 ? '标题一' : '标题' + (c + 1)));
    table.kids.push({ id: newId(doc), tag: 'thead', style: '', kids: [headRow] });
    const body = { id: newId(doc), tag: 'tbody', style: '', kids: [] };
    for (let r = 0; r < rows; r++) {
      const tr = newRow(doc, []);
      for (let c = 0; c < cols; c++) tr.kids.push(newCell(doc, 'td', TD_STYLE, '内容'));
      body.kids.push(tr);
    }
    table.kids.push(body);
    G.Model.remember(doc);
    const place = G.Cmd.placement(doc);
    const cellRef = (doc.chapters[place.i] && doc.chapters[place.i].tag === 'cover') ? null : doc.selected;
    // 与图片一致：用独立 section 包裹，margin 22px 0
    const wrap = { id: newId(doc), tag: 'section', style: 'margin:22px 0 0;', kids: [table] };
    place.ctx.kids = place.ctx.kids || [];
    place.ctx.kids.splice(Math.max(0, Math.min(place.at, place.ctx.kids.length)), 0, wrap);
    doc.selected = headRow.kids[0].id;
    doc.multi = [];
    G.Render.renderAll(doc);
    G.reveal(doc.selected);
    G.Model.changed(doc, 'structure');
    U.toast('已插入 ' + rows + ' 行 × ' + cols + ' 列的空表格，可直接点击单元格输入');
  }
  function deleteTable(doc, cell) {
    const table = tableOf(doc, cell);
    if (!table) return;
    G.Model.remember(doc);
    const chapter = G.Model.chapterOf(doc, table.id);
    if (chapter) {
      const block = G.Model.blockFor(doc, table.id);
      const i = chapter.kids.indexOf(block);
      if (i >= 0) chapter.kids.splice(i, 1);
      if (block !== table && block.kids && block.kids.length === 1 && block.kids[0] === table) { /* 整个包装块移除 */ }
    }
    doc.selected = null;
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    U.toast('表格已删除，可用 Ctrl + Z 撤销。');
  }

  function command(doc, name, arg) {
    const n = doc.nodes.get(doc.selected);
    if (!n) return false;
    if (name === 'tableCreate') { G.Tables.promptCreate(doc); return true; }
    if (!isCell(n) && !['table', 'tr', 'thead', 'tbody'].includes(n.tag)) return false;
    const cell = isCell(n) ? n : null;
    if (!cell && !['tableCreate'].includes(name)) {
      // 选中的是表格容器本身
      const table = n.tag === 'table' ? n : tableOf(doc, n);
      if (!table || !(n.tag === 'table')) return false;
      if (name === 'tableDelete') { G.Model.remember(doc); const ch = G.Model.chapterOf(doc, table.id); const b = G.Model.blockFor(doc, table.id); ch.kids.splice(ch.kids.indexOf(b), 1); doc.selected = null; G.Render.renderAll(doc); G.Model.changed(doc, 'structure'); return true; }
      return false;
    }
    switch (name) {
      case 'tableAddRowAbove': addRow(doc, cell, false); return true;
      case 'tableAddRowBelow': addRow(doc, cell, true); return true;
      case 'tableDelRow': delRow(doc, cell); return true;
      case 'tableAddColLeft': addCol(doc, cell, false); return true;
      case 'tableAddColRight': addCol(doc, cell, true); return true;
      case 'tableDelCol': delCol(doc, cell); return true;
      case 'tableMergeRight': mergeRight(doc, cell); return true;
      case 'tableMergeDown': mergeDown(doc, cell); return true;
      case 'tableSplitCell': splitCell(doc, cell); return true;
      case 'tableToggleHeader': toggleHeader(doc, cell); return true;
      case 'tableDelete': deleteTable(doc, cell); return true;
      case 'tableImport': importTableData(doc, tableOf(doc, cell)); return true;
      case 'tableSort': if (arg && typeof arg === 'object') sortRows(doc, cell, arg.col | 0, arg.dir === 'desc' ? 'desc' : 'asc'); return true;
      default: return false;
    }
  }

  function promptCreate(doc) {
    U.modal({
      title: '插入表格',
      html: '<div class="row"><label>行数（不含表头）</label><input type="number" id="tblRows" min="1" max="40" value="3"></div>' +
        '<div class="row"><label>列数</label><input type="number" id="tblCols" min="1" max="10" value="2"></div>' +
        '<p class="tip">表格默认带有表头行，可自适应手机宽度；插入后点击单元格即可编辑，支持从 Excel 复制后直接粘贴。</p>',
      buttons: [{ label: '取消', cls: 'outline' }, { label: '插入表格', cls: 'primary', onClick: (api) => {
          const r = +(api.body.querySelector('#tblRows').value) || 3, c = +(api.body.querySelector('#tblCols').value) || 2;
          createTable(doc, r, c);
        } }]
    });
  }

  G.Tables = { command, pasteTSV, rowsOf, tableOf, cellPos, maxCols, sortRows, promptCreate, createTable, TH_STYLE, TD_STYLE, TABLE_STYLE, isCell, cellAt, setColWidthPct, setCellTextAlign, setRowBg, setBorderColor, setHeaderBg };
})(window.G = window.G || {});
