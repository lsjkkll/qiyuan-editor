'use strict';
/* 导出与同步：单文件 HTML、HTML+素材文件夹、公众号粘贴版、可编辑工程、高清长图 PNG/JPG、PDF、复制到公众号。 */
(function (G) {
  const U = G.util, esc = G.esc;
  let bound = false;

  function safeName(s) { return String(s || '文章').replace(/[\\/:*?"<>|\r\n\t]/g, '_').trim().slice(0, 60) || '文章'; }

  function defaults() {
    const d = G.App.active();
    const s = G.App.settings || {};
    return {
      quality: s.exportQuality != null ? s.exportQuality : 0.92,
      maxSide: 0,
      imgWidth: 750,
      scale: 2,
      fileName: safeName((d && d.title) || '文章')
    };
  }

  function optInputs() {
    const root = document.getElementById('exportOpts');
    const get = (id, def) => { const e = root && root.querySelector('#' + id); return e ? e.value : def; };
    return {
      quality: parseFloat(get('expQuality', '0.92')),
      maxSide: parseInt(get('expMax', '0'), 10) || 0,
      imgWidth: parseInt(get('expImgWidth', '750'), 10) || 750,
      scale: parseInt(get('expScale', '2'), 10) || 2,
      pdfScale: parseFloat(get('expPdfScale', '1.5')) || 1.5,
      fileName: safeName(get('expName', '文章'))
    };
  }

  function buildDialogHtml() {
    const d = defaults();
    const s = G.App.settings || {};
    const q = s.exportQuality != null ? s.exportQuality : 0.92;
    const opt = (v, t, cur) => '<option value="' + v + '"' + (String(cur) === String(v) ? ' selected' : '') + '>' + t + '</option>';
    return '<div class="exp-grid">' +
      '<button class="exp-card" data-exp="singleHtml"><i>' + G.icon('html', 22) + '</i><b>单文件 HTML</b><small>图片以 Base64 内嵌在一个 .html 中，离线双击即可在任何浏览器打开</small></button>' +
      '<button class="exp-card" data-exp="htmlFolder"><i>' + G.icon('folder', 22) + '</i><b>HTML + 素材文件夹</b><small>生成 index.html 与 images/ 文件夹，适合上传到网站或服务器</small></button>' +
      '<button class="exp-card" data-exp="pasteKit"><i>' + G.icon('archive', 22) + '</i><b>公众号粘贴版（正文 + 编号图片 + 清单）</b><small>当公众号编辑器过滤直接粘贴的图片时使用：按编号依次上传图片</small></button>' +
      '<button class="exp-card" data-exp="project"><i>' + G.icon('save', 22) + '</i><b>可编辑工程文件（.geditor）</b><small>完整保存文字、样式和图片，可拷到另一台电脑继续编辑</small></button>' +
      '<button class="exp-card" data-exp="longPng"><i>' + G.icon('photo', 22) + '</i><b>高清长图 PNG</b><small>无损整篇长图，适合存档或发布到其他平台</small></button>' +
      '<button class="exp-card" data-exp="longJpg"><i>' + G.icon('photo', 22) + '</i><b>高清长图 JPG</b><small>体积更小的整篇长图，可调质量</small></button>' +
      '<button class="exp-card" data-exp="pdf"><i>' + G.icon('pdf', 22) + '</i><b>PDF 文档</b><small>按 A4 分页的只读 PDF，适合打印或提交审核</small></button>' +
      '</div>' +
      '<div id="exportOpts" class="exp-opts">' +
      '<div class="row"><label>文件名</label><input id="expName" type="text" value="' + esc(d.fileName) + '" maxlength="80"><span class="unit">.html / .geditor 等扩展名自动添加</span></div>' +
      '<div class="row"><label>图片质量</label><select id="expQuality">' + opt('1', '原图（不压缩）', q) + opt('0.92', '92%（推荐）', q) + opt('0.85', '85%', q) + opt('0.75', '75%（更小）', q) + '</select><span class="unit">用于 HTML 内嵌图与长图 JPG</span></div>' +
      '<div class="row"><label>图片最长边</label><select id="expMax">' + opt('0', '不缩放（保持原尺寸）', 0) + opt('2000', '2000 px', 0) + opt('1280', '1280 px', 0) + opt('1080', '1080 px', 0) + '</select><span class="unit">用于 HTML 导出</span></div>' +
      '<div class="row"><label>长图 / PDF 宽度</label><select id="expImgWidth">' + opt('750', '750 px（公众号标准）', 750) + opt('1080', '1080 px（高清）', 750) + opt('390', '390 px（手机 1x）', 750) + '</select></div>' +
      '<div class="row"><label>长图清晰度</label><select id="expScale">' + opt('2', '2 倍（推荐）', 2) + opt('1', '1 倍（最小）', 2) + opt('3', '3 倍（超清，文件较大）', 2) + '</select></div>' +
      '<div class="row"><label>PDF 清晰度</label><select id="expPdfScale">' + opt('1.5', '1.5 倍（推荐）', 1.5) + opt('1', '1 倍', 1.5) + opt('2', '2 倍', 1.5) + '</select></div>' +
      '</div>' +
      '<p class="tip">导出只读取当前文章，不会修改原文件。选择文件夹的导出方式会在完成后提示保存位置。</p>';
  }

  function open() {
    const d = G.App.active();
    if (!d) { U.toast('请先打开或新建一篇文章', true); return; }
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(open)) return;
    U.modal({
      title: '导出与发布', wide: true, html: buildDialogHtml(),
      buttons: [{ label: '关闭', cls: 'outline' }],
      onOpen(api) {
        api.body.addEventListener('click', e => {
          const c = e.target.closest('[data-exp]');
          if (!c) return;
          runExport(c.dataset.exp, optInputs());
        });
      }
    });
  }

  function onExportDone(payloadJson) {
    let r; try { r = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson; } catch (e) { r = { ok: false, error: '返回数据错误' }; }
    if (!r) return;
    if (r.canceled) return;
    if (r.ok) {
      const api = U.modal({
        title: '导出完成',
        html: '<div class="ok-badge">' + G.icon('ok2', 34) + '</div><p class="ok-line">' + esc(r.message || '导出成功') + '</p>' + (r.path ? '<p class="kv-path">' + esc(r.path) + '</p>' : '') + (r.details ? '<ul class="rep-list">' + r.details.map(x => '<li>' + esc(x) + '</li>').join('') + '</ul>' : ''),
        buttons: [{ label: '关闭', cls: 'outline' }]
      });
      if (r.path) {
        const b = document.createElement('button');
        b.className = 'btn primary'; b.textContent = '打开所在文件夹';
        b.addEventListener('click', () => { G.Bridge.showItemInFolder(r.path); api.close(); });
        api.foot.insertBefore(b, api.foot.firstChild);
      }
      U.toast(r.message || '导出完成', false, 3000);
    } else {
      U.modal({ title: '导出未完成', html: '<p>' + esc(r.error || '未知错误') + '</p><p class="tip">如果问题持续出现，请尝试降低长图清晰度或图片质量后重试。</p>' });
    }
  }

  function gatherArticle(doc) {
    return { html: G.Render.writeArticle(doc), plain: G.Render.plainText(doc), css: doc.exportCss || '', title: doc.title || '未命名文章' };
  }

  function runExport(kind, o) {
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(() => runExport(kind, o))) return;
    const doc = G.App.active();
    if (!doc) return;
    if (G.App.splitOn) G.App.toggleSplit();
    const a = gatherArticle(doc);
    const base = {
      fileName: o.fileName, quality: o.quality, maxSide: o.maxSide, imgWidth: o.imgWidth, scale: o.scale, pdfScale: o.pdfScale,
      css: a.css, author: (G.App.settings && G.App.settings.author) || '华东交通大学 Genesis 起源智能车队'
    };
    try {
      // 单文件 HTML / HTML+素材文件夹 / 公众号粘贴版 / 长图 / PDF 均在后台线程执行，完成后通过 onExportDone 回调
      if (kind === 'singleHtml') {
        U.toast('正在导出单文件 HTML，请稍候…（图片较多时需要十余秒）', false, 4500);
        G.Bridge.call('exportSingleHtml', [doc.id, a.html, a.title, JSON.stringify(Object.assign({}, base, { embed: true }))]);
      } else if (kind === 'htmlFolder') {
        U.toast('正在导出 HTML + 素材文件夹，请稍候…', false, 4500);
        G.Bridge.call('exportHtmlFolder', [doc.id, a.html, a.title, a.css, JSON.stringify(base)]);
      } else if (kind === 'pasteKit') {
        U.toast('正在导出公众号粘贴版，请稍候…', false, 4500);
        G.Bridge.call('exportPasteKit', [doc.id, a.html, a.title, a.plain]);
      } else if (kind === 'project') {
        G.App.saveActive(true);
      } else if (kind === 'longPng' || kind === 'longJpg') {
        U.toast('正在生成高清长图，请稍候…', false, 4000);
        G.Bridge.call('exportLongImage', [doc.id, JSON.stringify(Object.assign({}, base, { format: kind === 'longPng' ? 'png' : 'jpg', fileName: o.fileName + '_长图' }))]);
      } else if (kind === 'pdf') {
        U.toast('正在生成 PDF，请稍候…', false, 4000);
        G.Bridge.call('exportPdf', [doc.id, JSON.stringify(Object.assign({}, base, { fileName: o.fileName + '.pdf' }))]);
      }
    } catch (e) {
      U.toast('导出失败：' + e.message, true, 4500);
    }
  }

  // ---------------- 复制到公众号 ----------------
  function copyWechat() {
    const doc = G.App.active();
    if (!doc) { U.toast('请先打开或新建一篇文章', true); return; }
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(copyWechat)) return;
    if (doc.state.mode !== 'edit' && doc.state.mode !== 'read') return;
    const a = gatherArticle(doc);
    const res = G.Bridge.copyWechat(doc.id, a.html, a.plain);
    if (!res) { U.toast('复制失败：宿主不可用', true); return; }
    if (!res.ok) { U.toast('复制失败：' + (res.error || '未知错误'), true, 4500); return; }
    const missing = res.missing || 0;
    const imgs = res.images || 0;
    if (missing > 0) {
      U.modal({
        title: '已复制文字，但有 ' + missing + ' 张图片缺失',
        html: '<p>正文与其余 ' + imgs + ' 张图片已写入剪贴板，可以直接在公众号编辑器正文区按 Ctrl+V 粘贴。</p><p class="tip">缺失的图片（未下载或未关联）以占位提示显示。建议先点击正文中的缺失占位框补齐图片，或在提示中选择导出「公众号粘贴版」手动补传。</p>',
        buttons: [{ label: '知道了', cls: 'outline' }, { label: '导出公众号粘贴版…', cls: 'primary', onClick: () => {
            setTimeout(() => { const r = G.Bridge.exportPasteKit(doc.id, a.html, doc.title, a.plain); if (r) onExportDone(r); }, 150);
          } }]
      });
    } else {
      U.toast('已复制 ' + imgs + ' 张图片与全文，可直接粘贴到公众号编辑器（也可用导出的粘贴版手动补图）', false, 4200);
    }
  }

  function openMenu(anchor) {
    const doc = G.App.active();
    if (!doc) return;
    U.showMenu(anchor, [
      { label: '导出对话框…', icon: 'download', shortcut: 'Ctrl+E', onClick: () => open() },
      { separator: true },
      { label: '单文件 HTML', icon: 'html', onClick: () => runExport('singleHtml', defaults()) },
      { label: 'HTML + 素材文件夹', icon: 'folder', onClick: () => runExport('htmlFolder', defaults()) },
      { label: '公众号粘贴版（正文 + 编号图片 + 清单）', icon: 'archive', onClick: () => runExport('pasteKit', defaults()) },
      { label: '可编辑工程文件（.geditor）', icon: 'save', onClick: () => G.App.saveActive(true) },
      { separator: true },
      { label: '高清长图 PNG', icon: 'photo', onClick: () => runExport('longPng', defaults()) },
      { label: '高清长图 JPG', icon: 'photo', onClick: () => runExport('longJpg', defaults()) },
      { label: 'PDF 文档', icon: 'pdf', onClick: () => runExport('pdf', defaults()) },
      { separator: true },
      { label: '复制到公众号（带格式）', icon: 'copy', onClick: () => copyWechat() }
    ], { alignRight: true });
  }

  function bind() {
    if (bound) return; bound = true;
    window.__exportDone = onExportDone;
  }

  G.ExportUI = { open, openMenu, copyWechat, bind, onExportDone, runExport };
})(window.G = window.G || {});
