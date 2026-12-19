'use strict';
/* 图片组合排版：单张通栏 / 两图并排 / 三图并排 / 四宫格 / 九宫格 / 左图右文 / 左文右图，以及间距、比例、对齐调整。 */
(function (G) {
  const U = G.util, S = U.style;

  function imgStyle() { return 'display:block;width:100%;height:auto;border-radius:6px;'; }
  function isFlexRow(node) {
    if (!node || !node.style) return false;
    const st = node.style.replace(/\s+/g, '');
    return /display:flex/.test(st) && (node.kids || []).length >= 2;
  }
  /** 找到图片所在的 flex 组合容器（向上两级） */
  function layoutOf(doc, photo) {
    if (!photo) return null;
    let cur = doc.ancestors.get(photo.id);
    for (let depth = 0; depth < 4 && cur; depth++) {
      if (isFlexRow(cur)) {
        const cells = cur.kids;
        return { row: cur, cell: doc.ancestors.get(photo.id), cells };
      }
      if (cur.name) break;
      cur = doc.ancestors.get(cur.id);
    }
    return null;
  }
  function hasPhoto(cell) {
    let f = false;
    (function w(n) { if (G.isImage(n)) f = true; if (n.kids) n.kids.forEach(w); })(cell);
    return f;
  }
  function hasText(cell) {
    let f = false;
    (function w(n) { if (G.isText(n)) f = true; if (n.kids) n.kids.forEach(w); })(cell);
    return f;
  }

  function detachPhoto(doc, photo) {
    const parent = doc.ancestors.get(photo.id);
    if (!parent || !parent.kids) return;
    const i = parent.kids.indexOf(photo);
    if (i >= 0) parent.kids.splice(i, 1);
    G.Model.index(doc);
    let cur = doc.nodes.get(parent.id);
    while (cur && !cur.name) {
      if (!cur.kids || cur.kids.length === 0) {
        const p = doc.ancestors.get(cur.id);
        if (!p || !p.kids) break;
        p.kids.splice(p.kids.indexOf(cur), 1);
        G.Model.index(doc);
        cur = doc.nodes.get(p.id);
        continue;
      }
      if (cur.kids.length === 1 && isFlexRow(cur)) {
        const rem = cur.kids[0];
        const gp = doc.ancestors.get(cur.id);
        if (!gp || !gp.kids) break;
        let rep = rem;
        if (rem.kids && rem.kids.length === 1 && G.isImage(rem.kids[0])) {
          const img = rem.kids[0];
          img.style = S.setMany(img.style || '', { 'margin-left': null, 'margin-right': null });
          rep = img;
        } else if (rem.kids && rem.kids.length === 1 && !G.isImage(rem.kids[0]) && rem.style && /padding:/.test(rem.style)) {
          rep = rem.kids[0];
        }
        gp.kids.splice(gp.kids.indexOf(cur), 1, rep);
        G.Model.index(doc);
        break;
      }
      break;
    }
  }
  function nextTextAfter(doc, photo) {
    let found = false, result = null;
    doc.chapters.forEach(ch => {
      G.Model.walk(ch, n => {
        if (found || result) return;
        if (n === photo) { found = true; return; }
        if (found && G.isText(n) && n.tag !== 'td' && n.tag !== 'th') result = n;
      });
    });
    return result;
  }

  function apply(doc, kind, photos) {
    photos = (photos || []).filter(n => n && G.isImage(n) && doc.nodes.has(n.id));
    if (!photos.length) { U.toast('请先选择图片', true); return; }
    const need = { single: 1, two: 2, three: 3, grid4: 4, grid9: 9, lr: 1, rl: 1 }[kind];
    if (kind === 'two' || kind === 'three') photos = photos.slice(0, kind === 'two' ? 2 : 3);
    if (kind === 'grid4') photos = photos.slice(0, 4);
    if (kind === 'grid9') photos = photos.slice(0, 9);
    if (photos.length < need) { U.toast('「' + kindName(kind) + '」至少需要 ' + need + ' 张图片，请在左侧图片栏按住 Ctrl 多选图片后再试', true, 4200); return; }
    if (kind === 'single' && photos.length > 1) photos = [photos[0]];
    if (kind === 'lr' || kind === 'rl') photos = [photos[0]];

    const first = photos[0];
    const chapter = G.Model.chapterOf(doc, first.id);
    if (!chapter || chapter.tag === 'cover') { U.toast('题图不支持组合排版', true); return; }
    const anchorBlock = G.Model.blockFor(doc, first.id);
    let anchorIndex = chapter.kids.indexOf(anchorBlock);
    const partnerText = (kind === 'lr' || kind === 'rl') ? nextTextAfter(doc, first) : null;

    G.Model.remember(doc);
    // 先分离所有参与图片
    photos.forEach(p => detachPhoto(doc, p));
    if (partnerText && doc.nodes.has(partnerText.id)) {
      // 从原位置移除文字
      const p = doc.ancestors.get(partnerText.id);
      if (p && p.kids) {
        const i = p.kids.indexOf(partnerText);
        if (i >= 0) p.kids.splice(i, 1);
        G.Model.index(doc);
        // 清理空包装
        let cur = doc.nodes.get(p.id);
        while (cur && !cur.name && cur.kids && cur.kids.length === 0) {
          const pp = doc.ancestors.get(cur.id);
          if (!pp || !pp.kids) break;
          pp.kids.splice(pp.kids.indexOf(cur), 1);
          G.Model.index(doc);
          cur = doc.nodes.get(pp.id);
        }
      }
    }
    // 重新定位章节对象（索引可能变化）
    const ch = doc.chapters.find(c => c.id === chapter.id) || doc.chapters[0];
    const at = Math.max(0, Math.min(anchorIndex, ch.kids.length));
    const nid = () => G.Model.newNodeId(doc, 'n');

    photos.forEach(p => { p.style = imgStyle(); p.draggable = false; });

    let block;
    if (kind === 'single') {
      const list = [];
      photos.forEach(p => {
        const wrap = { id: nid(), tag: 'section', style: 'margin:22px 0 0;', kids: [p] };
        list.push(wrap);
      });
      ch.kids.splice.apply(ch.kids, [at, 0].concat(list));
    } else if (kind === 'two' || kind === 'three') {
      const gap = 6;
      const row = { id: nid(), tag: 'section', style: 'margin:24px 0 0;display:flex;align-items:center;', kids: [] };
      photos.forEach(p => {
        const cell = { id: nid(), tag: 'section', style: 'box-sizing:border-box;flex:1 1 0%;min-width:0;padding:0 ' + (gap / 2) + 'px;', kids: [p] };
        row.kids.push(cell);
      });
      ch.kids.splice(at, 0, row);
      block = row;
    } else if (kind === 'grid4' || kind === 'grid9') {
      const gap = 8;
      const wrap = kind === 'grid9' ? { id: nid(), tag: 'section', style: 'margin:22px -3px 0;display:flex;flex-wrap:wrap;', kids: [] } : { id: nid(), tag: 'section', style: 'margin:22px -4px 0;display:flex;flex-wrap:wrap;', kids: [] };
      const margin = kind === 'grid9' ? 3 : 4;
      const basis = kind === 'grid9' ? '29%' : '44%';
      photos.forEach(p => {
        const cell = { id: nid(), tag: 'section', style: 'box-sizing:border-box;flex:1 1 ' + basis + ';min-width:0;margin:0 ' + margin + 'px ' + gap + 'px;', kids: [p] };
        wrap.kids.push(cell);
      });
      ch.kids.splice(at, 0, wrap);
      block = wrap;
    } else if (kind === 'lr' || kind === 'rl') {
      const p = photos[0];
      let textNode = partnerText && doc.nodes.has(partnerText.id) ? partnerText : null;
      if (!textNode) {
        textNode = { id: nid(), tag: 'p', style: 'margin:0;font-size:15px;line-height:1.8;color:#1d1d1f;', orig: 'margin:0;font-size:15px;line-height:1.8;color:#1d1d1f;', text: '在此输入文字，与图片并排展示。' };
      }
      const imgCell = { id: nid(), tag: 'section', style: 'box-sizing:border-box;flex:1 1 0%;min-width:0;', kids: [p] };
      const txtCell = { id: nid(), tag: 'section', style: 'box-sizing:border-box;flex:1 1 0%;min-width:0;', kids: [textNode] };
      const row = { id: nid(), tag: 'section', style: 'margin:24px 0 0;display:flex;align-items:center;', kids: kind === 'lr' ? [imgCell, txtCell] : [txtCell, imgCell] };
      ch.kids.splice(at, 0, row);
      block = row;
    }
    G.Model.index(doc);
    doc.selected = first.id; doc.multi = []; doc.gallerySel = [];
    G.Render.renderAll(doc);
    G.reveal(first.id);
    G.Model.changed(doc, 'structure');
    U.toast('已应用「' + kindName(kind) + '」，可在右侧调整间距、比例与对齐');
  }

  function kindName(kind) {
    return { single: '单张通栏', two: '两张并排', three: '三张并排', grid4: '四宫格', grid9: '九宫格', lr: '左图右文', rl: '左文右图' }[kind] || kind;
  }

  function openDialog(doc, photos) {
    const count = photos.filter(p => p && G.isImage(p)).length;
    U.choose('组合排版', '<p class="tip">当前已选 ' + count + ' 张图片。选择排版方式后，图片会移动到同一位置并按方式排列，可继续在右侧调整间距、比例和对齐。</p>', [
      { value: 'single', label: '单张通栏', desc: '每张图片独占一行，宽度 100%', icon: 'photo' },
      { value: 'two', label: '两张并排', desc: '两张图片左右等宽并排', icon: 'layout2' },
      { value: 'three', label: '三张并排', desc: '三张图片一排显示', icon: 'layout3' },
      { value: 'grid4', label: '四宫格', desc: '两行两列（最多使用 4 张）', icon: 'layout4' },
      { value: 'grid9', label: '九宫格', desc: '三行三列（最多使用 9 张）', icon: 'layout9' },
      { value: 'lr', label: '左图右文', desc: '左侧图片，右侧配文字（取图片后的第一段文字）', icon: 'layoutLR' },
      { value: 'rl', label: '左文右图', desc: '左侧文字，右侧图片', icon: 'layoutRL' }
    ], { wide: true }).then(kind => { if (kind) apply(doc, kind, photos); });
  }

  // ---------------- 组合调整（间距 / 比例 / 对齐） ----------------
  function cellPadding(cell, gap) {
    // 保留方向性 padding 结构，重设间距
    let st = cell.style || '';
    if (/padding:/.test(st)) st = S.set(st, 'padding', null);
    return S.set(st, 'padding', '0 ' + (gap / 2) + 'px');
  }
  function adjust(doc, photo, opts) {
    const info = layoutOf(doc, photo);
    if (!info) return;
    const row = info.row;
    G.Model.remember(doc);
    if (opts.align) row.style = S.set(row.style || '', 'align-items', opts.align);
    const wrap = /flex-wrap\s*:\s*wrap/.test((row.style || '').replace(/\s+/g, '') || '');
    if (opts.gap != null) {
      const gap = Math.max(0, Math.min(40, +opts.gap || 0));
      row.kids.forEach(cell => {
        if (wrap) {
          let st = cell.style || '';
          st = S.set(st, 'padding', null);
          st = S.set(st, 'margin-left', (gap / 2) + 'px');
          st = S.set(st, 'margin-right', (gap / 2) + 'px');
          st = S.set(st, 'margin-bottom', gap + 'px');
          cell.style = st;
        } else {
          cell.style = cellPadding(cell, gap);
        }
      });
    }
    if (opts.ratios && opts.ratios.length) {
      row.kids.forEach((cell, i) => {
        const r = opts.ratios[i] != null ? opts.ratios[i] : 1;
        cell.style = S.set(cell.style || '', 'flex', r + ' 1 0%');
      });
    }
    G.Model.changed(doc, 'structure');
    if (G.Edit.leaf(photo.id)) G.Render.redrawLeaf(doc, photo, 'edit');
  }

  function inspectorSection(doc, n) {
    const info = layoutOf(doc, n);
    if (!info) return '';
    const row = info.row;
    const cells = row.kids;
    const gapMatch = (cells[0].style || '').match(/padding:\s*0\s+([\d.]+)px/) || (cells[0].style || '').match(/margin-left:\s*([\d.]+)px/);
    const gap = gapMatch ? Math.round(parseFloat(gapMatch[1]) * 2) : 6;
    const align = S.get(row.style || '', 'align-items') || 'flex-start';
    const flexes = cells.map(c => parseFloat(S.get(c.style || '', 'flex')) || 1);
    const g = flexes.reduce((a, b) => gcd(a, b));
    const ratioStr = flexes.map(f => Math.round(f / g)).join(':');
    const isWrap = /flex-wrap/.test(row.style || '');
    const types = {};
    cells.forEach(c => { const t = (hasPhoto(c) ? 'p' : '') + (hasText(c) ? 't' : ''); types[t] = (types[t] || 0) + 1; });
    const isLR = Object.keys(types).length === 2;
    const ratios = isWrap ? ['1:1:1:1', '1:1:1', '2:1:1', '1:2:1'] : (isLR ? ['1:1', '2:1', '1:2', '3:2', '2:3'] : ['1:1', '2:1', '1:2', '1:1:1', '2:1:1', '1:1:2']);
    let h = '<div class="block"><h3>组合排版</h3>' +
      '<div class="row"><label>间距</label><input type="number" id="layGap" min="0" max="40" value="' + gap + '" class="num-s" ' + (isWrap ? 'disabled title="宫格间距由行距控制"' : '') + '><span class="unit">px</span>' +
      '<label>对齐</label><select id="layAlign">' + [['flex-start', '顶部对齐'], ['center', '垂直居中'], ['flex-end', '底部对齐']].map(([v, t]) => '<option value="' + v + '"' + (align === v ? ' selected' : '') + '>' + t + '</option>').join('') + '</select></div>' +
      '<div class="row"><label>比例</label><select id="layRatio"><option value="">保持当前（' + ratioStr + '）</option>' + ratios.map(r => '<option value="' + r + '">' + r + '</option>').join('') + '</select>' +
      '<button class="btn outline sm" id="layRedo">' + G.icon('layout2', 14) + ' 换一种排版</button></div>' +
      '<p class="tip">组合共 ' + cells.length + ' 格。间距、比例作用于整组；点击「换一种排版」可切换为其他组合方式。</p></div>';
    return h;
  }
  function bindInspector(doc, n) {
    const p = G.$('inspector');
    if (!p) return;
    const gapEl = p.querySelector('#layGap');
    if (gapEl) gapEl.addEventListener('change', () => { adjust(doc, n, { gap: gapEl.value }); G.Inspector.render(); });
    const al = p.querySelector('#layAlign');
    if (al) al.addEventListener('change', () => { adjust(doc, n, { align: al.value }); G.Inspector.render(); });
    const ra = p.querySelector('#layRatio');
    if (ra) ra.addEventListener('change', () => {
      if (!ra.value) return;
      const ratios = ra.value.split(':').map(x => parseInt(x, 10) || 1);
      const info = layoutOf(doc, n);
      if (!info) return;
      const arr = [];
      for (let i = 0; i < info.cells.length; i++) arr.push(ratios[i] != null ? ratios[i] : 1);
      adjust(doc, n, { ratios: arr });
      G.Inspector.render();
    });
    const redo = p.querySelector('#layRedo');
    if (redo) redo.addEventListener('click', () => {
      const info = layoutOf(doc, n);
      if (!info) return;
      const photos = [];
      info.cells.forEach(c => { (function w(x) { if (G.isImage(x)) photos.push(x); if (x.kids) x.kids.forEach(w); })(c); });
      openDialog(doc, photos);
    });
  }
  function gcd(a, b) { a = Math.round(a * 10); b = Math.round(b * 10); while (b) { const t = a % b; a = b; b = t; } return a || 1; }

  G.Layouts = { apply, openDialog, layoutOf, adjust, inspectorSection, bindInspector, kindName };
})(window.G = window.G || {});
