'use strict';
/* 右侧属性面板：随选中内容切换（文稿 / 段落文字 / 图片 / 表格 / 批量）。 */
(function (G) {
  const U = G.util, S = U.style, R = G.Runs, esc = G.esc;
  const panel = () => G.$('inspector');
  const docTitle = () => G.$('panelTitle');

  const FONTS = [
    ['', '默认（继承）'],
    ["-apple-system,BlinkMacSystemFont,'PingFang SC','Hiragino Sans GB','Microsoft YaHei','Helvetica Neue',Arial,sans-serif", '系统默认字体'],
    ["-apple-system,BlinkMacSystemFont,Microsoft YaHei,sans-serif", '表格默认字体'],
    ["'Microsoft YaHei',sans-serif", '微软雅黑'],
    ["SimSun,'Songti SC',serif", '宋体'],
    ["SimHei,'Heiti SC',sans-serif", '黑体'],
    ["KaiTi,'Kaiti SC',serif", '楷体'],
    ["FangSong,'STFangsong',serif", '仿宋'],
    ["'PingFang SC','Microsoft YaHei',sans-serif", '苹方 / 雅黑'],
    ["'Source Han Sans SC','Noto Sans SC','Microsoft YaHei',sans-serif", '思源黑体'],
    ['Georgia,serif', 'Georgia'],
    ["'Times New Roman',serif", 'Times New Roman'],
    ['Arial,sans-serif', 'Arial']
  ];
  const COLORS = ['1d1d1f', '5b6470', '0a6cd6', '15467c', 'b43e35', 'ffffff'];
  const HIGHLIGHTS = ['', 'fff3bf', 'd8ecff', 'ffe0e0', 'd9f2e3'];
  const BORDER_COLORS = ['#dfe4ec', '#bdd5f1', '#0a6cd6', '#1d1d1f', '#f1f6fc', '#f2f5fa'];
  const ALIGNS = [['left', 'aleft', '左对齐'], ['center', 'acenter', '居中'], ['right', 'aright', '右对齐'], ['justify', 'ajustify', '两端对齐']];

  function sec(h, s) { return '<div class="block">' + (h ? '<h3>' + h + '</h3>' : '') + s + '</div>'; }
  function row(s) { return '<div class="row">' + s + '</div>'; }
  function btn(cmd, ic, txt, cls, title, data, disabled) {
    const s = title || txt || cmd;
    return '<button data-cmd="' + cmd + '" class="btn ' + (cls || 'outline') + '" title="' + esc(s) + '" aria-label="' + esc(s) + '" ' + (data || '') + (disabled ? ' disabled' : '') + '>' + (ic ? G.icon(ic) : '') + (txt || '') + '</button>';
  }
  function swatch(cmd, color, active, title) {
    return '<button data-cmd="' + cmd + '" data-value="' + color + '" class="swatch' + (active ? ' on' : '') + '" title="' + esc(title || color) + '" style="background:' + (color || 'transparent') + (color ? '' : ';border-style:dashed') + '"></button>';
  }
  function hexColor(v, fallback) {
    if (!v) return fallback || '';
    const m = String(v).match(/#([0-9a-fA-F]{6})\b/);
    if (m) return m[1].toLowerCase();
    const m3 = String(v).match(/#([0-9a-fA-F]{3})\b/);
    if (m3) return m3[1].split('').map(c => c + c).join('').toLowerCase();
    const rgb = String(v).match(/rgba?\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)/);
    if (rgb) return [1, 2, 3].map(i => (+rgb[i]).toString(16).padStart(2, '0')).join('');
    return fallback || '';
  }
  function leaf(n) { return G.Edit.leaf(n.id); }
  function computed(n, prop) {
    const el = leaf(n);
    if (!el) return '';
    try { return getComputedStyle(el)[prop] || ''; } catch (e) { return ''; }
  }
  function num(v) { const f = parseFloat(v); return isNaN(f) ? '' : String(Math.round(f * 100) / 100); }
  function setPanel(title, html) {
    const p = panel();
    docTitle().textContent = title;
    p.innerHTML = html;
    p.scrollTop = 0;
    G.$('rootBtn').hidden = title === '文稿设置';
  }
  function on(id, ev, fn) { const el = panel().querySelector('#' + id); if (el) el.addEventListener(ev, fn); return el; }

  // ============================================================
  // 文稿设置
  // ============================================================
  function renderDoc(doc) {
    const stats = G.Render.wordCount(doc);
    const path = (doc.meta && doc.meta.filePath) || '';
    const html =
      sec('网页标题', '<textarea id="docTitle" aria-label="网页标题" rows="3" maxlength="180">' + esc(doc.title || '') + '</textarea><p class="tip">用于导出的网页标题和工程名称。题图上的文字是图片的一部分，可点击题图整张替换。</p>') +
      sec('文章信息',
        '<div class="kv"><span>章节</span><b>' + doc.chapters.length + '</b></div>' +
        '<div class="kv"><span>正文字数</span><b>' + stats.toLocaleString('zh-CN') + '</b></div>' +
        '<div class="kv"><span>图片</span><b>' + doc.photos.length + '</b></div>' +
        '<div class="kv"><span>工程文件</span><b class="kv-path" title="' + esc(path) + '">' + esc(path ? path.split(/[\\/]/).pop() : '尚未保存') + '</b></div>') +
      sec('检查与整理',
        row(btn('checkArticle', 'checkList', '发布前检查', 'outline grow', '', '', false)) +
        row(btn('openVersions', 'history', '历史版本', 'outline grow') + btn('openTemplates', 'template', '模板', 'outline grow')) +
        row(btn('exportDialog', 'download', '导出…', 'outline grow') + btn('manageLibrary', 'library', '素材库', 'outline grow'))) +
      sec('开始编辑',
        guide('pointer', '点击正文或表格', '直接改字，段落沿用原来的排版。拖选一段文字后，可只给选中的文字加粗、变色或改字号。') +
        guide('photo', '点击图片', '可替换、裁剪、调整宽度或移除。打开左侧图片栏，拖动缩略图即可交换位置。') +
        guide('save', '保存工程', '按 Ctrl + S 保存 .geditor 工程文件；编辑时约 1 秒后自动保存草稿，异常关闭可恢复。')) +
      sec('快捷键',
        keys('撤销 / 重做', 'Ctrl Z / Y') + keys('加粗 / 斜体 / 下划线', 'Ctrl B / I / U') + keys('查找 / 替换', 'Ctrl F / H') + keys('段内换行', 'Shift Enter') + keys('纯文本粘贴', 'Ctrl Shift V') + keys('保存 / 另存为', 'Ctrl S / Ctrl Shift S') + keys('退出预览 / 取消选中', 'Esc'));
    setPanel('文稿设置', html);
    const t = on('docTitle', 'input', () => {
      doc.title = t.value;
      G.Chrome.updateTitle();
      G.Model.changed(doc, 'meta');
    });
  }
  function guide(ic, head, txt) { return '<div class="guide"><i>' + G.icon(ic, 18) + '</i><div><b>' + head + '</b><p class="tip">' + txt + '</p></div></div>'; }
  function keys(t, k) { return '<div class="keyrow"><span>' + t + '</span><kbd>' + k + '</kbd></div>'; }

  // ============================================================
  // 文字 / 段落设置
  // ============================================================
  function runAt(n, pos) {
    const runs = R.runsOf(n);
    let acc = 0;
    for (const r of runs) {
      const len = (r.text || '').length;
      if (pos >= acc && pos <= acc + len) return r;
      acc += len;
    }
    return runs.length ? runs[runs.length - 1] : { text: '' };
  }
  function textState(doc, n) {
    const st = n.style || '';
    const cur = doc.cursorText && doc.cursorText.id === n.id && !doc.cursorText.collapsed ? doc.cursorText : null;
    const rp = cur ? R.props(runAt(n, cur.start)) : null;
    const blk = {
      bold: G.Cmd.boldWeight(st), italic: /italic|oblique/.test(S.get(st, 'font-style')),
      underline: /underline/.test(S.get(st, 'text-decoration')), strike: /line-through/.test(S.get(st, 'text-decoration')),
      color: hexColor(S.get(st, 'color'), ''), bg: hexColor(S.get(st, 'background-color'), ''),
      size: parseInt(S.get(st, 'font-size')) || 16, family: S.get(st, 'font-family') || '', spacing: S.get(st, 'letter-spacing') || '',
      link: ''
    };
    if (cur) {
      return {
        inline: true, selLen: cur.end - cur.start,
        bold: rp.bold, italic: rp.italic, underline: rp.underline, strike: rp.strike,
        color: hexColor(rp.color, '') || blk.color, bg: hexColor(rp.bg, ''), size: parseInt(rp.size) || blk.size,
        family: rp.family || '', spacing: rp.spacing || '', link: rp.href || ''
      };
    }
    return Object.assign({ inline: false }, blk);
  }
  function fontOptions(sel) {
    let found = false;
    let html = FONTS.map(([v, label]) => { const on = normFont(v) === normFont(sel); if (on) found = true; return '<option value="' + esc(v) + '"' + (on ? ' selected' : '') + '>' + esc(label) + '</option>'; }).join('');
    if (!found && sel) {
      // 未收录的字体栈：显示友好的短标签，完整值放在 title 提示中，避免下拉框里出现过长原始 CSS
      const raw = String(sel).replace(/["']/g, '');
      const label = raw.length > 22 ? raw.slice(0, 21) + '…' : raw;
      html += '<option value="' + esc(sel) + '" selected>' + esc(label) + '</option>';
    }
    return html;
  }
  function normFont(v) { return String(v || '').replace(/["']/g, '').replace(/\s+/g, '').toLowerCase(); }

  function swatchesRow(cmd, list, current, withCustom) {
    const cur = (current || '').toLowerCase();
    let h = list.map(c => c === '' ? swatch(cmd, '', !cur, '无') : swatch(cmd, '#' + c, cur === c, '#' + c)).join('');
    h += '<span class="space"></span>';
    if (withCustom) h += '<input type="color" aria-label="自定义颜色" title="自定义颜色" id="custom_' + cmd + '" value="#' + (cur || '1d1d1f') + '">';
    return h;
  }

  function renderText(doc, n) {
    const cell = n.tag === 'td' || n.tag === 'th';
    const st = textState(doc, n);
    const style = n.style || '';
    const isPainter = doc.painter && doc.painter.active;
    const title = cell ? '表格文字' : (n.tag === 'p' ? '段落设置' : '文字设置');
    const elapsed = '';
    let html = '';
    html += sec('文字' + (st.inline ? '（局部：已选 ' + st.selLen + ' 字）' : ''),
      row('<label>字体</label><select id="fontFamily" class="grow" title="' + esc(st.family || '默认（继承）') + '">' + fontOptions(st.family) + '</select>' + '<label>字号</label><input id="fontSize" type="number" min="8" max="96" step="1" value="' + (st.size || 16) + '" class="num-s">') +
      row('<div class="toolrow">' +
        btn('bold', 'bold', '', 'icon' + (st.bold ? ' active' : ''), '加粗 (Ctrl+B)', 'id="btnBold"') +
        btn('italic', 'italic', '', 'icon' + (st.italic ? ' active' : ''), '斜体 (Ctrl+I)') +
        btn('underline', 'underline', '', 'icon' + (st.underline ? ' active' : ''), '下划线 (Ctrl+U)') +
        btn('strike', 'strike', '', 'icon' + (st.strike ? ' active' : ''), '删除线') +
        '<div class="divider"></div>' +
        btn('link', 'link', '超链接', 'outline sm' + (st.link ? ' active' : ''), '设置超链接 (Ctrl+K)') +
        (st.link ? btn('unlink', 'unlink', '', 'icon', '移除链接') : '') +
      '</div>') +
      row('<label>颜色</label>' + swatchesRow('color', COLORS, st.color, true)) +
      row('<label>高亮</label>' + swatchesRow('bgcolor', HIGHLIGHTS, st.bg, true)) +
      row('<label>字间距</label><input id="letterSpacing" type="number" min="-2" max="20" step="0.5" value="' + (parseFloat(st.spacing) || '') + '" placeholder="0" class="num-s"><span class="unit">px</span>' +
        '<span class="space"></span>' + btn('clearFormat', 'eraser', '清除格式', 'outline sm') + btn('formatPainter', 'brush', isPainter ? '格式刷中…' : '格式刷', 'outline sm' + (isPainter ? ' active' : ''))) +
      '<p class="tip">' + (st.inline ? '当前有文字被选中：加粗、颜色、字号等只作用于选中的文字，不影响同段其他文字。' : '未选中文字时，以上样式作用于整段；用鼠标拖选部分文字后再设置，可只改选中的文字。') + '</p>');

    if (!cell) {
      const align = S.get(style, 'text-align') || 'left';
      const curLH = computed(n, 'lineHeight'), curFS = computed(n, 'fontSize');
      let lhVal = S.get(style, 'line-height') || '';
      let lhNum = lhVal ? parseFloat(lhVal) : (curLH && curFS ? Math.round((parseFloat(curLH) / parseFloat(curFS)) * 100) / 100 : '');
      const lhOpts = ['', 1.2, 1.4, 1.5, 1.6, 1.75, 1.8, 2, 2.2, 2.4];
      let lhSel = '<option value="">默认</option>' + lhOpts.filter(x => x !== '').map(x => '<option value="' + x + '"' + (Math.abs(x - (lhNum || 0)) < 0.03 ? ' selected' : '') + '>' + x + '</option>').join('');
      const mt = num(computed(n, 'marginTop')), mb = num(computed(n, 'marginBottom'));
      const pl = num(computed(n, 'paddingLeft')), pr = num(computed(n, 'paddingRight'));
      const indent = S.get(style, 'text-indent') === '2em' || Math.abs(parseFloat(computed(n, 'textIndent')) - 2 * (parseFloat(curFS) || 16)) < 2;
      html += sec('段落排版',
        row('<div class="toolrow">' + ALIGNS.map(([v, ic, t]) => btn('align', ic, '', 'icon' + (align === v ? ' active' : ''), t, 'data-value="' + v + '"')).join('') + '</div>' +
          '<span class="space"></span>' + btn('indentFirst', '', '首行缩进', 'outline sm' + (indent ? ' active' : ''), '首行缩进两字')) +
        row('<label>行高</label><select id="lineHeight">' + lhSel + '</select><label>首行</label><input id="textIndentPx" type="number" min="0" max="120" step="1" value="' + num(computed(n, 'textIndent')) + '" class="num-s" title="首行缩进像素"><span class="unit">px</span>') +
        row('<label>左缩进</label><input id="indentLeft" type="number" min="0" max="200" value="' + pl + '" class="num-s"><label>右缩进</label><input id="indentRight" type="number" min="0" max="200" value="' + pr + '" class="num-s">') +
        row('<label>段前距</label><input id="marginTop" type="number" min="0" max="200" value="' + mt + '" class="num-s"><label>段后距</label><input id="marginBottom" type="number" min="0" max="200" value="' + mb + '" class="num-s">' +
          '<span class="space"></span>' + btn('styleReset', 'reset', '重置', 'outline sm', '恢复导入时的原始样式')));

      html += sec('内容位置',
        row(btn('moveUp', 'up', '上移', 'outline grow') + btn('moveDown', 'down', '下移', 'outline grow')) +
        row(btn('mergePrev', 'merge', '合并到上段', 'outline grow') + btn('mergeNext', 'split', '与下段合并', 'outline grow')));

      html += sec('在下方插入',
        row(btn('addText', 'textPlus', '段落', 'outline grow') + btn('addImageAfter', 'plusPic', '图片', 'outline grow') + btn('tableCreate', 'table', '表格', 'outline grow')) +
        row(btn('addHr', 'minus', '插入分割线', 'outline grow') + btn('addTextBefore', 'textPlus', '在上方插入段落', 'outline grow')) +
        '<p class="tip">按 Enter 在光标处分段，按 Shift + Enter 在段内换行；删除段落可用下方按钮。</p>');

      html += sec('', btn('removeNode', 'trash', '删除此段', 'outline danger full'));
    } else {
      html += sec('', btn('tableDelete', 'trash', '删除整个表格', 'outline danger full'));
    }
    setPanel(title, html);

    // ---- 事件 ----
    const onChange = (id, fn) => { const el = on(id, 'change', () => fn(el.value)); return el; };
    onChange('fontFamily', v => G.Cmd.run('fontFamily', v));
    onChange('fontSize', v => { const px = parseInt(v); if (px >= 8 && px <= 96) G.Cmd.run('fontSize', px); });
    onChange('letterSpacing', v => G.Cmd.run('letterSpacing', v === '' ? '' : v));
    ['custom_color', 'custom_bgcolor'].forEach(id => {
      const el = on(id, 'change', () => G.Cmd.run(id === 'custom_color' ? 'color' : 'bgcolor', el.value));
    });
    if (!cell) {
      onChange('lineHeight', v => G.Cmd.run('lineHeight', v));
      onChange('textIndentPx', v => { const px = +v || 0; const d = G.App.active(); G.Cmd.applyBlock(d, G.Cmd.paraTargets(d), { 'text-indent': px + 'px' }); });
      onChange('indentLeft', v => G.Cmd.run('indentLeft', v === '' ? '' : v));
      onChange('indentRight', v => G.Cmd.run('indentRight', v === '' ? '' : v));
      onChange('marginTop', v => G.Cmd.run('marginTop', v === '' ? '' : v));
      onChange('marginBottom', v => G.Cmd.run('marginBottom', v === '' ? '' : v));
    }
    // 字体下拉即时应用
    const fs = panel().querySelector('#fontFamily');
    if (fs) fs.addEventListener('change', () => G.Cmd.run('fontFamily', fs.value));
  }

  /** 仅刷新内联按钮激活态（选区变化时调用，避免整面板重建） */
  function updateInlineButtons() {
    const doc = G.App.active();
    if (!doc) return;
    const n = doc.nodes.get(doc.selected);
    if (!n || !G.isText(n)) return;
    const st = textState(doc, n);
    const p = panel();
    const b = p.querySelector('#btnBold');
    if (b) b.classList.toggle('active', !!st.bold);
    const it = p.querySelector('[data-cmd="italic"]'); if (it) it.classList.toggle('active', !!st.italic);
    const un = p.querySelector('[data-cmd="underline"]'); if (un) un.classList.toggle('active', !!st.underline);
    const sk = p.querySelector('[data-cmd="strike"]'); if (sk) sk.classList.toggle('active', !!st.strike);
  }

  // ============================================================
  // 批量设置（多选）
  // ============================================================
  function renderMulti(doc) {
    const ids = doc.multi || [];
    const nodes = ids.map(id => doc.nodes.get(id)).filter(Boolean);
    const texts = nodes.filter(n => G.isText(n));
    const imgs = nodes.filter(n => G.isImage(n));
    const listHtml = nodes.slice(0, 8).map(n => {
      if (G.isImage(n)) return '<li>' + G.icon('photo', 13) + ' 图片：' + esc(n.alt || '(无说明)') + '</li>';
      const t = R.plain(R.runsOf(n)).replace(/\s+/g, ' ').slice(0, 26);
      return '<li>' + G.icon('type', 13) + ' ' + esc(t || '(空段落)') + (t.length >= 26 ? '…' : '') + '</li>';
    }).join('') + (nodes.length > 8 ? '<li>… 共 ' + nodes.length + ' 项</li>' : '');
    let html = sec('已选内容', '<ul class="multi-list">' + listHtml + '</ul><p class="tip">以下设置将同时作用于选中的 ' + texts.length + ' 个文字块' + (imgs.length ? '与 ' + imgs.length + ' 张图片' : '') + '，可用 Ctrl + Z 整体撤销。</p>');
    if (texts.length) {
      html += sec('文字与段落（批量）',
        row('<div class="toolrow">' +
          btn('bold', 'bold', '', 'icon', '批量加粗') + btn('italic', 'italic', '', 'icon', '批量斜体') + btn('underline', 'underline', '', 'icon', '批量下划线') + btn('strike', 'strike', '', 'icon', '批量删除线') +
          '<div class="divider"></div>' + ALIGNS.map(([v, ic, t]) => btn('align', ic, '', 'icon', t, 'data-value="' + v + '"')).join('') + '</div>') +
        row('<label>字号</label><input id="mFontSize" type="number" min="8" max="96" value="16" class="num-s"><label>行高</label><select id="mLineHeight"><option value="">不改</option><option value="1.5">1.5</option><option value="1.6">1.6</option><option value="1.75">1.75</option><option value="1.8">1.8</option><option value="2">2</option></select><label>首行缩进</label><button class="btn outline sm" data-cmd="indentFirst">缩进 2 字</button>') +
        row('<label>颜色</label>' + swatchesRow('color', COLORS.slice(0, 5), '', false)) +
        row(btn('styleReset', 'reset', '恢复原始样式', 'outline grow') + btn('clearFormat', 'eraser', '清除文字格式', 'outline grow')));
    }
    html += sec('', btn('clearMulti', 'x', '取消多选', 'outline grow'));
    setPanel('批量设置（' + nodes.length + ' 项）', html);
    const onChange = (id, fn) => { const el = on(id, 'change', () => fn(el.value)); return el; };
    onChange('mFontSize', v => { const px = parseInt(v); if (px >= 8 && px <= 96) { G.Model.remember(doc); texts.forEach(t => { t.style = S.set(t.style || '', 'font-size', px + 'px'); }); G.Cmd.applyBlock && afterBatch(doc); } });
    onChange('mLineHeight', v => { if (v) G.Cmd.run('lineHeight', v); });
  }
  function afterBatch(doc) {
    doc.multi.forEach(id => { const n = doc.nodes.get(id); if (n && G.isText(n)) { const el = G.Edit.leaf(id); if (el) { el.setAttribute('style', n.style); if (n.tag !== 'pre' && !/white-space/i.test(n.style || '')) el.style.whiteSpace = 'pre-wrap'; } } });
    if (doc.nodes.get(doc.selected) && G.isText(doc.nodes.get(doc.selected))) G.Render.redrawLeaf(doc, doc.nodes.get(doc.selected), 'edit');
    G.Model.changed(doc, 'structure');
    render();
  }

  // ============================================================
  // 图片设置
  // ============================================================
  function renderImage(doc, n) {
    const i = doc.photos.indexOf(n);
    const meta = n.pic ? G.Model.assetMeta(doc, n.pic) : null;
    const missing = G.Render.isMissingImg(doc, n);
    const isCover = G.Model.chapterOf(doc, n.id) && G.Model.chapterOf(doc, n.id).tag === 'cover';
    const s = n.style || '';
    let wVal = S.get(s, 'width') || '100%';
    const wPct = /%$/.test(wVal) ? parseFloat(wVal) : '';
    const wPx = /px$/.test(wVal) ? parseFloat(wVal) : '';
    const radius = parseFloat(S.get(s, 'border-radius')) || 0;
    const ml = S.get(s, 'margin-left') || '', mr = S.get(s, 'margin-right') || '';
    const imgAlign = wPct === 100 || wVal === '100%' ? '' : (ml === 'auto' && mr === 'auto' ? 'center' : (ml === 'auto' ? 'right' : 'left'));
    const mt = num(computed(n, 'marginTop')) || '0', mb = num(computed(n, 'marginBottom')) || '0';
    const hasDerived = !!n.origPic;

    let html = sec('',
      '<div class="img-preview">' + (missing ? '<div class="img-missing-box">' + G.icon('photo', 28) + '<span>' + esc(n.remoteSrc ? '网络图片待下载' : '图片缺失') + '</span></div>' : '<img id="selectedPhoto" alt="选中图片" src="' + G.Model.assetUrl(doc, n.pic) + '">') + '</div>' +
      '<div id="photoLabel"><span>第 ' + (i + 1) + ' / ' + doc.photos.length + ' 张' + (isCover ? ' · 题图' : '') + '</span><span id="dim">' + (meta ? meta.width + ' × ' + meta.height + ' px · ' + G.formatSize(meta.size) : '') + '</span></div>');

    if (missing) {
      html += sec('缺失的图片',
        row(btn('relinkImage', 'folderOpen', n.remoteSrc ? '下载并本地化' : '重新关联本地图片', 'btn outline full')) +
        '<p class="tip">' + esc(n.remoteSrc ? '来源：' + n.remoteSrc : '原引用：' + (n.missingName || '')) + '</p>' +
        sec('', btn('removeNode', 'trash', '移除图片占位', 'outline danger full')));
      setPanel('图片设置', html);
      on('relinkImage', 'click', () => G.Images.onMissingClick(doc, n.id));
      return;
    }

    html += sec('',
      btn('imgReplace', 'replace', '替换图片', 'btn outline full') +
      row(btn('imgPrev', 'left', '与前图换位', 'outline grow', '', '', i <= 0) + btn('imgNext', 'right', '与后图换位', 'outline grow', '', '', i >= doc.photos.length - 1)) +
      '<p class="tip">换位保留原位置的布局，图片说明随图移动。正文和卡片文字留在原处。</p>');

    html += sec('显示尺寸',
      row('<div class="toolrow">' + [25, 50, 75, 100].map(p => '<button class="btn outline sm' + (wPct === p ? ' active' : '') + '" data-preset="' + p + '">' + p + '%</button>').join('') + '</div>') +
      row('<label>宽度</label><input id="imgWidthPct" type="number" min="10" max="100" value="' + (wPct || '') + '" placeholder="%" class="num-s"><span class="unit">%</span><label>或</label><input id="imgWidthPx" type="number" min="40" max="2000" value="' + (wPx || '') + '" placeholder="px" class="num-s"><span class="unit">px</span>') +
      row('<label>对齐</label><div class="toolrow">' + [['left', 'aleft', '靠左'], ['center', 'acenter', '居中'], ['right', 'aright', '靠右']].map(([v, ic, t]) => '<button class="btn outline sm' + (imgAlign === v ? ' active' : '') + '" data-imgalign="' + v + '" title="' + t + '">' + G.icon(ic, 15) + '</button>').join('') + '</div><span class="tip inline-tip">宽度小于 100% 时生效，高度始终等比例缩放</span>') +
      row('<label>上下间距</label><input id="imgMt" type="number" min="0" max="120" value="' + mt + '" class="num-s"><label>下</label><input id="imgMb" type="number" min="0" max="120" value="' + mb + '" class="num-s">') +
      row('<label>圆角</label><input id="imgRadius" type="number" min="0" max="80" value="' + radius + '" class="num-s"><span class="unit">px</span><label>边框</label><select id="imgBorder">' + [['', '无边框'], ['1px solid #dfe4ec', '细灰线'], ['1px solid #0a6cd6', '主题蓝'], ['2px solid #ffffff', '白色粗边']].map(([v, t]) => '<option value="' + v + '"' + ((S.get(s, 'border') || '') === v ? ' selected' : '') + '>' + t + '</option>').join('') + '</select>'));

    html += sec('图片说明', '<textarea id="alt" aria-label="图片说明" rows="2" maxlength="300">' + esc(n.alt || '') + '</textarea><p class="tip">供图片无法加载时显示，也作为导出 HTML 的 alt 文本。</p>');

    html += sec('后期处理',
      row(btn('imgCrop', 'crop', '裁剪与旋转', 'outline grow') + btn('imgCompress', 'compress', '压缩图片', 'outline grow')) +
      (hasDerived ? row(btn('imgRestore', 'restore', '恢复原图（撤销裁剪/压缩）', 'outline grow')) + '<p class="tip">当前显示的是派生副本，原始图片资源仍然完整保留在工程中。</p>' : '') +
      row(btn('imgViewOriginal', 'eye', '查看原图', 'outline grow') + btn('imgDownload', 'download', '下载此图', 'outline grow')) +
      row(btn('imgToLibrary', 'library', '存入素材库', 'outline grow')));

    if (!isCover) {
      html += sec('内容位置', row(btn('moveUp', 'up', '上移', 'outline grow') + btn('moveDown', 'down', '下移', 'outline grow')));
    }
    if (G.Layouts) html += G.Layouts.inspectorSection(doc, n);
    html += sec('', isCover ? '' : btn('removeNode', 'trash', '移除图片', 'outline danger full') + '<p class="tip">从文章中移除不会删除电脑上的原始图片文件，可随时撤销。</p>');
    setPanel('图片设置', html);
    if (G.Layouts) G.Layouts.bindInspector(doc, n);

    const onChange = (id, fn) => { const el = on(id, 'change', () => fn(el.value)); return el; };
    onChange('imgWidthPct', v => { if (v === '') return; G.Images.setWidthPercent(doc, n, +v); render(); });
    onChange('imgWidthPx', v => { if (v === '') return; G.Images.setWidthPx(doc, n, +v); render(); });
    onChange('imgMt', v => { G.Images.patchStyle(doc, n, { 'margin-top': Math.max(0, +v || 0) + 'px' }); render(); });
    onChange('imgMb', v => { G.Images.patchStyle(doc, n, { 'margin-bottom': Math.max(0, +v || 0) + 'px' }); render(); });
    onChange('imgRadius', v => { G.Images.patchStyle(doc, n, { 'border-radius': Math.max(0, +v || 0) + 'px' }); render(); });
    onChange('imgBorder', v => { G.Images.patchStyle(doc, n, { 'border': v || null, 'box-sizing': v ? 'border-box' : null }); render(); });
    const alt = on('alt', 'input', () => G.Images.setAlt(doc, n, alt.value));
    const altEl = alt;
    if (altEl) altEl.addEventListener('blur', () => { doc.altRemember = false; });
    panel().querySelectorAll('[data-preset]').forEach(b => b.addEventListener('click', () => { G.Images.setWidthPercent(doc, n, +b.dataset.preset); render(); }));
    panel().querySelectorAll('[data-imgalign]').forEach(b => b.addEventListener('click', () => {
      const v = b.dataset.imgalign;
      G.Images.patchStyle(doc, n, { 'margin-left': v === 'left' ? '0' : 'auto', 'margin-right': v === 'right' ? '0' : 'auto' });
      render();
    }));
  }

  // ============================================================
  // 表格设置
  // ============================================================
  function renderCell(doc, cell) {
    const table = G.Tables.tableOf(doc, cell);
    if (!table) { renderDoc(doc); return; }
    const pos = G.Tables.cellPos(doc, cell);
    const rows = pos.rows;
    const cols = G.Tables.maxCols(table);
    const st = cell.style || '';
    const hasThead = (table.kids || []).some(k => k.tag === 'thead');
    // 表头文字（用于排序列名）
    const headRow = rows.find(r => r.isHeader) || rows[0];
    let headCells = [];
    if (headRow) headRow.tr.kids.forEach(c => { const span = parseInt((c.attrs && c.attrs.colspan) || '1', 10) || 1; headCells.push(G.Runs.plain(G.Runs.runsOf(c)).trim() || ('列' + (headCells.length + 1))); for (let s = 1; s < span; s++) headCells.push(''); });
    const cellColor = hexColor(S.get(st, 'color'), '');
    const cellSize = parseInt(S.get(st, 'font-size')) || 15;
    const cellBold = G.Cmd.boldWeight(st);
    const cellAlign = S.get(st, 'text-align') || 'left';
    const rowBg = hexColor(S.get(st, 'background-color'), 'ffffff');

    let html = '';
    html += sec('单元格 ' + (pos.rowIndex + 1) + ' 行 ' + (pos.cellIndex + 1) + ' 列',
      row('<label>字号</label><input id="cFontSize" type="number" min="8" max="48" value="' + cellSize + '" class="num-s"><span class="unit">px</span>' +
        '<span class="space"></span>' +
        btn('cBold', 'bold', '', 'icon' + (cellBold ? ' active' : ''), '单元格加粗') +
        ['left', 'center', 'right'].map(v => btn('cAlign', 'a' + v, '', 'icon' + (cellAlign === v ? ' active' : ''), ({ left: '靠左', center: '居中', right: '靠右' })[v], 'data-value="' + v + '"')).join('')) +
      row('<label>文字色</label>' + swatchesRow('cColor', COLORS, cellColor, true)) +
      row('<label>行背景</label>' + ['ffffff', 'f1f6fc', 'f8fafc', 'fff7e6', 'eef6ff'].map(c => swatch('cRowBg', '#' + c, rowBg === c, '#' + c)).join('') + '<span class="space"></span><input type="color" id="cRowBgCustom" value="#' + (rowBg || 'ffffff') + '" title="自定义行背景">'));

    html += sec('表格结构',
      row(btn('tableAddRowAbove', 'rowTop', '上方插行', 'outline grow') + btn('tableAddRowBelow', 'rowBottom', '下方插行', 'outline grow') + btn('tableDelRow', 'trash', '删行', 'outline grow danger')) +
      row(btn('tableAddColLeft', 'colLeft', '左侧插列', 'outline grow') + btn('tableAddColRight', 'colRight', '右侧插列', 'outline grow') + btn('tableDelCol', 'trash', '删列', 'outline grow danger')) +
      row(btn('tableMergeRight', 'mergeRight', '向右合并', 'outline grow') + btn('tableMergeDown', 'mergeDown', '向下合并', 'outline grow') + btn('tableSplitCell', 'splitCell', '拆分单元格', 'outline grow')) +
      row(btn('tableToggleHeader', 'header', hasThead ? '取消表头行' : '设首行为表头', 'outline grow')));

    html += sec('外观与列宽',
      row('<label>列宽</label><input id="colWidth" type="number" min="5" max="95" value="' + Math.round(100 / Math.max(1, cols)) + '" class="num-s"><span class="unit">%</span><button class="btn outline sm" id="applyColWidth">应用到第 ' + (pos.cellIndex + 1) + ' 列</button><span class="tip inline-tip">其余列自动均分</span>') +
      row('<label>分隔线</label>' + BORDER_COLORS.map(c => swatch('tableBorderColor', c, false, c)).join('')) +
      row('<label>表头底</label>' + ['#f1f6fc', '#eef4ff', '#f2f5fa', '#0a6cd6', '#1d1d1f'].map(c => swatch('tableHeaderBg', c, false, c)).join('')));

    html += sec('数据与排序',
      '<div class="row"><label>排序列</label><select id="sortCol" class="grow">' + headCells.map((h, i) => '<option value="' + i + '"' + (i === pos.cellIndex ? ' selected' : '') + '>' + (i + 1) + ' · ' + esc(h) + '</option>').join('') + '</select></div>' +
      row('<button class="btn outline grow" data-sort="asc">' + G.icon('sortUp', 15) + ' 升序（小→大）</button><button class="btn outline grow" data-sort="desc">' + G.icon('sortDown', 15) + ' 降序（大→小）</button>') +
      '<p class="tip">排序会整体移动每一行，队名与成绩保持对应，不会只排单列。</p>' +
      row(btn('tableImport', 'excel', '从 Excel / CSV 导入…', 'outline grow')) +
      '<p class="tip">从 Excel 或 WPS 复制多个单元格后，点击任意单元格按 Ctrl + V 可直接粘贴为多行多列（按 Tab 分列、换行分行）。</p>');

    html += sec('', btn('tableDelete', 'trash', '删除整个表格', 'outline danger full'));
    setPanel('表格设置', html);

    const onChange = (id, fn) => { const el = on(id, 'change', () => fn(el.value)); return el; };
    onChange('cFontSize', v => { const px = parseInt(v); if (px >= 8 && px <= 48) { G.Model.remember(doc); cell.style = S.set(cell.style || '', 'font-size', px + 'px'); G.Render.renderAll(doc); G.Model.changed(doc, 'structure'); render(); } });
    onChange('colWidth', () => {});
    on('applyColWidth', 'click', () => { const v = panel().querySelector('#colWidth').value; if (v) G.Tables.command(doc, 'tableColWidthApply', { col: pos.cellIndex, pct: +v }); });
    { const bgc = on('cRowBgCustom', 'change', () => G.Tables.setRowBg(doc, cell, bgc.value)); }
    panel().querySelectorAll('[data-sort]').forEach(b => b.addEventListener('click', () => {
      const col = panel().querySelector('#sortCol').value;
      G.Tables.sortRows(doc, cell, +col, b.dataset.sort);
    }));
  }

  // 扩展表格命令（单元格级样式）
  const baseTablesCommand = G.Tables.command;
  G.Tables.command = function (doc, name, arg) {
    const n = doc.nodes.get(doc.selected);
    const cell = n && G.Tables.isCell(n) ? n : null;
    if (cell) {
      switch (name) {
        case 'cBold': { G.Model.remember(doc); cell.style = S.set(cell.style || '', 'font-weight', G.Cmd.boldWeight(cell.style || '') ? '400' : '700'); G.Render.renderAll(doc); G.Model.changed(doc, 'structure'); render(); return true; }
        case 'tableColWidthApply': G.Tables.setColWidthPct(doc, cell, arg.pct); return true;
        case 'cAlign': G.Tables.setCellTextAlign(doc, cell, arg); return true;
        case 'cColor': G.Model.remember(doc); cell.style = S.set(cell.style || '', 'color', arg === '' ? null : (String(arg).startsWith('#') ? arg : '#' + arg)); G.Render.renderAll(doc); G.Model.changed(doc, 'structure'); render(); return true;
        case 'cRowBg': G.Tables.setRowBg(doc, cell, arg === '' ? null : arg); return true;
        case 'tableBorderColor': G.Tables.setBorderColor(doc, cell, arg); return true;
        case 'tableHeaderBg': G.Tables.setHeaderBg(doc, cell, arg); return true;
        default: break;
      }
    }
    return baseTablesCommand(doc, name, arg);
  };

  // ============================================================
  // 面板点击分发 + 渲染入口
  // ============================================================
  function handleClick(e) {
    const b = e.target.closest ? e.target.closest('[data-cmd]') : null;
    if (!b || b.disabled) return;
    e.preventDefault();
    const doc = G.App.active();
    if (!doc) return;
    const cmd = b.dataset.cmd;
    const val = b.dataset.value;
    switch (cmd) {
      case 'checkArticle': if (G.Check) G.Check.open(); return;
      case 'openVersions': if (G.Versions) G.Versions.open(); return;
      case 'openTemplates': if (G.Templates) G.Templates.open(); return;
      case 'exportDialog': if (G.ExportUI) G.ExportUI.open(); return;
      case 'manageLibrary': if (G.Panels) G.Panels.showLibraryTab(); return;
      case 'clearMulti': G.Edit.setMulti(doc, []); return;
      case 'link': {
        const n = doc.nodes.get(doc.selected);
        const cur = (function () { try { return JSON.parse(doc.selectedLink || 'null'); } catch (e) { return null; } })();
        let initial = '';
        if (n && G.isText(n)) {
          const sel = G.Cmd.inlineSelection(doc);
          if (sel) initial = R.props(R.runsOf(n)[0] || {}).href || '';
          const runPtr = sel ? runAt(sel.n, sel.a) : runAt(n, 0);
          initial = (sel ? (R.props(runAt(n, sel.a)).href || '') : (R.props(runPtr).href || '')) || initial;
        }
        U.prompt('插入超链接', '链接地址（http:// 或 https:// 开头）', initial || 'https://', { tip: '链接文字：先选中文字后点击超链接，可为选中文字单独加链接；未选中文字则作用于整段。', maxlength: 1000 }).then(v => {
          if (v == null) return;
          v = v.trim();
          if (!v) { G.Cmd.run('unlink'); return; }
          if (!/^(https?:\/\/|mailto:|tel:)/i.test(v)) { U.toast('请输入 http://、https://、mailto: 或 tel: 开头的链接', true); return; }
          G.Cmd.run('link', v);
        });
        return;
      }
      case 'addHr': {
        G.Model.remember(doc);
        const hr = { id: G.Model.newNodeId(doc, 'n'), tag: 'hr', style: 'border:0;border-top:1px solid #dfe4ec;margin:24px 0;' };
        const place = G.Cmd.placement(doc);
        const wrap = { id: G.Model.newNodeId(doc, 'n'), tag: 'section', style: 'margin:24px 0;', kids: [hr] };
        place.ctx.kids.splice(Math.max(0, Math.min(place.at, place.ctx.kids.length)), 0, wrap);
        doc.selected = null; doc.multi = [];
        G.Render.renderAll(doc);
        G.Model.changed(doc, 'structure');
        U.toast('已插入分割线');
        return;
      }
      case 'relinkImage': G.Images.onMissingClick(doc, doc.selected); return;
      default: break;
    }
    if (cmd === 'imgReplace') { G.Images.requestReplace(doc, doc.nodes.get(doc.selected)); return; }
    if (cmd === 'imgPrev' || cmd === 'imgNext') {
      const n = doc.nodes.get(doc.selected);
      if (!n) return;
      const i = doc.photos.indexOf(n);
      const other = doc.photos[i + (cmd === 'imgPrev' ? -1 : 1)];
      if (other) G.Images.swapPics(doc, n.id, other.id);
      return;
    }
    if (cmd === 'imgCrop') { G.Images.openCropDialog(doc, doc.nodes.get(doc.selected)); return; }
    if (cmd === 'imgCompress') { G.Images.compressImage(doc, doc.nodes.get(doc.selected)); return; }
    if (cmd === 'imgRestore') { G.Images.restoreOriginal(doc, doc.nodes.get(doc.selected)); render(); return; }
    if (cmd === 'imgViewOriginal') { G.Images.viewOriginal(doc, doc.nodes.get(doc.selected)); return; }
    if (cmd === 'imgDownload') {
      const n = doc.nodes.get(doc.selected);
      if (!n || !n.pic) return;
      const res = G.Bridge.saveImageAs(doc.docId, n.pic, (n.alt || '图片').replace(/[\\/:*?"<>|]/g, '_').slice(0, 40));
      if (res && res.ok) U.toast('图片已保存：' + res.path, false, 3600);
      else if (res && !res.canceled) U.toast('保存失败：' + (res.error || ''), true);
      return;
    }
    if (cmd === 'imgToLibrary') {
      const n = doc.nodes.get(doc.selected);
      if (!n || !n.pic) return;
      const res = G.Bridge.libraryAddImage(doc.docId, n.pic, n.alt || '', '图片');
      if (res && res.ok) { U.toast('已存入素材库'); if (G.Panels) G.Panels.refreshLibrary(); }
      else U.toast('存入素材库失败：' + ((res && res.error) || ''), true);
      return;
    }
    // 普通命令 → G.Cmd
    let arg = val;
    if (cmd === 'color' || cmd === 'bgcolor' || cmd === 'cColor' || cmd === 'cRowBg') {
      // swatch 值形如 #1d1d1f 或 ''；块级颜色补 #
      arg = val === '' ? '' : (String(val).startsWith('#') ? val : '#' + val);
      if (cmd === 'cRowBg') { G.Tables.setRowBg(doc, doc.nodes.get(doc.selected), arg || null); return; }
    }
    if (cmd === 'tableBorderColor' || cmd === 'tableHeaderBg') { G.Cmd.run(cmd, arg); return; }
    if (cmd === 'align' || cmd === 'cAlign') { arg = val; }
    if (cmd === 'cBold' || cmd === 'tableColWidthApply') { G.Cmd.run(cmd, arg); return; }
    G.Cmd.run(cmd, arg);
  }

  function render() {
    const doc = G.App.active();
    if (!doc) return;
    const n = doc.nodes.get(doc.selected);
    if (!n) { renderDoc(doc); return; }
    if (doc.multi && doc.multi.length > 1) { renderMulti(doc); return; }
    if (G.isImage(n)) { renderImage(doc, n); return; }
    if (G.Tables.isCell(n)) { renderCell(doc, n); return; }
    if (G.isText(n)) { renderText(doc, n); return; }
    if (n.tag === 'table') { renderTableOnly(doc, n); return; }
    renderDoc(doc);
  }
  function renderTableOnly(doc, table) {
    const body = (table.kids || []).find(k => k.tag === 'tbody');
    const firstCell = body && body.kids && body.kids[0] && body.kids[0].kids && body.kids[0].kids[0];
    if (firstCell) { doc.selected = firstCell.id; renderCell(doc, firstCell); return; }
    renderDoc(doc);
  }

  function bind() {
    panel().addEventListener('click', handleClick);
    const rb = G.$('rootBtn');
    if (rb) rb.addEventListener('click', () => { const d = G.App.active(); if (d) G.Edit.choose(d, null); });
  }

  G.Inspector = { render, updateInlineButtons, bind, renderDoc };
})(window.G = window.G || {});
