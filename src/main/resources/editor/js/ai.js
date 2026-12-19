'use strict';
/* AI 润色辅助：提取原文（Markdown 含图片位置标记 / 纯文本）、生成提示词、导入 AI 修改稿、逐段对比并手动采纳或拒绝。
 * 说明：本模块不联网、不上传任何内容，也不会自动修改文章；只有用户明确点击「应用所选修改」后才会改动正文（且可撤销）。 */
(function (G) {
  const U = G.util, R = G.Runs, esc = G.esc;

  function active() { return G.App.active(); }

  // ---------- 提取 ----------
  function extract(doc) {
    const items = []; // {kind:'chapter'|'p'|'img', node?, text}
    const visit = (n) => {
      if (G.isImage(n)) {
        const desc = (n.alt || n.missingName || '').replace(/[\]\n]/g, ' ').slice(0, 40);
        items.push({ kind: 'img', text: desc });
        return;
      }
      if (G.isText(n)) {
        const t = R.plain(R.runsOf(n));
        // 段内换行保留为一个空格，段落作为整体
        const flat = t.replace(/\s*\n\s*/g, ' ').replace(/[ \t\u00a0]+/g, ' ').trim();
        if (flat) items.push({ kind: 'p', node: n, text: flat });
        return;
      }
      (n.kids || []).forEach(visit);
    };
    (doc.chapters || []).forEach((ch, ci) => {
      if (ch.tag === 'cover') { (ch.kids || []).forEach(visit); return; }
      items.push({ kind: 'chapter', text: ch.name || ('第 ' + (ci + 1) + ' 节'), cover: false });
      visit(ch);
    });
    return items;
  }
  function toMarkdown(doc) {
    const items = extract(doc);
    const out = ['<!-- 起源图文 · AI 润色辅助用文本：请保留【章节：…】与 [图片：…] 标记行不变，只修改正文段落 -->'];
    items.forEach(it => {
      if (it.kind === 'chapter') { out.push(''); out.push('【章节：' + it.text + '】'); }
      else if (it.kind === 'img') out.push('[图片：' + it.text + ']');
      else { out.push(''); out.push(it.text); }
    });
    return out.join('\n').replace(/\n{3,}/g, '\n\n').trim() + '\n';
  }
  function toPlain(doc) {
    return extract(doc).filter(it => it.kind === 'p').map(it => it.text).join('\n');
  }
  function buildPrompt(doc) {
    return [
      '你是一名微信公众号推文编辑助手。下面是一篇来自高校智能车队公众号的推文，请帮我润色修改。',
      '',
      '修改要求：',
      '1. 只做语言层面的润色：让表达更通顺、精炼、有感染力，修正错别字、语病与标点。',
      '2. 不得改变事实信息：人名、队名、时间、地点、比赛成绩、数字、奖项必须保持原意与原值。',
      '3. 保持每段的原意与大致长度，不要合并或拆分段落，不要添加原文没有的事实。',
      '4. 保留【章节：…】与 [图片：…] 开头的标记行，原样输出，不要修改或删除。',
      '5. 输出格式与下面原文完全一致：只输出修改后的全文，不要输出解释、说明或 Markdown 代码块。',
      '',
      '===== 原文开始 =====',
      toMarkdown(doc).replace(/^<!--.*-->\s*/, ''),
      '===== 原文结束 ====='
    ].join('\n');
  }

  // ---------- 解析 AI 返回稿 ----------
  function parseAiText(text) {
    const lines = String(text || '').replace(/\r\n/g, '\n').split('\n');
    const paras = [];
    let buf = '';
    const flush = () => { const t = buf.replace(/\s+/g, ' ').trim(); if (t) paras.push(t); buf = ''; };
    for (let raw of lines) {
      let line = raw.trim();
      if (!line) { flush(); continue; }
      if (/^<!--.*-->$/.test(line)) continue;
      if (/^```/.test(line)) continue;
      if (/^【章节[:：]/.test(line) || /^##\s/.test(line) || /^#\s/.test(line)) { flush(); continue; }
      if (/^\[图片[:：].*\]$/.test(line) || /^〔图片/.test(line) || /^!\[.*\]\(.*\)$/.test(line)) { flush(); continue; }
      // 去掉 AI 可能加上的 Markdown 粗体/行内代码标记
      line = line.replace(/\*\*([^*]+)\*\*/g, '$1').replace(/`([^`]+)`/g, '$1');
      buf += line;
    }
    flush();
    return paras;
  }

  // ---------- 相似度与对齐 ----------
  function norm(s) { return String(s || '').replace(/[\s\u00a0\u3000]+/g, ''); }
  function bigrams(s) {
    const m = new Map();
    for (let i = 0; i < s.length - 1; i++) { const k = s.slice(i, i + 2); m.set(k, (m.get(k) || 0) + 1); }
    return m;
  }
  function similarity(a, b) {
    a = norm(a); b = norm(b);
    if (!a || !b) return 0;
    if (a === b) return 1;
    const A = bigrams(a), B = bigrams(b);
    let inter = 0, total = 0;
    A.forEach((v, k) => { total += v; if (B.has(k)) inter += Math.min(v, B.get(k)); });
    B.forEach(v => { total += v; });
    // 长度差异惩罚
    const lenRatio = Math.min(a.length, b.length) / Math.max(a.length, b.length);
    return total ? (2 * inter / total) * (0.5 + 0.5 * lenRatio) : 0;
  }
  function align(orig, ai) {
    const n = orig.length, m = ai.length;
    // Needleman-Wunsch：score = sim - 0.5；gap = -0.35
    const GAP = -0.35;
    const dp = new Float32Array((n + 1) * (m + 1));
    const bt = new Uint8Array((n + 1) * (m + 1)); // 1=diag 2=up(del orig) 3=left(add ai)
    const W = m + 1;
    for (let i = 1; i <= n; i++) dp[i * W] = i * GAP;
    for (let j = 1; j <= m; j++) dp[j] = j * GAP;
    for (let i = 1; i <= n; i++) {
      for (let j = 1; j <= m; j++) {
        const sim = similarity(orig[i - 1], ai[j - 1]);
        const diag = dp[(i - 1) * W + j - 1] + (sim >= 0.42 ? sim : -2);
        const up = dp[(i - 1) * W + j] + GAP;
        const left = dp[i * W + j - 1] + GAP;
        if (diag >= up && diag >= left) { dp[i * W + j] = diag; bt[i * W + j] = 1; }
        else if (up >= left) { dp[i * W + j] = up; bt[i * W + j] = 2; }
        else { dp[i * W + j] = left; bt[i * W + j] = 3; }
      }
    }
    const ops = [];
    let i = n, j = m;
    while (i > 0 || j > 0) {
      if (i > 0 && j > 0 && bt[i * W + j] === 1) { ops.push({ t: 'pair', oi: i - 1, aj: j - 1 }); i--; j--; }
      else if (i > 0 && (j === 0 || bt[i * W + j] === 2)) { ops.push({ t: 'del', oi: i - 1 }); i--; }
      else { ops.push({ t: 'add', aj: j - 1 }); j--; }
    }
    return ops.reverse();
  }

  // ---------- 改写节点文本（尽量保留局部样式） ----------
  function rewriteNodeRuns(node, newText) {
    const runs = R.runsOf(node);
    const total = R.runsLen(runs);
    if (total === 0 || runs.every(r => !r.style && !r.href)) { R.setRuns(node, [{ text: newText }]); return; }
    const out = [];
    for (let i = 0; i < newText.length; i++) {
      const oi = total ? Math.min(total - 1, Math.floor(i * total / Math.max(1, newText.length))) : 0;
      let pos = 0, src = runs[runs.length - 1];
      for (const r of runs) { const len = (r.text || '').length; if (oi < pos + len) { src = r; break; } pos += len; }
      const prev = out[out.length - 1];
      const c = { text: newText[i] };
      if (src._style !== undefined) c._style = src._style; // noop
      const st = src.style || '', hr = src.href || '';
      if (prev && (prev._st || '') === st && (prev.href || '') === hr) { prev.text += newText[i]; continue; }
      const nr = { text: newText[i] }; if (st) nr.style = st; if (hr) nr.href = hr; out.push(nr);
    }
    out.forEach(r => { delete r._st; });
    R.setRuns(node, R.mergeRuns(out));
  }

  // ---------- 界面 ----------
  let api = null, step = 1, docRef = null, model = null, aiText = '';
  const decisions = new Map(); // key -> 'accept' | 'reject'

  function open() {
    const doc = active();
    if (!doc) { U.toast('请先打开或新建一篇文章', true); return; }
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(open)) return;
    docRef = doc; step = 1; model = null; aiText = ''; decisions.clear();
    api = U.modal({ title: 'AI 润色辅助', xwide: true, className: 'ai-modal', html: '<div id="aiBody"></div>', footer: false });
    render();
  }

  function stepsHtml() {
    const names = ['① 提取原文与提示词', '② 导入 AI 修改稿', '③ 逐段对比与采纳'];
    return '<div class="ai-steps">' + names.map((n, i) => '<button class="ai-step' + (step === i + 1 ? ' active' : (step > i + 1 ? ' done' : '')) + '" data-step="' + (i + 1) + '">' + n + '</button>').join('<i>' + G.icon('chevRight', 13) + '</i>') + '<button class="icon-btn modal-x ai-x" title="关闭">' + G.icon('x', 16) + '</button></div>';
  }

  function render() {
    const doc = docRef;
    const body = api.body.querySelector('#aiBody');
    let html = stepsHtml();
    if (step === 1) {
      const items = extract(doc);
      const paras = items.filter(i => i.kind === 'p').length, imgs = items.filter(i => i.kind === 'img').length, chaps = items.filter(i => i.kind === 'chapter').length;
      const md = toMarkdown(doc);
      html += '<div class="ai-pane"><div class="ai-intro">' + G.icon('info', 15) + '<span>本功能完全在本机离线进行：<b>不会上传文章</b>，也不会自动修改正文。流程：复制提示词与原文 → 粘贴给你常用的 AI 对话工具 → 把 AI 返回的全文粘贴回第 ② 步 → 在第 ③ 步逐段对比并手动采纳。</span></div>' +
        '<div class="ai-stats"><span><b>' + chaps + '</b> 章节</span><span><b>' + paras + '</b> 段落</span><span><b>' + imgs + '</b> 图片标记</span><span>约 <b>' + md.length.toLocaleString('zh-CN') + '</b> 字符</span></div>' +
        '<div class="ai-btns">' +
        '<button class="btn primary" id="aiCopyPrompt">' + G.icon('copy', 15) + ' 复制提示词 + 原文</button>' +
        '<button class="btn outline" id="aiSavePrompt">' + G.icon('download', 15) + ' 导出提示词 (.txt)</button>' +
        '<button class="btn outline" id="aiSaveMd">' + G.icon('download', 15) + ' 导出 Markdown（含图片标记）</button>' +
        '<button class="btn outline" id="aiCopyPlain">' + G.icon('copy', 15) + ' 复制纯文本</button>' +
        '</div>' +
        '<label class="field-label">Markdown 原文预览（含【章节：…】与 [图片：…] 位置标记）</label>' +
        '<textarea id="aiMdPreview" readonly rows="12" spellcheck="false"></textarea>' +
        '<div class="ai-next"><button class="btn primary" data-step="2">下一步：导入 AI 修改稿 ' + G.icon('arrowRight', 14) + '</button></div></div>';
    } else if (step === 2) {
      html += '<div class="ai-pane"><div class="ai-intro">' + G.icon('info', 15) + '<span>把 AI 返回的修改稿全文粘贴到下方（或从 .txt / .md 文件读取）。可以包含【章节：…】、[图片：…] 标记行，也可以只粘贴纯段落文字。</span></div>' +
        '<textarea id="aiInput" rows="16" placeholder="在此粘贴 AI 返回的修改稿全文…" spellcheck="false"></textarea>' +
        '<div class="ai-btns"><button class="btn outline" id="aiReadFile">' + G.icon('folderOpen', 15) + ' 从文本文件读取…</button><span class="tip">原文共 ' + extract(doc).filter(i => i.kind === 'p').length + ' 个段落</span></div>' +
        '<div class="ai-next"><button class="btn outline" data-step="1">' + G.icon('arrowLeft', 14) + ' 上一步</button><button class="btn primary" id="aiCompare">开始逐段对比 ' + G.icon('arrowRight', 14) + '</button></div></div>';
    } else {
      const pairs = model || [];
      const changed = pairs.filter(x => x.kind === 'modified' || x.kind === 'added' || x.kind === 'deleted');
      const accepted = changed.filter(x => decisions.get(x.key) === 'accept').length;
      const rejected = changed.filter(x => decisions.get(x.key) === 'reject').length;
      html += '<div class="ai-pane"><div class="ai-bar"><span class="pill">修改 <b>' + pairs.filter(x => x.kind === 'modified').length + '</b></span><span class="pill add">新增段落 <b>' + pairs.filter(x => x.kind === 'added').length + '</b></span><span class="pill del">疑似删除 <b>' + pairs.filter(x => x.kind === 'deleted').length + '</b></span><span class="pill">未变化 <b>' + pairs.filter(x => x.kind === 'same').length + '</b></span>' +
        '<span class="ai-bar-r"><button class="btn outline sm" id="aiAcceptAll">全部采纳</button><button class="btn outline sm" id="aiRejectAll">全部拒绝</button></span></div>' +
        '<div class="ai-list">';
      if (!changed.length) html += '<div class="empty-tip big">' + G.icon('ok2', 34) + '<p>AI 稿与原文段落完全一致，没有需要采纳的修改。</p></div>';
      pairs.forEach((x, idx) => {
        if (x.kind === 'same') return;
        const dec = decisions.get(x.key) || '';
        const badge = x.kind === 'modified' ? '<span class="ai-badge mod">修改</span>' : (x.kind === 'added' ? '<span class="ai-badge add">新增段落</span>' : '<span class="ai-badge del">AI 稿中未出现（疑似删除）</span>');
        let content = '';
        if (x.kind === 'modified') {
          content = '<div class="ai-diff">' + G.Diff.diffChars(x.oldText, x.newText).map(o => o.t === 'eq' ? esc(o.text) : (o.t === 'ins' ? '<ins>' + esc(o.text) + '</ins>' : '<del>' + esc(o.text) + '</del>')).join('') + '</div>' +
            '<div class="ai-new"><span class="ai-new-l">AI 改写：</span>' + esc(x.newText) + '</div>';
        } else if (x.kind === 'added') {
          content = '<div class="ai-new add">' + esc(x.newText) + '</div><p class="tip">采纳后将在对应位置插入一个与正文格式一致的新段落。</p>';
        } else {
          content = '<div class="ai-old"><del>' + esc(x.oldText) + '</del></div><p class="tip">采纳后将从文章中删除此段落（可用 Ctrl+Z 撤销）。</p>';
        }
        html += '<div class="ai-item ' + x.kind + (dec ? ' decided ' + dec : '') + '" data-ai="' + idx + '">' +
          '<div class="ai-item-head">' + badge + '<span class="ai-item-pos">' + esc(x.posLabel || '') + '</span>' +
          '<span class="ai-item-acts"><button class="btn sm ' + (dec === 'accept' ? 'primary' : 'outline') + '" data-aiacc="' + idx + '">' + G.icon('check', 13) + ' 采纳</button><button class="btn sm ' + (dec === 'reject' ? 'danger solid' : 'outline') + '" data-airej="' + idx + '">' + G.icon('x', 13) + ' 拒绝</button></span></div>' +
          '<div class="ai-item-body">' + content + '</div></div>';
      });
      html += '</div><div class="ai-foot"><span class="tip">已决定：采纳 ' + accepted + ' · 拒绝 ' + rejected + ' · 待决定 ' + (changed.length - accepted - rejected) + '</span>' +
        '<span class="ai-foot-r"><button class="btn outline" data-step="2">' + G.icon('arrowLeft', 14) + ' 返回导入</button><button class="btn primary" id="aiApply"' + (accepted ? '' : ' disabled') + '>' + G.icon('check', 15) + ' 应用所选修改（' + accepted + '）</button></span></div></div>';
    }
    body.innerHTML = html;
    bindBody(body);
  }

  function bindBody(body) {
    const doc = docRef;
    body.querySelectorAll('.ai-x').forEach(b => b.addEventListener('click', () => api.close()));
    body.querySelectorAll('[data-step]').forEach(b => b.addEventListener('click', () => {
      const target = +b.dataset.step;
      if (target === 2 && step === 1) { api.body.querySelector('#aiInput') && 0; }
      if (target === 3) return;
      if (step === 2 && target === 1) { const inp = api.body.querySelector('#aiInput'); if (inp) aiText = inp.value; }
      step = target; render();
      if (step === 2) { const inp = api.body.querySelector('#aiInput'); if (inp) { inp.value = aiText; inp.focus(); } }
    }));
    if (step === 1) {
      const mdEl = body.querySelector('#aiMdPreview'); mdEl.value = toMarkdown(doc);
      body.querySelector('#aiCopyPrompt').addEventListener('click', () => { G.Bridge.copyText(buildPrompt(doc)); U.toast('已复制提示词与原文，可粘贴到任意 AI 对话工具'); });
      body.querySelector('#aiSavePrompt').addEventListener('click', () => { const r = G.Bridge.exportTextFile(G.App.shortTitleOf(doc) + '_AI提示词.txt', buildPrompt(doc), 'text'); if (r && r.ok) U.toast('已导出：' + r.path, false, 3600); else if (r && !r.canceled) U.toast('导出失败：' + (r.error || ''), true); });
      body.querySelector('#aiSaveMd').addEventListener('click', () => { const r = G.Bridge.exportTextFile(G.App.shortTitleOf(doc) + '_原文.md', toMarkdown(doc), 'md'); if (r && r.ok) U.toast('已导出：' + r.path, false, 3600); else if (r && !r.canceled) U.toast('导出失败：' + (r.error || ''), true); });
      body.querySelector('#aiCopyPlain').addEventListener('click', () => { G.Bridge.copyText(toPlain(doc)); U.toast('已复制纯文本'); });
    } else if (step === 2) {
      const inp = body.querySelector('#aiInput');
      inp.addEventListener('input', () => { aiText = inp.value; });
      body.querySelector('#aiReadFile').addEventListener('click', () => {
        const r = G.Bridge.readTextFile('text');
        if (r && r.ok) { aiText = r.content || ''; inp.value = aiText; U.toast('已读取：' + r.name); }
        else if (r && !r.canceled) U.toast('读取失败：' + (r.error || ''), true);
      });
      body.querySelector('#aiCompare').addEventListener('click', () => {
        aiText = inp.value;
        const paras = parseAiText(aiText);
        if (!paras.length) { U.toast('请先粘贴 AI 返回的修改稿', true); return; }
        const orig = extract(doc).filter(i => i.kind === 'p');
        if (!orig.length) { U.toast('当前文章没有可比对的文字段落', true); return; }
        const ops = align(orig.map(x => x.text), paras);
        const pairs = [];
        let chapLabel = '';
        // 计算每个原文段落所在章节标签
        const chapOf = {};
        doc.chapters.forEach((ch, ci) => G.Model.walk(ch, n => { chapOf[n.id] = ch.tag === 'cover' ? '题图' : (ch.name || ('第 ' + (ci + 1) + ' 节')); }));
        ops.forEach(op => {
          if (op.t === 'pair') {
            const o = orig[op.oi], nt = paras[op.aj];
            const same = norm(o.text) === norm(nt);
            pairs.push({ kind: same ? 'same' : 'modified', key: 'p' + op.oi, nodeId: o.node.id, oldText: o.text, newText: nt, posLabel: '「' + (chapOf[o.node.id] || '') + '」', afterNodeId: o.node.id });
          } else if (op.t === 'del') {
            const o = orig[op.oi];
            pairs.push({ kind: 'deleted', key: 'p' + op.oi, nodeId: o.node.id, oldText: o.text, posLabel: '「' + (chapOf[o.node.id] || '') + '」' });
          } else {
            // 新增段落：挂在前一个 pair 的原节点之后
            const prevPair = pairs.length ? pairs[pairs.length - 1] : null;
            const afterId = prevPair && prevPair.afterNodeId ? prevPair.afterNodeId : (orig[0] ? orig[0].node.id : null);
            pairs.push({ kind: 'added', key: 'a' + op.aj, newText: paras[op.aj], posLabel: '「' + (chapOf[afterId] || '') + '」', afterNodeId: afterId, beforeNodeId: null });
          }
        });
        model = pairs; decisions.clear(); step = 3; render();
      });
    } else {
      const pairs = model || [];
      body.querySelectorAll('[data-aiacc]').forEach(b => b.addEventListener('click', () => { const idx = +b.dataset.aiacc; const x = pairs[idx]; decisions.set(x.key, decisions.get(x.key) === 'accept' ? null : 'accept'); render(); }));
      body.querySelectorAll('[data-airej]').forEach(b => b.addEventListener('click', () => { const idx = +b.dataset.airej; const x = pairs[idx]; decisions.set(x.key, decisions.get(x.key) === 'reject' ? null : 'reject'); render(); }));
      const aa = body.querySelector('#aiAcceptAll'); if (aa) aa.addEventListener('click', () => { pairs.forEach(x => { if (x.kind !== 'same') decisions.set(x.key, 'accept'); }); render(); });
      const ar = body.querySelector('#aiRejectAll'); if (ar) ar.addEventListener('click', () => { pairs.forEach(x => { if (x.kind !== 'same') decisions.set(x.key, 'reject'); }); render(); });
      const ap = body.querySelector('#aiApply'); if (ap) ap.addEventListener('click', applyDecisions);
      // 保持滚动位置
    }
  }

  function applyDecisions() {
    const doc = docRef;
    const pairs = model || [];
    if (!doc || G.App.active() !== doc) { U.toast('文档已切换，无法应用', true); return; }
    const accepted = pairs.filter(x => x.kind !== 'same' && decisions.get(x.key) === 'accept');
    if (!accepted.length) { U.toast('尚未采纳任何修改', true); return; }
    G.Model.remember(doc);
    // 1) 先处理修改与原位替换
    let modified = 0, added = 0, deleted = 0;
    accepted.forEach(x => {
      if (x.kind === 'modified') {
        const n = doc.nodes.get(x.nodeId);
        if (n) { rewriteNodeRuns(n, x.newText); modified++; }
      }
    });
    // 2) 删除
    accepted.filter(x => x.kind === 'deleted').forEach(x => {
      const n = doc.nodes.get(x.nodeId);
      if (n && doc.nodes.has(n.id)) { try { G.Edit.removeFromTree(doc, n); deleted++; } catch (e) { } }
    });
    // 3) 新增：按顺序插入在 afterNodeId 之后
    accepted.filter(x => x.kind === 'added').forEach(x => {
      const after = doc.nodes.get(x.afterNodeId);
      const style = x.afterNodeId && after ? (after.style || doc.bodyStyle || 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;') : (doc.bodyStyle || 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;');
      const node = { id: G.Model.newNodeId(doc, 'n'), tag: x.afterNodeId && after && after.tag === 'li' ? 'p' : (x.afterNodeId && after && /^h[1-6]$/.test(after.tag || '') ? 'p' : 'p'), style, orig: style, text: x.newText };
      try {
        if (x.afterNodeId && doc.nodes.has(x.afterNodeId)) { G.Edit.insertAfterBlock(doc, doc.nodes.get(x.afterNodeId), node); added++; }
        else {
          const ch = doc.chapters[doc.chapters.length - 1];
          if (ch) { const block = G.Model.blockFor(doc, x.afterNodeId) || null; (block || ch).kids.push(node); added++; }
        }
      } catch (e) { console.warn('insert ai paragraph failed', e); }
    });
    G.Render.renderAll(doc);
    G.Model.changed(doc, 'structure');
    api.close();
    U.toast('已应用 AI 修改：改写 ' + modified + ' 段，新增 ' + added + ' 段，删除 ' + deleted + ' 段（可用 Ctrl+Z 撤销）', false, 4200);
    decisions.clear(); model = null;
  }

  G.AI = { open, extract, toMarkdown, toPlain, buildPrompt, parseAiText, align, similarity };
})(window.G = window.G || {});
