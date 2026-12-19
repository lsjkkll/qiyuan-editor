'use strict';
/* 模板：内置「起源」标准推文模板、自定义模板（保存当前文章）、导入导出 .gtpl、使用模板新建或追加。 */
(function (G) {
  const U = G.util, R = G.Runs, esc = G.esc;
  let list = [], current = null;

  function active() { return G.App.active(); }

  // ---------- 占位图生成（Canvas） ----------
  function genCoverDataUrl() {
    try {
      const W = 750, H = 938;
      const c = document.createElement('canvas'); c.width = W; c.height = H;
      const x = c.getContext('2d');
      const g = x.createLinearGradient(0, 0, W, H);
      g.addColorStop(0, '#1e63dc'); g.addColorStop(0.55, '#185bd4'); g.addColorStop(1, '#0b3a8f');
      x.fillStyle = g; x.fillRect(0, 0, W, H);
      // 淡蓝网格
      x.strokeStyle = 'rgba(255,255,255,0.09)'; x.lineWidth = 2;
      for (let i = 0; i <= W; i += 50) { x.beginPath(); x.moveTo(i, 0); x.lineTo(i, H); x.stroke(); }
      for (let j = 0; j <= H; j += 50) { x.beginPath(); x.moveTo(0, j); x.lineTo(W, j); x.stroke(); }
      // 光斑
      const rg = x.createRadialGradient(620, 180, 10, 620, 180, 330);
      rg.addColorStop(0, 'rgba(142,227,208,0.45)'); rg.addColorStop(1, 'rgba(142,227,208,0)');
      x.fillStyle = rg; x.fillRect(0, 0, W, H);
      // 品牌标记
      x.fillStyle = '#ffffff'; x.font = '700 30px "Microsoft YaHei",sans-serif'; x.textBaseline = 'top';
      x.fillText('Genesis', 56, 54);
      x.fillStyle = '#a7d6ff'; x.font = '500 24px "Microsoft YaHei",sans-serif';
      x.fillText('起源智能车队', 190, 60);
      // 大标题
      x.fillStyle = 'rgba(255,255,255,0.96)'; x.font = '800 118px "Microsoft YaHei",sans-serif';
      x.fillText('起源图文', 52, 330);
      x.fillStyle = '#a7d6ff'; x.font = '600 40px "Microsoft YaHei",sans-serif';
      x.fillText('GENESIS  ·  TEAM  ARTICLE', 58, 492);
      // 底部说明
      x.fillStyle = 'rgba(255,255,255,0.85)'; x.font = '500 26px "Microsoft YaHei",sans-serif';
      x.fillText('4 : 5 题图占位（750 × 938）', 56, 812);
      x.fillStyle = 'rgba(255,255,255,0.62)'; x.font = '400 22px "Microsoft YaHei",sans-serif';
      x.fillText('点击图片 → 右侧「替换图片」换成活动照片即可', 56, 856);
      return c.toDataURL('image/png');
    } catch (e) { console.warn('genCover failed', e); return null; }
  }
  function genQrDataUrl() {
    try {
      const S = 360;
      const c = document.createElement('canvas'); c.width = S; c.height = S;
      const x = c.getContext('2d');
      x.fillStyle = '#ffffff'; x.fillRect(0, 0, S, S);
      x.strokeStyle = '#dbe4f0'; x.lineWidth = 3; x.strokeRect(1.5, 1.5, S - 3, S - 3);
      // 占位方格纹理
      x.fillStyle = '#e8effa';
      const rnd = (seed) => { let s = seed; return () => { s = (s * 9301 + 49297) % 233280; return s / 233280; }; };
      const r = rnd(20261217);
      for (let i = 0; i < 11; i++) for (let j = 0; j < 11; j++) { if (r() > 0.52) { x.fillRect(64 + i * 21, 64 + j * 21, 17, 17); } }
      // 三个定位角
      x.fillStyle = '#185bd4';
      const eye = (px, py) => { x.fillRect(px, py, 62, 62); x.fillStyle = '#fff'; x.fillRect(px + 10, py + 10, 42, 42); x.fillStyle = '#185bd4'; x.fillRect(px + 19, py + 19, 24, 24); };
      eye(52, 52); eye(246, 52); eye(52, 246);
      // 中央标识
      x.fillStyle = '#ffffff'; x.fillRect(140, 140, 80, 80);
      x.fillStyle = '#185bd4'; x.beginPath(); x.arc(180, 180, 30, 0, Math.PI * 2); x.fill();
      x.fillStyle = '#ffffff'; x.font = '700 30px "Microsoft YaHei",sans-serif'; x.textAlign = 'center'; x.textBaseline = 'middle';
      x.fillText('起', 180, 181);
      x.textAlign = 'left'; x.textBaseline = 'alphabetic';
      return c.toDataURL('image/png');
    } catch (e) { console.warn('genQr failed', e); return null; }
  }
  function genTextCoverDataUrl(title) {
    try {
      const W = 750, H = 400;
      const c = document.createElement('canvas'); c.width = W; c.height = H;
      const x = c.getContext('2d');
      const g = x.createLinearGradient(0, 0, W, 0);
      g.addColorStop(0, '#185bd4'); g.addColorStop(1, '#2b7ae8');
      x.fillStyle = g; x.fillRect(0, 0, W, H);
      x.strokeStyle = 'rgba(255,255,255,0.14)'; x.lineWidth = 2;
      for (let i = 0; i < W; i += 40) { x.beginPath(); x.moveTo(i, 0); x.lineTo(i, H); x.stroke(); }
      for (let j = 0; j < H; j += 40) { x.beginPath(); x.moveTo(0, j); x.lineTo(W, j); x.stroke(); }
      x.fillStyle = '#fff'; x.font = '700 46px "Microsoft YaHei",sans-serif'; x.textBaseline = 'middle';
      x.fillText((title || '活动标题').slice(0, 14), 48, H / 2 - 18);
      x.fillStyle = 'rgba(255,255,255,0.8)'; x.font = '400 22px "Microsoft YaHei",sans-serif';
      x.fillText('在此替换为活动题图（建议 750 × 400）', 50, H / 2 + 44);
      return c.toDataURL('image/png');
    } catch (e) { return null; }
  }

  // ---------- 内置模板 ----------
  // 样式的统一约定（全部内联，确保复制到公众号后外观一致）
  const T = {
    p: 'margin:0 0 18px;font-size:16px;line-height:1.8;text-indent:2em;color:#1d1d1f;letter-spacing:.2px;',
    h2: 'margin:34px 0 14px;font-size:20px;line-height:1.4;font-weight:700;color:#15467c;',
    card: 'margin:22px 0 0;padding:3px 0;',
    small: 'margin:0 0 12px;font-size:13px;line-height:1.7;color:#6b788c;'
  };
  function chHead(num, title) {
    // 蓝色章节编号 + 标题 + 细分隔线
    return {
      id: 'tplhead', tag: 'section', style: 'margin:38px 0 16px;display:flex;align-items:center;',
      kids: [
        { id: 'tplhead1', tag: 'p', style: 'margin:0;padding:0;text-indent:0;flex:0 0 auto;', runs: [{ text: num, style: 'font-size:15px;font-weight:700;color:#ffffff;background-color:#185bd4;letter-spacing:1px;' }] },
        { id: 'tplhead2', tag: 'p', style: 'margin:0 0 0 10px;padding:0;text-indent:0;flex:0 0 auto;', runs: [{ text: title, style: 'font-size:19px;font-weight:700;color:#15467c;letter-spacing:.5px;' }] }
      ]
    };
  }
  function builtinGenesis() {
    return {
      id: 'genesis', name: '起源 · 标准推文模板', builtin: true, category: '内置模板',
      desc: '起源智能车队标准推文版式：4:5 题图、淡蓝网格、蓝色章节编号、16px/1.8 首行缩进正文、双列赛道元素、比赛成绩表、通栏合影、深色结尾、关注模块与编辑审核署名。',
      doc: {
        title: '在这里输入推文标题 —— 起源智能车队',
        bodyStyle: T.p,
        exportCss: 'body{margin:0;background-color:#e9eff8;background-image:linear-gradient(#d7e4f7 1px,transparent 1px),linear-gradient(90deg,#d7e4f7 1px,transparent 1px);background-size:24px 24px;}\nmain{max-width:680px;margin:auto;background-color:#f5f8fd;background-image:linear-gradient(#e3ecf9 1px,transparent 1px),linear-gradient(90deg,#e3ecf9 1px,transparent 1px);background-size:24px 24px;box-shadow:0 0 34px #21354a12}\nmain{overflow-wrap:anywhere}',
        chapters: [
          { id: 'c0', tag: 'cover', name: '题图', kids: [
            { id: 'cov1', tag: 'section', style: 'padding:0;', kids: [
              { id: 'cov1a', style: 'margin:0;display:block;width:100%;', pic: '@gen:cover', alt: '4:5 题图（点击替换为活动照片）', _img: true }
            ] },
            { id: 'cov2', tag: 'section', style: 'padding:26px 22px 6px;', kids: [
              { id: 'covTitle', tag: 'h1', style: 'margin:0 0 10px;font-size:24px;line-height:1.38;font-weight:700;color:#12325f;letter-spacing:.3px;text-indent:0;', text: '在这里输入推文标题' },
              { id: 'covSub', tag: 'p', style: 'margin:0 0 8px;font-size:14px;line-height:1.7;color:#5b6b82;text-indent:0;letter-spacing:.4px;', text: '副标题：用一句话概括本次活动亮点（可删除）' },
              { id: 'covMeta', tag: 'p', style: 'margin:0;font-size:12.5px;line-height:1.7;color:#8a97ab;text-indent:0;', text: '起源智能车队 · 2026 年 12 月' }
            ] }
          ] },
          { id: 'c1', tag: 'section', name: '01 导语', style: 'padding:6px 22px 22px;', kids: [
            chHead('01', '导语'),
            { id: 'p1', tag: 'p', style: T.p, text: '在这里写一段导语，用两三句话交代时间、地点、事件与意义，吸引读者继续往下阅读。' }
          ] },
          { id: 'c2', tag: 'section', name: '02 赛事介绍', style: 'padding:6px 22px 22px;background-color:#ffffff;', kids: [
            chHead('02', '赛事介绍'),
            { id: 'p2', tag: 'p', style: T.p, text: '介绍赛事背景、主办方、赛制与参赛规模。' },
            { id: 'p3', tag: 'p', style: T.p, text: '这一段保持普通正文格式，作为后续排版的参照。' }
          ] },
          { id: 'c3', tag: 'section', name: '03 赛道元素介绍', style: 'padding:6px 22px 22px;', kids: [
            chHead('03', '赛道元素介绍'),
            { id: 'p4', tag: 'p', style: T.p, text: '用双列卡片介绍本次比赛涉及的核心赛道元素（下表为两列示例，可在右侧表格面板增删行列）：' },
            { id: 'tbl3', tag: 'table', style: 'width:100%;border-collapse:collapse;table-layout:fixed;margin:16px 0 8px;font-family:-apple-system,BlinkMacSystemFont,Microsoft YaHei,sans-serif;', kids: [
              { id: 'thead3', tag: 'thead', kids: [ { id: 'tr3h', tag: 'tr', kids: [
                { id: 'th3a', tag: 'th', style: 'box-sizing:border-box;width:28%;padding:10px 8px;font-size:14px;font-weight:600;color:#ffffff;background-color:#185bd4;border-bottom:1px solid #185bd4;line-height:1.55;text-align:left;', text: '赛道元素' },
                { id: 'th3b', tag: 'th', style: 'box-sizing:border-box;width:72%;padding:10px 8px;font-size:14px;font-weight:600;color:#ffffff;background-color:#185bd4;border-bottom:1px solid #185bd4;line-height:1.55;text-align:left;', text: '说明' }
              ] } ] },
              { id: 'tbody3', tag: 'tbody', kids: [
                { id: 'tr3a', tag: 'tr', kids: [
                  { id: 'td3a1', tag: 'td', style: 'box-sizing:border-box;padding:10px 8px;font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f1f6fc;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '摄像头' },
                  { id: 'td3a2', tag: 'td', style: 'box-sizing:border-box;padding:10px 8px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '识别赛道边线与元素，用于循迹与元素判断。' }
                ] },
                { id: 'tr3b', tag: 'tr', kids: [
                  { id: 'td3b1', tag: 'td', style: 'box-sizing:border-box;padding:10px 8px;font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f7faff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '电磁传感器' },
                  { id: 'td3b2', tag: 'td', style: 'box-sizing:border-box;padding:10px 8px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#fbfdff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '采集赛道电磁信号，辅助完成稳定循迹。' }
                ] }
              ] }
            ] }
          ] },
          { id: 'c4', tag: 'section', name: '04 比赛现场', style: 'padding:6px 22px 22px;', kids: [
            chHead('04', '比赛现场'),
            { id: 'p5', tag: 'p', style: T.p, text: '描述比赛过程与现场情况。可在段落中选中部分文字，单独设置加粗或颜色。' },
            { id: 'p6', tag: 'p', style: 'margin:0 0 4px;font-size:13px;line-height:1.6;color:#6b788c;text-align:center;text-indent:0;', text: '▲ 图片说明：点击图片可替换、裁剪或调整宽度' }
          ] },
          { id: 'c5', tag: 'section', name: '05 比赛成绩', style: 'padding:6px 22px 22px;background-color:#ffffff;', kids: [
            chHead('05', '比赛成绩'),
            { id: 'p7', tag: 'p', style: T.p, text: '以下为示例成绩表，可在右侧表格面板中增删行、合并单元格或粘贴 Excel 表格后排序：' },
            { id: 'tbl5', tag: 'table', style: 'width:100%;border-collapse:collapse;table-layout:fixed;margin:14px 0 8px;font-family:-apple-system,BlinkMacSystemFont,Microsoft YaHei,sans-serif;', kids: [
              { id: 'thead5', tag: 'thead', kids: [ { id: 'tr5h', tag: 'tr', kids: [
                { id: 'th5a', tag: 'th', style: 'box-sizing:border-box;width:20%;padding:10px 7px;font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f1f6fc;border-bottom:1px solid #bdd5f1;line-height:1.55;text-align:left;', text: '奖项' },
                { id: 'th5b', tag: 'th', style: 'box-sizing:border-box;width:22%;padding:10px 7px;font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f1f6fc;border-bottom:1px solid #bdd5f1;line-height:1.55;text-align:left;', text: '队伍' },
                { id: 'th5c', tag: 'th', style: 'box-sizing:border-box;width:58%;padding:10px 7px;font-size:14px;font-weight:600;color:#0a6cd6;background-color:#f1f6fc;border-bottom:1px solid #bdd5f1;line-height:1.55;text-align:left;', text: '成绩' }
              ] } ] },
              { id: 'tbody5', tag: 'tbody', kids: [
                { id: 'tr5a', tag: 'tr', kids: [
                  { id: 'td5a1', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '一等奖' },
                  { id: 'td5a2', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '示例队伍 A' },
                  { id: 'td5a3', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '完成全部元素，用时 25.30 秒' }
                ] },
                { id: 'tr5b', tag: 'tr', kids: [
                  { id: 'td5b1', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '二等奖' },
                  { id: 'td5b2', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '示例队伍 B' },
                  { id: 'td5b3', tag: 'td', style: 'box-sizing:border-box;padding:10px 7px;font-size:14px;font-weight:400;color:#1d1d1f;background-color:#ffffff;border-bottom:1px solid #dfe4ec;line-height:1.55;text-align:left;', text: '完成全部元素，用时 28.16 秒' }
                ] }
              ] }
            ] }
          ] },
          { id: 'c6', tag: 'section', name: '06 合影与鸣谢', style: 'padding:6px 22px 22px;', kids: [
            chHead('06', '合影与鸣谢'),
            { id: 'p8', tag: 'p', style: T.p, text: '在此放一张通栏合影（宽度 100%），并在下方感谢指导老师、队友与工作人员。' },
            { id: 'p9', tag: 'p', style: 'margin:0 0 18px;padding:12px 14px;background-color:#eaf2ff;border-left:4px solid #185bd4;border-radius:4px;font-size:14px;line-height:1.8;color:#15467c;text-indent:0;', runs: [
              { text: '鸣谢：', style: 'font-weight:700;' }, { text: '感谢指导老师的悉心指导，感谢每一位队员的付出与坚持。' }
            ] }
          ] },
          { id: 'c7', tag: 'section', name: '07 结语', style: 'padding:0;', kids: [
            { id: 'endBox', tag: 'section', style: 'margin:26px 0 0;padding:40px 24px 38px;background:linear-gradient(160deg,#12305e 0%,#0d2246 100%);background-color:#0d2246;text-align:center;', kids: [
              { id: 'endH', tag: 'p', style: 'margin:0 0 12px;font-size:21px;font-weight:700;color:#ffffff;letter-spacing:2px;text-align:center;text-indent:0;', text: '方寸之间 · 皆是征途' },
              { id: 'endP1', tag: 'p', style: 'margin:0 0 6px;font-size:15px;line-height:1.9;color:#c9d8f0;text-align:center;text-indent:0;', text: '每一次调试与奔跑，都是向更快、更稳、更强迈出的一步。' },
              { id: 'endP2', tag: 'p', style: 'margin:0;font-size:15px;line-height:1.9;color:#c9d8f0;text-align:center;text-indent:0;', text: '下一场比赛，我们继续全力以赴。' },
              { id: 'endLine', tag: 'p', style: 'margin:20px auto 0;width:44px;height:3px;background-color:#8ee3d0;border-radius:2px;font-size:2px;line-height:3px;text-indent:0;text-align:center;', text: '' }
            ] }
          ] },
          { id: 'c8', tag: 'section', name: '08 关注我们', style: 'padding:24px 22px 20px;background-color:#ffffff;', kids: [
            { id: 'folBox', tag: 'section', style: 'display:flex;align-items:center;padding:14px;border:1px solid #dbe6f5;border-radius:10px;background-color:#f7faff;', kids: [
              { id: 'folQr', tag: 'section', style: 'flex:0 0 auto;width:96px;margin:0 14px 0 0;', kids: [ { id: 'folQrImg', pic: '@gen:qr', alt: '公众号二维码（点击替换）', style: 'margin:0;display:block;width:96px;', _img: true } ] },
              { id: 'folTxt', tag: 'section', style: 'flex:1 1 0%;min-width:0;', kids: [
                { id: 'folH', tag: 'p', style: 'margin:0 0 6px;font-size:16px;font-weight:700;color:#12325f;text-indent:0;', text: '关注 Genesis 起源智能车队' },
                { id: 'folP1', tag: 'p', style: 'margin:0 0 4px;font-size:13px;line-height:1.7;color:#5b6b82;text-indent:0;', text: '扫码关注公众号，了解车队备赛日常与赛事资讯。' },
                { id: 'folP2', tag: 'p', style: 'margin:0;font-size:12.5px;line-height:1.7;color:#8a97ab;text-indent:0;', text: '（请替换为车队真实二维码）' }
              ] }
            ] }
          ] },
          { id: 'c9', tag: 'section', name: '09 编辑与审核', style: 'padding:8px 22px 30px;background-color:#ffffff;', kids: [
            { id: 'creditLine', tag: 'hr', style: 'border:none;border-top:1px solid #e6eaf1;margin:0 0 14px;height:0;' },
            { id: 'creditP', tag: 'p', style: 'margin:0;font-size:12.5px;line-height:1.9;color:#8a97ab;text-indent:0;text-align:center;', runs: [
              { text: '编辑：' }, { text: '＿＿＿', style: 'font-weight:700;color:#5b6b82;' }, { text: '　审核：' }, { text: '＿＿＿', style: 'font-weight:700;color:#5b6b82;' }, { text: '　排版：起源图文编辑器' }
            ] }
          ] }
        ]
      }
    };
  }
  function builtinClassic() {
    return {
      id: 'genesis-clean', name: '简约通用模板', builtin: true, category: '内置模板',
      desc: '适合通知、活动预告、比赛结果的通用图文版式：标题 + 题图 + 分节小标题 + 正文 + 结尾。',
      doc: {
        title: '文章标题',
        bodyStyle: 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;',
        exportCss: 'body{margin:0;background:#edf0f4}\nmain{max-width:680px;margin:auto;background:#fff;box-shadow:0 0 34px #21354a12}\nmain{overflow-wrap:anywhere}',
        chapters: [
          { id: 'k0', tag: 'cover', name: '题图', kids: [
            { id: 'kc1', tag: 'section', style: 'padding:0;', kids: [ { id: 'kc1img', pic: '@gen:cover', alt: '题图', style: 'margin:0;display:block;width:100%;', _img: true } ] },
            { id: 'kc2', tag: 'section', style: 'padding:24px 24px 6px;', kids: [
              { id: 'kcTitle', tag: 'h1', style: 'margin:0 0 8px;font-size:23px;line-height:1.4;font-weight:700;color:#1d2a40;', text: '文章标题' },
              { id: 'kcMeta', tag: 'p', style: 'margin:0 0 6px;font-size:13px;line-height:1.7;color:#8a97ab;', text: '起源智能车队 · 图文编辑' }
            ] }
          ] },
          { id: 'k1', tag: 'section', name: '正文', style: 'padding:14px 24px 30px;', kids: [
            { id: 'kp1', tag: 'p', style: 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;', text: '在这里输入正文第一段。' },
            { id: 'kp2', tag: 'p', style: 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;', text: '在这里输入正文第二段。' }
          ] }
        ]
      }
    };
  }
  function builtinAll() { return [builtinGenesis(), builtinClassic()]; }

  // 内置模板中的图片节点修正：把带 pic 的节点标记为图片节点（图片节点在模型中仅用 pic/alt/style）
  function fixImageNodes(doc) {
    const walk = (n) => {
      if (n && n._img) {
        delete n._img; delete n.style2; delete n.missing; delete n.tag;
        if (!n.alt) n.alt = ''; if (!n.style) n.style = 'margin:0;display:block;';
        // 纯图片节点只保留图片字段
        Object.keys(n).forEach(k => { if (['id', 'pic', 'alt', 'style', 'orig', 'remoteSrc', 'missingName'].indexOf(k) < 0) delete n[k]; });
      }
      if (n && n.kids) n.kids.forEach(walk);
    };
    (doc.chapters || []).forEach(ch => { if (ch.tag === 'cover') (ch.kids || []).forEach(walk); else walk(ch); });
    return doc;
  }

  // ---------- 素材装配 ----------
  function imageKeysOf(tplDoc, assetMap) {
    const keys = [];
    const visit = (n) => {
      if (G.isImage(n) && n.pic && keys.indexOf(n.pic) < 0) keys.push(n.pic);
      (n.kids || []).forEach(visit);
    };
    (tplDoc.chapters || []).forEach(ch => visit(ch));
    return keys;
  }
  function dataUrlFor(tpl, key) {
    if (key === '@gen:cover') return genCoverDataUrl();
    if (key === '@gen:qr') return genQrDataUrl();
    if (tpl.assets && tpl.assets[key]) return tpl.assets[key];
    return null;
  }

  function materialize(tpl, doc, oldToNew, keyToAssetId) {
    // 复制模板文档并重分配节点 id；图片映射为当前文档资产
    const src = G.copy(tpl.doc || {});
    fixImageNodes(src);
    const keys = imageKeysOf(src);
    keys.forEach(key => {
      if (keyToAssetId[key]) return;
      const du = dataUrlFor(tpl, key);
      if (!du) return;
      const meta = G.Bridge.jcall('addAssetFromDataUrl', [doc.id, du, (key === '@gen:cover' ? '题图占位' : key === '@gen:qr' ? '二维码占位' : '模板图片')]);
      if (meta && meta.id) { keyToAssetId[key] = meta.id; if (G.Images && G.Images.addAsset) G.Images.addAsset(doc, meta); }
    });
    const reid = (n) => {
      n.id = G.Model.newNodeId(doc, 'n');
      if (n.orig === undefined && typeof n.style === 'string') n.orig = n.style;
      if (G.isImage(n)) {
        if (n.pic && keyToAssetId[n.pic]) n.pic = keyToAssetId[n.pic];
        else if (n.pic && !doc.assets[n.pic]) { n.missingName = n.alt || '模板图片'; delete n.pic; n.missing = true; }
        n.orig = undefined;
      }
      if (n.kids) n.kids.forEach(reid);
    };
    (src.chapters || []).forEach(ch => {
      ch.id = G.Model.newNodeId(doc, 'ch');
      if (ch.kids) ch.kids.forEach(reid);
    });
    return src;
  }

  function applyTemplate(tpl, mode) {
    // 源代码有未应用修改时先三选一，选择应用/放弃后自动继续应用模板（含「新建文章」模式）
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(() => applyTemplate(tpl, mode))) return;
    const cur = active();
    if (!tpl || !tpl.doc) { U.toast('模板内容为空', true); return; }
    const keyToAssetId = {};
    if (mode === 'new') {
      const doc = G.App.newBlankDoc();
      doc.title = (tpl.doc.title || '未命名文章').slice(0, 120);
      doc.exportCss = tpl.doc.exportCss || '';
      if (tpl.doc.bodyStyle) doc.bodyStyle = tpl.doc.bodyStyle; else delete doc.bodyStyle;
      const src = materialize(tpl, doc, null, keyToAssetId);
      doc.chapters = src.chapters || [];
      doc.selected = null; doc.multi = [];
      G.Render.renderAll(doc);
      G.App.setPaperWidth(doc.state.paperWidth || 390);
      G.Model.changed(doc, 'structure');
      G.Chrome.updateTitle();
      G.App.hideWelcome();
      U.toast('已根据「' + tpl.name + '」新建文章，点击文字即可修改');
    } else {
      if (!cur) { U.toast('请先打开一篇文章，或选择「新建文章」', true); return; }
      if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(() => applyTemplate(tpl, mode))) return;
      G.Model.remember(cur);
      const src = materialize(tpl, cur, null, keyToAssetId);
      const chapters = (src.chapters || []).map(ch => {
        // 追加的章节确保是 section 且含唯一 name
        if (!ch.name) ch.name = '模板章节';
        return ch;
      });
      // 去掉封面章节的 cover 标记，改成普通结尾块插到末尾
      chapters.forEach(ch => { if (ch.tag === 'cover') { delete ch.name; } });
      cur.chapters = cur.chapters.concat(chapters);
      G.Render.renderAll(cur);
      G.Model.changed(cur, 'structure');
      U.toast('已将模板内容追加到文章末尾（Ctrl+Z 可撤销）');
      const last = cur.chapters[cur.chapters.length - chapters.length];
      if (last) G.App.jumpToChapter(cur.chapters.indexOf(last));
    }
    if (G.App.docs.length) G.App.hideWelcome();
  }

  // ---------- 预览 ----------
  function previewHtml(tpl) {
    const src = fixImageNodes(G.copy(tpl.doc || {}));
    const keys = imageKeysOf(src);
    const fakeAssets = {}, dataMap = {};
    keys.forEach(k => {
      const du = dataUrlFor(tpl, k);
      if (du) { fakeAssets[k] = { id: k }; dataMap[k] = du; }
      else {
        // 无数据：标记为缺失占位
        const mark = (n) => { if (G.isImage(n) && n.pic === k) { n.missing = true; n.missingName = n.alt || '图片'; delete n.pic; } (n.kids || []).forEach(mark); };
        (src.chapters || []).forEach(ch => mark(ch));
      }
    });
    const fake = { docId: '__tplprev', assets: fakeAssets, chapters: src.chapters || [] };
    let html = G.Render.writeArticle(fake);
    Object.keys(dataMap).forEach(k => {
      const url = 'genesis://asset/__tplprev/' + encodeURIComponent(k);
      html = html.split(url).join(dataMap[k]);
    });
    return html;
  }

  function stats(tpl) {
    const d = tpl.doc || {};
    let chars = 0, imgs = 0;
    (d.chapters || []).forEach(ch => G.Model.walk(ch, n => {
      if (G.isImage(n)) imgs++;
      else if (G.isText(n)) chars += G.Runs.plain(G.Runs.runsOf(n)).length;
    }));
    return { chapters: (d.chapters || []).length, chars, images: imgs };
  }

  // ---------- 对话框 ----------
  function open() {
    const doc = active();
    let selId = null;
    const api = U.modal({ title: '模板', xwide: true, className: 'tpl-modal', html: '<div class="loading">正在读取模板…</div>', footer: false });
    function load(selectId) {
      const custom = G.Bridge.templateList() || [];
      const builtins = builtinAll().map(t => { const s = stats(t); return { id: t.id, name: t.name, desc: t.desc, builtin: true, category: '内置模板', chapters: s.chapters, chars: s.chars, images: s.images }; });
      list = builtins.concat(custom);
      if (selectId) selId = selectId;
      if (!selId || !list.some(t => t.id === selId)) selId = list[0] && list[0].id;
      render();
    }
    function getFull(id) {
      const b = builtinAll().find(t => t.id === id);
      if (b) return b;
      return G.Bridge.templateGet(id);
    }
    function render() {
      const groups = {};
      list.forEach(t => { (groups[t.category || '我的模板'] = groups[t.category || '我的模板'] || []).push(t); });
      let left = '';
      Object.keys(groups).forEach(cat => {
        left += '<h4 class="tpl-cat">' + esc(cat) + ' <small>' + groups[cat].length + '</small></h4>';
        groups[cat].forEach(t => {
          left += '<button class="tpl-item' + (t.id === selId ? ' active' : '') + '" data-tpl="' + esc(t.id) + '">' +
            '<span class="tpl-ico">' + G.icon('template', 18) + '</span>' +
            '<span class="tpl-info"><b>' + esc(t.name) + (t.builtin ? '<em>内置</em>' : '') + '</b><small>' + esc(t.desc || '') + '</small>' +
            '<span class="tpl-meta">' + (t.chapters || 0) + ' 节 · ' + (t.chars || 0) + ' 字 · ' + (t.images || 0) + ' 张图片</span></span></button>';
        });
      });
      const cur = list.find(t => t.id === selId);
      api.body.innerHTML = '<div class="tpl-wrap">' +
        '<div class="tpl-left">' +
        '<div class="tpl-actions"><button class="btn primary sm" id="tplSaveCur">' + G.icon('plus', 14) + ' 将当前文章存为模板</button><button class="btn outline sm" id="tplImport">' + G.icon('upload', 14) + ' 导入模板文件</button></div>' +
        '<div class="tpl-list">' + left + '</div></div>' +
        '<div class="tpl-right">' +
        (cur ? '<div class="tpl-detail-head"><div><h3>' + esc(cur.name) + '</h3><p>' + esc(cur.desc || '') + '</p></div>' +
          '<div class="tpl-detail-acts">' +
          '<button class="btn primary" id="tplUse">' + G.icon('docPlus', 15) + ' 使用模板新建文章</button>' +
          '<button class="btn outline" id="tplAppend"' + (active() ? '' : ' disabled title="请先打开一篇文章"') + '>' + G.icon('plus', 15) + ' 追加到当前文章</button>' +
          '<button class="btn outline sm" id="tplExport">' + G.icon('download', 13) + ' 导出</button>' +
          (!cur.builtin ? '<button class="btn outline sm" id="tplDup">' + G.icon('duplicate', 13) + ' 复制</button><button class="btn outline sm danger-txt" id="tplDel">' + G.icon('trash', 13) + ' 删除</button>' : '') +
          '</div></div>' +
          '<div class="tpl-preview-wrap"><div class="tpl-preview-paper"><main class="gen-article" id="tplPrevMain"></main></div></div>' : '<div class="empty-tip"><p>没有模板</p></div>') +
        '</div></div><button class="icon-btn modal-x tpl-close" title="关闭">' + G.icon('x', 16) + '</button>';
      api.body.querySelector('.tpl-close').addEventListener('click', () => api.close());
      api.body.querySelectorAll('[data-tpl]').forEach(b => b.addEventListener('click', () => { selId = b.dataset.tpl; render(); }));
      const full = cur ? getFull(cur.id) : null;
      if (full && full.doc) {
        const prev = api.body.querySelector('#tplPrevMain');
        try {
          prev.innerHTML = '<style>' + (full.doc.exportCss || '').replace(/body\s*\{[^}]*\}/g, '').replace(/\bmain\b/g, '.gen-article') + '</style>' + previewHtml(full);
        } catch (e) { prev.innerHTML = '<p class="empty-tip">预览生成失败</p>'; }
      }
      const on = (id, ev, fn) => { const e = api.body.querySelector('#' + id); if (e) e.addEventListener(ev, fn); };
      on('tplUse', 'click', () => { if (!full) return; api.close(); applyTemplate(full, 'new'); });
      on('tplAppend', 'click', () => { if (!full) return; api.close(); applyTemplate(full, 'append'); });
      on('tplSaveCur', 'click', saveCurrentAsTemplate);
      on('tplImport', 'click', () => {
        const res = G.Bridge.templateImport();
        if (res && res.ok) { U.toast('已导入模板：' + (res.name || '')); load(res.id); }
        else if (res && !res.canceled) U.toast('导入失败：' + (res.error || '文件无效'), true, 4200);
      });
      on('tplExport', 'click', () => {
        if (!full) return;
        if (cur.builtin) {
          // 内置模板：导出完整 .gtpl 文件
          const json = JSON.stringify({ format: 'genesis-template', version: 1, name: full.name, desc: full.desc, doc: full.doc }, null, 1);
          const r = G.Bridge.exportTextFile(safeFile(full.name) + '.gtpl', json, 'gtpl');
          if (r && r.ok) U.toast('已导出模板：' + r.path, false, 3600);
          else if (r && !r.canceled) U.toast('导出失败：' + (r.error || ''), true);
        } else {
          const r = G.Bridge.templateExport(cur.id);
          if (r && r.ok) U.toast('已导出模板：' + r.path, false, 3600);
          else if (r && !r.canceled) U.toast('导出失败：' + (r.error || ''), true);
        }
      });
      on('tplDup', 'click', () => { const r = G.Bridge.templateDuplicate(cur.id); if (r && r.id) { U.toast('已复制模板'); load(r.id); } });
      on('tplDel', 'click', async () => {
        const ok = await U.confirm('删除模板', '<p>确定删除模板「' + esc(cur.name) + '」吗？</p>', '删除', true);
        if (!ok) return;
        const r = G.Bridge.templateDelete(cur.id);
        if (r !== false) { U.toast('已删除模板'); load(null); }
      });
    }
    async function saveCurrentAsTemplate() {
      const d = active();
      if (!d) { U.toast('请先打开一篇文章', true); return; }
      const name = await U.prompt('将当前文章存为模板', '模板名称', G.App.shortTitleOf(d).slice(0, 20) + ' 模板', { maxlength: 30 });
      if (!name || !name.trim()) return;
      const desc = await U.prompt('将当前文章存为模板', '模板说明（可选）', '', { maxlength: 80 });
      if (desc == null) return;
      const res = G.Bridge.templateSave(JSON.stringify({ docId: d.id, name: name.trim(), desc: desc.trim(), doc: { title: d.title || '', exportCss: d.exportCss || '', bodyStyle: d.bodyStyle, chapters: d.chapters } }));
      if (res && res.ok) { U.toast('已保存模板' + (res.warning ? '（' + res.warning + '）' : ''), !!res.warning, 3600); load(res.id); }
      else U.toast('保存模板失败：' + ((res && res.error) || ''), true);
    }
    load(null);
  }
  function safeFile(s) { return String(s || '模板').replace(/[\\/:*?"<>|]/g, '_').slice(0, 50); }

  G.Templates = { open, applyTemplate, builtinAll, genCoverDataUrl, genQrDataUrl, genTextCoverDataUrl };
})(window.G = window.G || {});
