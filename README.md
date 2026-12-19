# 起源图文编辑器（Genesis Editor）v1.0.2

面向微信公众号图文的 Windows 桌面可视化排版工具：**Java 21 + JavaFX WebView + 本地 HTML/CSS/JS 编辑内核**，全部在本机运行，不联网、不上传、不依赖浏览器或外部服务。

> 开发方：华东交通大学 Genesis 起源智能车队 · 二轮选拔任务交付件

---

## 一、直接使用（无需安装 Java）

**从 GitHub Releases 下载（推荐）**：打开 [Releases · v1.0.2](https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.2)（历史版本：[v1.0.1](https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.1)、[v1.0.0](https://github.com/lsjkkll/qiyuan-editor/releases/tag/v1.0.0)）

| 交付物 | 下载链接 | 说明 |
| --- | --- | --- |
| **Windows 安装包** | [GenesisEditor-Setup-1.0.2.exe](https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.0.2/GenesisEditor-Setup-1.0.2.exe)（约 90 MB） | 向导式安装：可选安装目录、创建开始菜单与桌面快捷方式、关联 `.geditor` 工程文件 |
| **便携版（免安装）** | [GenesisEditor-Portable-1.0.2-win-x64.zip](https://github.com/lsjkkll/qiyuan-editor/releases/download/v1.0.2/GenesisEditor-Portable-1.0.2-win-x64.zip)（约 88 MB） | 解压后运行 `GenesisEditor-Portable\GenesisEditor.exe`；已内置精简 Java 运行时，可整体拷贝到 U 盘或其它电脑 |

> **从旧版本升级（v1.0.0 / v1.0.1 → v1.0.2）**：直接下载安装 v1.0.2 即可（安装包支持覆盖升级；便携版解压覆盖旧目录）。工程文件、设置、素材库、模板与历史版本都会保留。v1.0.0 本身没有更新检查模块，需要手动下载一次；v1.0.1 及以后版本的用户会收到应用内的新版本提示。
>
> 本地执行 `scripts\package.ps1` 会在项目目录生成同样的文件（`GenesisEditor-Portable\GenesisEditor.exe`、`dist\GenesisEditor-Portable-1.0.2-win-x64.zip`、`GenesisEditor-Setup-1.0.2.exe`）；这些较大的二进制产物不纳入 Git 仓库，正式下载请使用上面的 Releases 链接。

SHA-256 校验值（与 Releases 页面一致）：
- `GenesisEditor-Setup-1.0.2.exe`：`a50e6d9880ed98f2baeac49665b713be54fc2959730aa9ad60e1a9909a6a3aee`
- `GenesisEditor-Portable-1.0.2-win-x64.zip`：`afc3634d47cf8ce9fd4dd1f94096f5fc00420ff33c8e37f1a9a833408669060a`

系统要求：Windows 10 / 11 x64。首次启动会在 `%APPDATA%\GenesisEditor` 建立数据目录（设置、草稿、历史版本、素材库、模板、日志）。

**快速上手**：启动 → 首页点击「打开 HTML / 工程文件」（或 `Ctrl+O`，也可把文件直接拖/传给 `GenesisEditor.exe`）→ 选择 `方寸之间_流程合段_起源图文编辑器.html` → 阅读导入报告后点「开始编辑」→ 点击正文直接修改 → `Ctrl+S` 保存为 `.geditor` 工程 → 顶部「复制到公众号」或「导出」得到发布文件。

详细操作见 [docs/用户使用说明.md](docs/用户使用说明.md)。

---

## 二、功能总览

### 第一阶段（P0）——已全部完成并实测
- **Java 桌面程序**：JavaFX 窗口 + WebView 承载统一风格的界面与编辑内核；单实例进程，构建产物为独立 EXE。
- **多来源导入**（只读原始文件，绝不修改）：
  - 旧版起源图文编辑器单文件 HTML（`<script id="seed" type="application/json">` 安全解析，**不加载旧界面脚本**）；
  - 普通 HTML / Base64 内嵌图片 HTML / HTML + 图片文件夹（相对路径、`file://`、`../`）；
  - 微信公众号排版 HTML（远程 `img` 识别为待下载占位）；
  - AI 生成 HTML（含 `<section>`/内联样式/表格等）；
  - HTML + 素材 ZIP 安全导入（路径穿越校验、条目/体积上限，不落盘解压）；
  - 粘贴 HTML 源代码导入；`.geditor` 工程文件。
- **所见即所得编辑**：点击段落/标题/表格单元格直接输入，保留原始结构、类名、内联样式与文章 CSS；`Enter` 分段、`Shift+Enter` 段内换行、段首 `Backspace` 合并；中文输入法（composition）已做专门处理。
- **图片**：插入（可多选）、替换、删除、拖动/命令换位；尺寸/圆角/对齐/边框/说明；缺失图片占位框 + 点击重新关联本地图片。
- **手机宽度预览与视图**：320 / 375 / 390（默认）/ 414 / 430 / 680 及自定义（280–1200）；编辑、纯阅读、**编辑+手机预览双栏（同步滚动）**、全屏预览；切换时保持滚动位置与选中文档结构。
- **工程保存**：`.geditor`（ZIP）包含 `manifest.json`、`document.json`（唯一权威源）、`article.html`、`assets/`、`styles/article.css`、`preview/thumbnail.png`；版本号 + 原子写入（临时文件 + 替换），失败保留旧文件；支持另存为与最近打开。
- **撤销/重做**：每文档独立，≥100 步（含文字、局部样式、表格、图片、章节、批量修复、AI 采纳等），连续输入 1.1 秒内合并为一步。
- **导出**：单文件 HTML（Base64 内嵌、无脚本）、HTML + 素材文件夹、微信公众号粘贴版（正文 + 按序编号图片文件夹 + 清单 + zip）、可编辑工程文件、高清长图 PNG / JPG、PDF（A4 分页）。
- **复制到公众号**：把带内联样式的富文本（`CF_HTML`）与纯文本写入 Windows 剪贴板，在公众号编辑器正文区 `Ctrl+V` 即可；如平台过滤图片，使用「公众号粘贴版」按编号手动补图。
- **Windows 便携 EXE 与安装包**：`GenesisEditor-Portable\GenesisEditor.exe`、`GenesisEditor-Setup-1.0.2.exe`。

### 第二阶段（P1）——已全部完成并实测
- **局部内联文字样式**：拖选段落中任意文字，仅对选中范围加粗/斜体/下划线/删除线/颜色/高亮/字号/字体/字间距/超链接；数据模型为规范化 runs 模型，序列化后仍为内联 `<span style>`/`<a>`。
- **表格**：创建、增删行列、合并/拆分单元格、表头切换、列宽、字体/对齐/字色/行底色/边框色/表头底色、**从 Excel/WPS 复制后 `Ctrl+V` 直接粘贴为多行多列**、CSV / TSV / **XLSX** 文件导入、**整行数值排序**（升序/降序，队名与成绩保持对应，缺失/非数值稳定排序）。
- **图片组合排版**：通栏、两图并排、三图并排、四宫格、九宫格、左图右文、左文右图；可调间距 / 对齐 / 比例 / 换一种排版；从左侧图片栏 `Ctrl` 多选后一键组合。
- **多文档标签**：可同时打开 5+ 篇文章，独立撤销栈与视图状态，未保存标记。
- **自动保存 + 崩溃恢复 + 历史版本**：停止输入约 1 秒自动写入草稿（含图片资源），异常退出后重启自动恢复（含未保存为工程的新文章）；历史版本支持手动保存、自动快照（导入/保存/关闭/恢复前）、对比当前（段落级 + 字符级差异）、恢复（恢复前再自动快照）、标记重要、备注、删除。
- **发布前检查**：缺失图片、图片过大、清晰度不足、重复图片、空段落、多余换行/空白、标点问题、字号异常、公众号不兼容样式、溢出风险、外部依赖、不兼容交互元素、残留编辑提示、网页标题等 14 类规则；逐项「定位」、单项「修复」与**一键自动修复（可撤销）**。
- **素材库**：收藏图片 / HTML 片段 / 内容模块，分类展示，任意文章一键插入；持久化在数据目录。
- **Windows 安装包**：Setup EXE（WiX），支持安装目录选择、开始菜单与桌面快捷方式、`.geditor` 文件关联、升级 UUID。

### 第三阶段（P2）——已全部完成并实测
- **模板**：内置「起源 · 标准推文模板」（4:5 题图、淡蓝网格、蓝色章节编号、16px/1.8 首行缩进正文、双列赛道元素介绍、比赛成绩表、通栏合影、深色结尾、关注模块、编辑审核署名）与「简约通用模板」；可将当前文章存为自定义模板（自动内嵌图片，超限时提示）、复制、删除、**导出/导入 `.gtpl`**、新建或追加到当前文章；模板管理器带实时预览。
- **HTML 源代码模式**：源码 / 分栏 / 预览三视图，行号 + 语法高亮 + 格式化 + 基础错误提示 + 实时预览；应用时按白名单重建模型，**不完整标签自动补全、不丢内容**；解析不出内容时拒绝应用以保护原文章；可撤销。
- **AI 润色辅助**：提取 Markdown（含 `【章节：…】` 与 `[图片：…]` 位置标记）/ 纯文本 / 生成提示词；导入 AI 修改稿（粘贴或读取文件）；段落对齐 + 字符级差异；逐段「采纳 / 拒绝」、全部采纳/拒绝；仅点击「应用所选修改」才改动正文（可撤销）；**全程离线，不上传任何内容**。
- **非破坏性图片处理**：裁剪（四边比例）与旋转 90°，生成派生资源并保留原图，可一键恢复；压缩（JPEG 质量）生成更小派生副本并保留原图。
- **版本对比 / 历史版本**：见 P1。
- **长图与 PDF 导出**：PNG / JPG 整篇长图（宽度 750/1080/390，清晰度 1×/2×/3×，可选 JPG 质量），PDF A4 分页（含清晰度选项）。
- **界面与体验**：全部中文界面；统一矢量图标（无 Emoji 图标）与统一的自定义下拉框/数字输入/取色器外观；品牌蓝 `#185BD4` 等原型配色；侧栏可折叠；所有对话框可键盘 `Esc` 关闭；完整快捷键；状态栏显示草稿自动保存时间。
- **检查更新（v1.0.1 起）**：启动约 3.5 秒后自动向 GitHub Releases 查询最新版本（只访问 `api.github.com` 获取版本信息，不上传任何本地数据；可在设置中关闭；被限流时自动回退到 `releases/latest` 重定向解析）；发现新版本时弹窗显示版本对比与更新说明，提供「下载更新」（在浏览器中打开安装包下载链接）、「打开 Release 页面」「稍后提醒」「忽略此版本」；也可在「设置 → 检查更新…」手动检查。

### v1.0.2 —— 独立代码审查修复（数据可靠性与导出完整性）
- **保存 / 草稿单一写队列**：手动保存与自动草稿串行执行，请求带唯一 ID 并校验回执；保存期间继续输入不会丢失或误标为已保存；历史版本按实际写入的内容快照生成。
- **退出三选项**：「保存工程并退出 / 保留草稿并退出（先把最新内容含图片写入草稿，下次启动恢复）/ 放弃修改并退出（二次确认）」。
- **工程副本独立身份**：复制 `.geditor` 文件后原稿与副本的草稿、历史版本、图片资源互不串用（跨重启有效）；另存为到新文件分叉独立标识；禁止覆盖另一标签正在编辑的工程文件。
- **图片回调票据**：插图 / 替换 / 重关联 / 网络图下载均带任务票据，结果只应用到发起请求的文档与目标位置，重复、错配、过期回执无效；网络图片批处理整批只重绘一次、一步撤销。
- **源代码模式**：单一状态来源；离开前弹「继续编辑 / 放弃修改 / 应用修改」并自动续接原操作；源码框内 `Ctrl+S` 只处理一次（先应用再保存）。
- **长图 / PDF 完整性**：超长文章自动拆分为多卷连续长图（不再静默截断），PDF 合并全部分页；图片加载失败或超时直接报错中止，不生成缺图文件。
- **其他**：公众号粘贴包不覆盖旧 zip / 文件夹（自动 `_2`、`_3`）；设置原子写入且重启后可靠生效；草稿保存失败可在状态栏点击重试；大导出改为后台执行不阻塞界面；新增「文件 → 导出分享副本（仅含正文使用的图片）…」工程瘦身；BMP 自动转 PNG；导入资源数量 / 大小上限校验；关于页显示构建时间与提交号。

---

## 三、目录结构

```
GenesisEditor/
├─ GenesisEditor-Portable/          # 便携版（含运行时，双击 GenesisEditor.exe 运行）
├─ GenesisEditor-Setup-1.0.2.exe    # Windows 安装包
├─ dist/                            # 便携版 zip 压缩包
├─ scripts/
│   ├─ build.ps1                    # 编译 + 单元测试 + 打包 jar 与依赖库
│   ├─ run.ps1                      # 开发模式运行（使用 target/classes）
│   ├─ package.ps1                  # 生成便携版文件夹 / zip / 安装包（WiX）
│   └─ verify_export.py             # 用独立 Chrome/Edge（Playwright）离线验证导出的 HTML
├─ src/main/java/cn/genesis/editor/ # Java 宿主机
│   ├─ Launcher.java / GenesisApp.java
│   ├─ bridge/EditorBridge.java     # JS → Java 受限桥接
│   ├─ importer/                    # HTML/旧版 seed/ZIP 导入器（Jsoup）
│   ├─ exporter/HtmlAssembler.java  # 静态 HTML 拼装（内联/相对路径/粘贴版占位）
│   ├─ storage/ProjectIO.java       # .geditor 读写（原子写入）
│   ├─ service/                     # 会话/导入导出/历史/素材库/模板/剪贴板/表格文件/自检
│   ├─ model/                       # 文档模型（ArticleDocument/DocNode/TextRun/Asset…）
│   └─ util/                        # JSON、图片、CSS 清洗、原子 IO、日志
├─ src/main/resources/editor/       # 界面与编辑内核（index.html / css / js）
│   ├─ index.html  preview.html  export.html
│   ├─ css/ ui.css preview.css export.css
│   └─ js/  icons util bridge runs model render edit cmd images tables chapters
│           layouts inspector panels findreplace exportui check diff versions
│           templates source ai app  (+ preview.js / export.js)
├─ src/test/java/.../ImportServiceTest.java   # 9 个单元测试（真实样本导入/工程读写）
├─ src/test/java/.../UpdateServiceTest.java    # 3 个单元测试（版本比较 / Release 解析 / 限流回退）
├─ src/test/java/.../SettingsAndLimitsTest.java # 2 个单元测试（设置写入失败回滚 / 工程资源上限）
├─ packaging/                       # 图标（ico/png）、文件关联描述
├─ .toolchain/                      # 本地 Maven / WiX 工具（可删除；仅重新构建时使用）
├─ docs/                            # 用户手册、开发文档、测试报告、已知限制、第三方许可、测试证据
├─ pom.xml  README.md  CHANGELOG.md
```

参考原型与样本文件（`../方寸之间*.html`、`../article-wechat-mmbiz.html` 等）保持原样，未被修改。

---

## 四、构建与测试

环境：JDK 21（脚本自动定位 `JAVA_HOME` 或 `C:\Program Files\Microsoft\jdk-21.0.3.9-hotspot` 等常见目录）、Maven 3.9（优先使用 `.toolchain\apache-maven-3.9.16`）。

```powershell
# 1) 编译 + 单元测试 + 可执行 jar（target\GenesisEditor-1.0.2.jar + target\lib）
powershell -ExecutionPolicy Bypass -File scripts\build.ps1

# 2) 开发模式运行
powershell -ExecutionPolicy Bypass -File scripts\run.ps1
powershell -ExecutionPolicy Bypass -File scripts\run.ps1 "..\方寸之间_流程合段_起源图文编辑器.html"

# 3) 打包：便携版目录 + zip + 安装包
powershell -ExecutionPolicy Bypass -File scripts\package.ps1

# 4) 自动化验收（在真实窗口内驱动编辑器，逐项断言并截图）
GenesisEditor-Portable\GenesisEditor.exe --selftest D:\out\p0      # 环境变量 GENESIS_SELFTEST_STAGE=p0|p1|p2|kbd|ui|robot|perf|reliability|update|...
```

验收脚本（`AcceptanceRunner`）的详细阶段、真实测试数据与结果见 [docs/测试报告.md](docs/测试报告.md)；截图与 JSON 报告位于 `docs/evidence/`。

---

## 五、安全与隐私

- 完全本地运行：**无遥测、无上传**。仅有的联网场景：① 用户对网络图片明确点击「下载并本地化」时通过 `HttpURLConnection` 下载该图片（仅 http/https、限制重定向/超时/32MB）；② 启动时（或手动「检查更新」）向 GitHub 公共接口 `api.github.com` 查询最新版本号与更新说明，不发送任何本地数据，可在「设置」中关闭自动检查。
- 导入的 HTML 视为不可信数据：Jsoup 解析 + 标签/属性/样式白名单；脚本、事件属性、`javascript:` 链接、iframe/form 等一律丢弃并计入导入报告；页面 CSP `default-src 'none'`，仅允许 `genesis:` 脚本与本地/内嵌图片，`connect-src 'none'`。
- 编辑区渲染只通过 DOM API + `textContent` 构建，文章内容不会以内联 HTML 注入执行；不透明源（`genesis://`）+ 跨文档 `postMessage` 隔离双栏预览。
- Java 侧只暴露有限桥接方法（文件选择、导入导出、资源读写等），页面无法直接访问任意文件系统路径或启动外部程序；ZIP 路径规范化防目录穿越；原始文件只读；保存/自动保存均为原子替换。

---

## 六、已知限制摘要

详见 [docs/已知限制.md](docs/已知限制.md)。要点：
- 仅提供 Windows x64 版本；未在 macOS / Linux 上打包与测试。
- 微信公众号后台的最终渲染受平台自身过滤规则影响，本项目无法直接调用公众号接口验证；已按公开规则实现并给出「粘贴版」兜底流程。
- PDF 为图像分页（不可选中文字）；SVG、视频、动画等公众号不支持的交互内容在导入时按不支持处理。
- 超大工程（3 万字 / 100 张 2.7MB 图片）可正常打开、编辑、保存与导出，但 WebView 图片解码会占用约 1.5–1.9 GB 内存。
- 真实中文输入法组词（IME composition）无法由自动化脚本模拟，仅验证了 composition 事件处理逻辑与系统级数字/回车/Ctrl 组合键；建议首次使用时手动输入一段中文确认输入法体验。

---

## 七、第三方组件

JavaFX 21、Jackson、Jsoup、Apache PDFBox、webp-imageio、JUnit 5（测试）、WiX（仅打包）。许可说明见 [docs/第三方组件与许可.md](docs/第三方组件与许可.md)。
