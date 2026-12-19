'use strict';
/* 发布前检查：多规则体检、点击定位、可撤销的一键修复。 */
(function (G) {
  const U = G.util, R = G.Runs, S = U.style, esc = G.esc;
  const REPEATABLE_PROPS = /^(position|z-index|animation|animation-name|animation-duration|animation-delay|transition|transition-property|transition-duration|filter|backdrop-filter|cursor|outline|content|clip-path|-webkit-)/i;

  const RULES = {
    'missing-image': { name: '图片缺失', level: 'error' },
    'large-image': { name: '图片体积/尺寸过大', level: 'warn' },
    'low-clarity': { name: '图片清晰度不足', level: 'info' },
    'duplicate-image': { name: '图片重复使用', level: 'info' },
    'empty-para': { name: '空段落', level: 'info' },
    'line-breaks': { name: '多余换行 / 空白', level: 'warn' },
    'punctuation': { name: '标点问题', level: 'warn' },
    'font-size': { name: '字号异常', level: 'warn' },
    'wechat-style': { name: '公众号不兼容样式', level: 'warn' },
    'overflow': { name: '溢出风险', level: 'warn' },
    'external-dep': { name: '外部依赖', level: 'warn' },
    'interactive': { name: '不兼容的交互元素', level: 'error' },
    'residual-hint': { name: '残留编辑提示', level: 'warn' },
    'meta': { name: '文章信息', level: 'info' }
  };

  // ---------- 定位 ----------
  function nodeLabel(doc, n) {
    const t = G.isText(n) ? R.plain(R.runsOf(n)).replace(/\s+/g, ' ').trim() : '';
    const s = t ? t.slice(0, 22) + (t.length > 22 ? '…' : '') : (n.alt || n.name || n.tag || '');
    return s;
  }

  // ---------- 规则 ----------
  function analyze(doc) {
    const issues = [];
    const add = (rule, nodeId, title, detail, fix) => issues.push({ rule, level: RULES[rule].level, title, detail, nodeId: nodeId || null, fix: fix || null });
    const paperW = doc.state.paperWidth || 390;
    const picUse = new Map();
    const contentAncestor = (id) => {
      let p = doc.ancestors.get(id);
      while (p && (p.tag === 'td' || p.tag === 'th' || p.tag === 'tr')) p = doc.ancestors.get(p.id);
      return p;
    };

    // 文档级
    const titleText = (doc.title || '').trim();
    if (!titleText || /^未命名/.test(titleText)) add('meta', null, '网页标题未修改', '当前标题为「' + (titleText || '空') + '」，导出 HTML 的浏览器标签页标题会使用它。可点击顶部标题进行修改。', null);
    const css = doc.exportCss || '';
    if (/@import\s/i.test(css)) add('external-dep', null, '样式表包含 @import', '导出的文章会依赖外部样式资源，离线时可能显示异常。', () => { doc.exportCss = css.replace(/@import[^;]+;?/gi, ''); });
    const urlMatches = css.match(/url\(\s*['"]?(?!data:|genesis:)[^)]+\)/gi);
    if (urlMatches && urlMatches.length) add('external-dep', null, '样式表引用了外部资源', '例如 ' + urlMatches.slice(0, 2).join('、') + '，离线打开或粘贴到公众号时可能无法显示。', null);
    const badCssDecl = [];
    css.replace(/([a-z-]+)\s*:\s*([^;}]+)/gi, (m, k, v) => { if (/^position$/i.test(k) && /fixed|sticky|absolute/i.test(v)) badCssDecl.push(k + ':' + v.trim()); if (/^(filter|animation|transition)$/i.test(k)) badCssDecl.push(k + ':' + v.trim()); return m; });
    if (badCssDecl.length) add('wechat-style', null, '全局样式含公众号不支持的声明', '共 ' + badCssDecl.length + ' 处，如 ' + badCssDecl.slice(0, 3).join('；') + '。公众号编辑器可能会过滤这些样式。', () => {
      doc.exportCss = css.replace(/(^|[;{])\s*(position\s*:\s*(fixed|sticky|absolute)|filter|animation|animation-name|animation-duration|transition|transition-property|transition-duration)\s*:[^;}]+;?/gi, '$1');
    });
    if (/<script|javascript:/i.test(css)) add('interactive', null, '样式中存在脚本痕迹', '已在导入时过滤；建议检查并移除相关声明。', () => { doc.exportCss = css.replace(/expression\s*\([^)]*\)/gi, 'none').replace(/javascript\s*:/gi, ''); });

    (doc.chapters || []).forEach((ch, ci) => {
      if (!ch) return;
      const visit = (n, parent) => {
        const style = n.style || '';
        // ---- 图片 ----
        if (G.isImage(n)) {
          const missing = G.Render.isMissingImg(doc, n);
          if (missing) {
            const remote = !!n.remoteSrc;
            add('missing-image', n.id, remote ? '网络图片尚未下载' : '图片缺失', (remote ? '来源：' + n.remoteSrc : (n.missingName || n.alt || '引用的图片资源不存在')) + '。点击「定位」后在正文占位框中重新关联或下载。', null);
          } else {
            if (n.pic) {
              if (!picUse.has(n.pic)) picUse.set(n.pic, []);
              picUse.get(n.pic).push(n.id);
            }
            const meta = G.Model.assetMeta(doc, n.pic);
            if (meta) {
              const bigSize = meta.size > 3 * 1024 * 1024, bigDim = meta.width > 4000 || meta.height > 6000;
              if (bigSize || bigDim) {
                add('large-image', n.id, '图片过大（' + (meta.width || '?') + '×' + (meta.height || '?') + '，' + G.formatSize(meta.size) + '）', '可能拖慢导出与发布速度。可一键压缩（保留原图，可恢复）。' + (meta.mime === 'image/gif' ? ' GIF 动图不压缩。' : ''), meta.mime === 'image/gif' ? null : () => {
                  const target = doc.nodes.get(n.id); if (!target) return;
                  const srcId = target.origPic || target.pic;
                  const res = G.Bridge.compressAsset(doc.docId, srcId, 0.8);
                  if (res && res.id) {
                    if (G.Images && G.Images.addAsset) G.Images.addAsset(doc, res);
                    if (!target.origPic) target.origPic = srcId;
                    target.pic = res.id;
                  }
                });
              }
              // 清晰度：估算图片在手机上的实际显示宽度
              const wV = S.get(style, 'width');
              let need = paperW;
              if (wV) {
                if (/%$/.test(wV)) need = paperW * (parseFloat(wV) || 100) / 100;
                else if (/px$/.test(wV)) need = parseFloat(wV) || paperW;
              }
              if (meta.width && meta.width < need * 0.72 && meta.width < 600) {
                add('low-clarity', n.id, '图片清晰度偏低（原图宽 ' + meta.width + ' px，显示约 ' + Math.round(need) + ' px）', '在高分辨率手机上放大查看时可能发虚。建议换用更清晰的图片，或适当缩小显示宽度。', null);
              }
            }
            // 溢出
            const wPx = S.get(style, 'width');
            if (wPx && /px$/i.test(wPx) && parseFloat(wPx) > paperW + 1) {
              add('overflow', n.id, '图片固定宽度超出手机版心（' + wPx + ' > ' + paperW + ' px）', '在较窄的手机屏幕上可能横向溢出。建议改为百分比宽度。', () => { const t = doc.nodes.get(n.id); if (t) t.style = S.setMany(t.style || '', { width: '100%', height: 'auto' }); });
            }
            const minW = S.get(style, 'min-width');
            if (minW && /px$/i.test(minW) && parseFloat(minW) > paperW) {
              add('overflow', n.id, '图片最小宽度超出手机版心（' + minW + '）', '可能造成横向滚动。', () => { const t = doc.nodes.get(n.id); if (t) t.style = S.set(t.style || '', 'min-width', null); });
            }
          }
          return;
        }

        // ---- 样式（所有节点） ----
        if (style) {
          const bad = S.parse(style).filter(([k, v]) => REPEATABLE_PROPS.test(k) || (k === 'float')).map(([k]) => k);
          if (bad.length) {
            add('wechat-style', n.id, '含公众号可能过滤的样式：' + bad.join('、'), '出现在「' + (n.tag || '') + '」：' + nodeLabel(doc, n) + '。一键修复会移除这些声明。', () => { const t = doc.nodes.get(n.id); if (t) t.style = S.remove(t.style || '', Array.from(new Set(bad))); });
          }
          if (/javascript\s*:|expression\s*\(/i.test(style)) {
            add('interactive', n.id, '样式含可执行表达式', '已阻止执行，建议一键清理。', () => { const t = doc.nodes.get(n.id); if (t) t.style = (t.style || '').replace(/expression\s*\([^)]*\)/gi, 'none').replace(/javascript\s*:/gi, ''); });
          }
          if (/url\(\s*['"]?(?!data:|genesis:)/i.test(style)) {
            add('external-dep', n.id, '背景图引用了外部地址', '离线打开时可能无法显示。', null);
          }
          const fs = S.get(style, 'font-size');
          if (fs) {
            const px = /px$/i.test(fs) ? parseFloat(fs) : (/pt$/i.test(fs) ? parseFloat(fs) * 1.333 : NaN);
            if (!isNaN(px) && px > 0 && (px < 12 || px > 40) && /^(p|li|td|th|h[1-6]|blockquote|section|div|span)$/i.test(n.tag || '')) {
              if (!(n.tag === 'h1' && px <= 48) && !(n.tag === 'h2' && px <= 44)) {
                const to = px < 12 ? (n.tag === 'p' || n.tag === 'li' ? 14 : 12) : (n.tag === 'h1' ? 28 : n.tag === 'h2' ? 24 : n.tag === 'h3' ? 20 : 20);
                add('font-size', n.id, '字号异常：' + fs + '（' + (px < 12 ? '过小' : '过大') + '）', '「' + nodeLabel(doc, n) + '」。手机端建议正文 14–18px。', () => { const t = doc.nodes.get(n.id); if (t) t.style = S.set(t.style || '', 'font-size', to + 'px'); });
              }
            }
          }
        }

        // ---- 文本叶子 ----
        if (G.isText(n)) {
          const runs = R.runsOf(n);
          const plain = R.plain(runs);
          const tag = (n.tag || '').toLowerCase();
          const inCell = tag === 'td' || tag === 'th';
          const para = /^(p|h[1-6]|li|figcaption|blockquote|pre)$/.test(tag) || inCell;
          // 空段落（表格单元格允许为空）
          if (para && !inCell && !plain.trim()) {
            const ch2 = doc.chapters[ci];
            const parentNode = doc.ancestors.get(n.id);
            const canRemove = ch2 && parentNode && (parentNode !== ch2 || (ch2.kids || []).length > 1);
            add('empty-para', n.id, '空段落', '章节「' + (ch2 && ch2.name || '') + '」中有空白段落，发布后会产生多余空行。', canRemove ? () => { G.Edit.removeFromTree(doc, doc.nodes.get(n.id)); } : null);
          }
          // 多余换行 / 首尾空白
          if (plain.trim()) {
            const lead = /^[\s\u00a0]+/.test(plain), trail = /[\s\u00a0]+$/.test(plain), multiNl = /\n{2,}/.test(plain), dblSpace = /[^\n] {2,}[^\n]/.test(plain), trailingNl = /\n[ \t\u00a0]*$/.test(plain);
            if (lead || trail || multiNl || trailingNl || dblSpace) {
              const parts = [];
              if (multiNl) parts.push('连续空行');
              if (trailingNl) parts.push('段尾换行');
              if (lead) parts.push('段首空白');
              if (trail && !trailingNl) parts.push('段尾空白');
              if (dblSpace) parts.push('连续空格');
              add('line-breaks', n.id, '多余换行或空白（' + parts.join('、') + '）', '「' + nodeLabel(doc, n) + '」', () => {
                const t = doc.nodes.get(n.id); if (!t) return;
                const rs = R.runsOf(t);
                rs.forEach(r => {
                  if (!r.text) return;
                  r.text = r.text.replace(/\u00a0/g, ' ').replace(/[ \t]+\n/g, '\n').replace(/\n{2,}/g, '\n').replace(/([^\n]) {2,}([^\n])/g, '$1 $2');
                });
                let merged = R.mergeRuns(rs);
                if (merged.length) { merged[0].text = merged[0].text.replace(/^[\s]+/, ''); merged[merged.length - 1].text = merged[merged.length - 1].text.replace(/[\s]+$/, ''); }
                merged = merged.filter(r => r.text);
                R.setRuns(t, merged.length ? merged : [{ text: '' }]);
              });
            }
          }
          // 标点
          if (plain.trim()) {
            const fixes = [];
            const rep = [/([，。！？；：、,!?;:])\1+/g, '重复标点'];
            const spBefore = [/[ \t\u00a0]+([，。！？；：、）】》”’])/g, '标点前多余空格'];
            const cnHalf = [/[\u4e00-\u9fff]([,;:!?])[\u4e00-\u9fff]/g, '中文句中的半角标点'];
            const cnDot = [/[\u4e00-\u9fff](\.[\u4e00-\u9fff])/g, '中文句中的半角句号'];
            const hits = [];
            if (rep[0].test(plain)) hits.push({ label: '重复标点', k: 'rep' }); rep[0].lastIndex = 0;
            if (spBefore[0].test(plain)) hits.push({ label: '标点前多余空格', k: 'sp' }); spBefore[0].lastIndex = 0;
            if (cnHalf[0].test(plain)) hits.push({ label: '中文句中的半角标点', k: 'half' }); cnHalf[0].lastIndex = 0;
            if (cnDot[0].test(plain)) hits.push({ label: '中文句中的半角句号', k: 'dot' }); cnDot[0].lastIndex = 0;
            if (hits.length && !inCell || hits.length && inCell) {
              add('punctuation', n.id, '标点问题：' + hits.map(h => h.label).join('、'), '「' + nodeLabel(doc, n) + '」', () => {
                const t = doc.nodes.get(n.id); if (!t) return;
                const map = { ',': '，', ';': '；', ':': '：', '!': '！', '?': '？' };
                const fn = s => {
                  s = s.replace(/([，。！？；：、,!?;:])\1+/g, '$1').replace(/[ \t\u00a0]+([，。！？；：、）】》”’])/g, '$1');
                  s = s.replace(/([\u4e00-\u9fff])([,;:!?])(?=[\u4e00-\u9fff])/g, (m, a, b) => a + map[b]);
                  s = s.replace(/([\u4e00-\u9fff])\.(?=[\u4e00-\u9fff])/g, '$1。');
                  return s;
                };
                R.setRuns(t, R.mergeRuns(R.runsOf(t).map(r => { r.text = fn(r.text || ''); return r; })));
              });
            }
          }
          // 残留编辑提示
          const hintM = plain.match(/在此(输入|填写|编辑|添加)[^。！？\n]{0,10}|点击(此处|这里)?(输入|编辑|添加)[^。！？\n]{0,8}|请输入[^。！？\n]{0,8}|待补充|占位文字|示例文本|示例文字|Lorem ipsum|TODO|FIXME/);
          if (hintM) add('residual-hint', n.id, '疑似残留的编辑提示文字：「' + hintM[0].slice(0, 16) + '」', '「' + nodeLabel(doc, n) + '」。发布前请确认是否应删除或改写。', null);

          // runs 级样式
          let runBad = [], runSmall = [], runJs = [];
          runs.forEach(r => {
            if (!r.style) return;
            const ps = S.parse(r.style);
            ps.forEach(([k, v]) => {
              if (REPEATABLE_PROPS.test(k)) runBad.push(k);
              if (k === 'font-size') {
                const px = /px$/i.test(v) ? parseFloat(v) : (/pt$/i.test(v) ? parseFloat(v) * 1.333 : NaN);
                if (!isNaN(px) && (px < 11 || px > 40)) runSmall.push(v);
              }
              if (k === 'font-family' && /url\(/i.test(v)) runBad.push(k);
            });
            if (/javascript\s*:/i.test(r.style) || /expression\s*\(/i.test(r.style)) runJs.push(r);
            if (r.href && /^\s*(javascript|data|vbscript):/i.test(r.href)) runJs.push(r);
          });
          if (runBad.length) add('wechat-style', n.id, '文字局部样式含公众号可能过滤的声明：' + Array.from(new Set(runBad)).join('、'), '「' + nodeLabel(doc, n) + '」', () => {
            const t = doc.nodes.get(n.id); if (!t) return;
            const rs = R.runsOf(t); rs.forEach(r => { if (r.style) r.style = S.remove(r.style, Array.from(new Set(runBad))); }); R.setRuns(t, rs);
          });
          if (runSmall.length) add('font-size', n.id, '局部文字字号异常：' + Array.from(new Set(runSmall)).join('、'), '「' + nodeLabel(doc, n) + '」。一键修复将调整为 12px（过小）或 24px（过大）。', () => {
            const t = doc.nodes.get(n.id); if (!t) return;
            const rs = R.runsOf(t); rs.forEach(r => {
              if (!r.style) return;
              const v = S.get(r.style, 'font-size'); if (!v) return;
              const px = /px$/i.test(v) ? parseFloat(v) : (/pt$/i.test(v) ? parseFloat(v) * 1.333 : NaN);
              if (!isNaN(px) && (px < 11 || px > 40)) r.style = S.set(r.style, 'font-size', px < 11 ? '12px' : '24px');
            }); R.setRuns(t, rs);
          });
          if (runJs.length) add('interactive', n.id, '链接或样式含可执行脚本', '已阻止执行，建议一键清理。', () => {
            const t = doc.nodes.get(n.id); if (!t) return;
            const rs = R.runsOf(t); rs.forEach(r => {
              if (r.href && /^\s*(javascript|data|vbscript):/i.test(r.href)) delete r.href;
              if (r.style) r.style = r.style.replace(/expression\s*\([^)]*\)/gi, 'none').replace(/javascript\s*:/gi, '');
            }); R.setRuns(t, rs);
          });
          return;
        }

        // ---- 表格 ----
        if (n.tag === 'table') {
          let maxCols = 0;
          (function rec(x) { if (x.tag === 'tr') { let c = 0; (x.kids || []).forEach(td => { c += +((td.attrs && td.attrs.colspan) || 1); }); if (c > maxCols) maxCols = c; } else (x.kids || []).forEach(rec); })(n);
          if (maxCols > 6) add('overflow', n.id, '表格列数较多（' + maxCols + ' 列）', '在窄屏手机上每列会非常拥挤，建议精简列数或合并单元格。', null);
          const tw = S.get(style, 'width');
          if (/px$/i.test(tw) && parseFloat(tw) > paperW + 1) add('overflow', n.id, '表格固定宽度超出手机版心（' + tw + '）', '可能横向溢出。一键修复改为 100% 宽度。', () => { const t = doc.nodes.get(n.id); if (t) t.style = S.set(t.style || '', 'width', '100%'); });
        }
        if (n.kids) n.kids.forEach(k => visit(k, n));
      };
      if (ch.tag === 'cover') (ch.kids || []).forEach(k => visit(k, ch)); else visit(ch, null);
    });

    // 重复图片
    const dupAdded = new Set();
    picUse.forEach((ids, pic) => {
      if (ids.length > 1) ids.slice(1).forEach(id => {
        if (dupAdded.has(id)) return; dupAdded.add(id);
        const n = doc.nodes.get(id);
        add('duplicate-image', id, '同一张图片被使用了 ' + ids.length + ' 次', '「' + (n && n.alt || pic) + '」。如果是有意重复（如结尾二维码）可忽略；否则建议删除多余图片以减小体积。', null);
      });
    });
    return issues;
  }

  // ---------- 对话框 ----------
  let lastIssues = [];
  let modalApi = null, filterRule = 'all', curDocId = null;

    function render() {
      const doc = G.App.active();
      if (!doc) return;
      curDocId = doc.id;
      lastIssues = analyze(doc);
      const issues = lastIssues;
      const counts = { total: issues.length, error: 0, warn: 0, info: 0, fixable: 0 };
      issues.forEach(i => { counts[i.level]++; if (i.fix) counts.fixable++; });
      const byRule = {};
      issues.forEach(i => { byRule[i.rule] = (byRule[i.rule] || 0) + 1; });
      const ruleChips = Object.keys(RULES).filter(r => byRule[r]).map(r => '<button class="chk-chip ' + RULES[r].level + (filterRule === r ? ' on' : '') + '" data-cr="' + r + '">' + esc(RULES[r].name) + ' <b>' + byRule[r] + '</b></button>').join('');

      let html = '<div class="chk-head">' +
        '<div class="chk-stat ' + (counts.error ? 'bad' : (counts.warn ? 'warn' : 'good')) + '">' + G.icon(counts.error || counts.warn ? 'warn' : 'ok2', 26) + '<div><b>' + (counts.total ? (counts.error ? '发现 ' + counts.error + ' 个必须处理的问题' : '发现 ' + counts.warn + ' 个需要注意的问题') : '检查通过，可以发布') + '</b><span>共 ' + counts.total + ' 项：错误 ' + counts.error + ' · 警告 ' + counts.warn + ' · 提示 ' + counts.info + ' · 可一键修复 ' + counts.fixable + ' 项</span></div></div>' +
        (issues.length ? '<div class="chk-chips"><button class="chk-chip' + (filterRule === 'all' ? ' on' : '') + '" data-cr="all">全部 <b>' + counts.total + '</b></button>' + ruleChips + '</div>' : '') +
        '</div>';

      const list = issues.filter(i => filterRule === 'all' || i.rule === filterRule);
      if (!issues.length) {
        html += '<div class="empty-tip big">' + G.icon('ok2', 40) + '<p>未发现缺失图片、空段落、多余换行、异常字号、不兼容样式等问题。<br>发布前仍建议在手机预览中通读一遍。</p></div>';
      } else if (!list.length) {
        html += '<div class="empty-tip"><p>该类别下没有问题。</p></div>';
      } else {
        html += '<div class="chk-list">' + list.map((it, idx) => {
          const i = issues.indexOf(it);
          return '<div class="chk-item ' + it.level + '">' +
            '<span class="chk-dot">' + G.icon(it.level === 'error' ? 'alert' : (it.level === 'warn' ? 'warn' : 'info'), 15) + '</span>' +
            '<div class="chk-main"><div class="chk-title">' + esc(it.title) + '</div>' + (it.detail ? '<div class="chk-detail">' + esc(it.detail) + '</div>' : '') + '</div>' +
            '<div class="chk-acts">' + (it.nodeId ? '<button class="btn outline sm" data-chk-locate="' + i + '">' + G.icon('pointer', 13) + ' 定位</button>' : '') + (it.fix ? '<button class="btn outline sm fix" data-chk-fix="' + i + '">' + G.icon('zap', 13) + ' 修复</button>' : '') + '</div></div>';
        }).join('') + '</div>';
      }

      const api = modalApi;
      api.body.innerHTML = html;
      // 底部按钮
      const foot = api.foot;
      foot.innerHTML = '';
      const b1 = document.createElement('button'); b1.className = 'btn outline'; b1.textContent = '重新检查'; b1.addEventListener('click', () => render());
      foot.appendChild(b1);
      if (counts.fixable) {
        const bf = document.createElement('button'); bf.className = 'btn outline'; bf.innerHTML = G.icon('zap', 14) + ' 全部自动修复（' + counts.fixable + '）';
        bf.addEventListener('click', () => applyFixes(lastIssues.filter(x => x.fix), true));
        foot.appendChild(bf);
      }
      const bc = document.createElement('button'); bc.className = 'btn primary'; bc.textContent = '关闭'; bc.addEventListener('click', () => api.close());
      foot.appendChild(bc);

      api.body.onclick = (e) => {
        const chip = e.target.closest('[data-cr]');
        if (chip) { filterRule = chip.dataset.cr; render(); return; }
        const loc = e.target.closest('[data-chk-locate]');
        if (loc) { locate(lastIssues[+loc.dataset.chkLocate]); return; }
        const fx = e.target.closest('[data-chk-fix]');
        if (fx) { const it = lastIssues[+fx.dataset.chkFix]; if (it && it.fix) applyFixes([it], false); return; }
      };
      // 调整高度
      const listEl = api.body.querySelector('.chk-list');
      if (listEl) listEl.scrollTop = 0;
    }

    function locate(it) {
      const doc = G.App.active();
      if (!doc || !it.nodeId) return;
      modalApi.close();
      if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave()) return;
      if (G.App.fullPreview) G.App.toggleFullPreview();
      if (doc.state.mode !== 'edit') G.App.setMode('edit');
      G.App.closePanels();
      let n = doc.nodes.get(it.nodeId);
      if (!n) return;
      if (doc.collapsed && doc.collapsed[doc.chapters[doc.chapOf.get(n.id)] && doc.chapters[doc.chapOf.get(n.id)].id]) G.Chapters.toggleCollapse(doc, doc.chapOf.get(n.id));
      G.Edit.choose(doc, n.id);
      G.reveal(n.id, true);
      G.App.openRightPanel();
    }

    function applyFixes(list, all) {
      const doc = G.App.active();
      if (!doc) return;
      const fixable = list.filter(x => x.fix);
      if (!fixable.length) return;
      if (doc.state.mode !== 'edit') G.App.setMode('edit');
      G.Model.remember(doc);
      let ok = 0, fail = 0;
      fixable.forEach(it => {
        try { it.fix(doc); ok++; } catch (e) { fail++; console.error('fix failed', it, e); }
      });
      G.Render.renderAll(doc);
      G.Model.changed(doc, 'structure');
      U.toast('已修复 ' + ok + ' 项' + (fail ? '，' + fail + ' 项失败' : '') + '（可用 Ctrl+Z 撤销）', fail > 0, 3200);
      render();
      if (all && !lastIssues.some(x => x.fix)) {
        // 全部修复完毕
      }
    }

  function open() {
    const doc = G.App.active();
    if (!doc) { U.toast('请先打开或新建一篇文章', true); return; }
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(open)) return;
    filterRule = 'all';
    modalApi = U.modal({
      title: '发布前检查', wide: true, className: 'check-modal',
      html: '<div class="loading">正在检查…</div>',
      buttons: [{ label: '关闭', cls: 'outline' }]
    });
    render();
  }

  function bind() { /* 事件在每次渲染时绑定 */ }

  G.Check = { open, bind, analyze };
})(window.G = window.G || {});
