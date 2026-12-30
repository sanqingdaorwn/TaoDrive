# 桃夭云盘 TaoDrive 0.9 技术设计与工程交接说明（TSD）

**交接对象**　下一位开发者或 AI。本文放在工程根目录，路径均相对此目录。记录的是 0.9 代码与交付结构，未做真机、真实 NAS 或数据恢复验收。文档编写时目录有 105 个文件，本文另计。

## 1. 接手先看这里

| 你要做什么 | 从哪里开始 |
| --- | --- |
| 安装安卓客户端 | [TaoDrive-0.9.apk](./TaoDrive-0.9.apk)，包名 `cn.taodrive`，versionCode 9，Android 8 起 |
| 安装 Windows x64 服务端 | [TaoDrive-Windows-0.9.zip](./TaoDrive-Windows-0.9.zip)，解压后运行 `TaoDesk.exe`，它会启动同目录的 `TaoDrive.exe` |
| 继续开发 | 直接编辑本目录的 `android/`、`desktop/` 和 `server/`。另附 [TaoDrive-source-0.9.zip](./TaoDrive-source-0.9.zip) 为打包时的源码快照，不会跟随编辑自动更新。完整交接请保留整个文件夹，包括本文、工具和说明 |
| 升级现用电脑 | 先读 [升级前先读](./release/升级前先读.txt) 和 [存储与备份](./release/存储与备份.txt)。已有约 用户资料，部分手机原件已删除。禁止用现有归档做试验 |
| 查功能或定位问题 | 第 2 节按流程查两端代码。第 3 至 7 节按文件查职责。第 8 节说明编译和发布，第 9 节说明数据保护 |

**三个程序、两个安装包。** 手机用 Java 编写。Windows 包内的 C# 管理端负责窗口、配置和进程管理，Go 服务端负责网络、文件与备份。Windows 上还有一套旧的独立备份工具，正常使用 0.9 无需启动它。软件采用手机直接连接 NAS 的方案，无中继或集中账户服务器。

## 2. 功能、调用路径和边界

以下接口名用于搜索源码。以 `android/Link.java` 和 `server/main.go` 的实际请求、路由、鉴权为准。修改字段时同时考虑手机本地缓存和旧归档兼容。

| 用户操作 | 安卓侧 | Windows 侧与数据流 |
| --- | --- | --- |
| 扫码配对、局域网或 IPv6 连接 | Scan → Main → Link，Spaces 管理多个空间和自备 DDNS | main.go、control.go 处理 `/pair`、`/addresses`。默认 TCP 24483，经 HTTPS 直连，校验已配对的服务端身份。域名的 AAAA 记录需自行维护 |
| 扫描相册、选择备份、上传与续传 | Library、Groups、Catalog → Transfers 或 SyncJob → Link。ArchiveIndex 记录 NAS 已确认的版本 | `/upload`、`/verify`、`/sources` 关联 main.go、stream.go、catalog.go。重复内容可复用原件，补充来源目录。手机上传和 NAS 到第二盘备份是两项独立任务 |
| 浏览归档、排序、离线查看 | Main、Offline、AlbumTools、CloudThumbs | `/manifest`、`/list`、`/thumb` 对应 pages.go、index_windows.go、thumbnail.go。分页更新索引，离线只能看已缓存的列表与部分封面。全库排序仍占手机内存 |
| 预览、放大、视频切换和清晰度 | PhotoView、ZoomPhoto、Player、RemoteMedia、VideoCovers | `/file` 读取原件，`/stream` 对应 extras.go 的转码。原画或 1080p、720p、480p 可选，首次转码需等 FFmpeg 生成文件，消耗 CPU 和临时磁盘空间 |
| 智能相册、重命名、创建目录、移动和复制 | Extras、AlbumTools、Catalog | `/organize`、`/sources` 修改分类元数据。按时间、地点、相机、截图等归类。人像扫描判断是否含人脸，姓名手动标记，相似图片按缩略图估计。新目录随选中文件建立 |
| NAS 删除和恢复 | Main 的多选与回收站操作 | `/trash`、`/restore` 对应 trash.go。NAS 回收站保留 30 天。同一内容在多个虚拟目录共享一个归档对象，删除会影响这些目录 |
| 检查副本、释放手机空间 | Safety → Link → Android 系统回收站 | `/safety` 对应 internal/storage/safety.go。必须区分近期核验记录与本次实际核验，详见第 9 节 |
| 备份硬盘、定时备份、历史恢复 | Storage | `/storage` 进入 internal/storage/。NAS 本机执行复制和恢复。独立备份盘与存放原件的扩展盘用途不同 |
| 应用锁、保险箱、外观 | Privacy、SafeBox、DriveUi | 应用锁依赖系统凭据或支持的生物识别。保险箱在手机加密后上传独立副本，单个文件上限 32 MiB，原明文保留，文件名可能可见，密码丢失无法找回 |
| 设备管理、性能和扩容 | Spaces、Storage | TaoDesk.cs、Advanced.cs 与 Go 控制逻辑协作。同一空间的已配对设备共享管理权限。独立空间各用一套目录、身份、端口和进程，无 Windows 账户级隔离 |
| 软件更新 | Spaces 请求 `/updates` | extras.go、Upgrade.cs 从管理员维护的本机 Updates 目录发现新包，Windows 更新可保留旧 EXE。没有公共更新源。仅放入可信安装文件 |

## 3. 安卓客户端逐文件索引

以下路径均位于 `android/`。界面主要通过 Java 动态创建，主工程由 PowerShell 构建。

| 文件 | 职责 |
| --- | --- |
| AndroidManifest.xml | 包名、版本、系统权限、应用入口、页面、后台服务和定时任务声明 |
| Main.java | 启动入口与页面协调，首页、相册、归档、传输、我的、列表选择、排序、上传和回收站交互 |
| DriveUi.java | 共用控件、主题色、深浅模式、尺寸、圆角和布局方法 |
| res/drawable/icon.xml | 应用矢量图标资源 |
| Scan.java | 打开相机并识别 NAS 配对二维码 |
| zxing.jar | ZXing 二维码解码依赖，编译、打包及部分辅助脚本使用 |
| Link.java | HTTPS 请求、证书身份校验、直连地址选择、配对、文件上传下载和网络异常处理 |
| Spaces.java | 保存和切换已配对空间，管理域名、地址刷新、客户端版本检查与安装入口 |
| Library.java | 媒体权限、MediaStore 和用户选择的文档目录，读取 URI、文件大小与版本信息 |
| Groups.java | 按媒体种类、路径与文件名归类，匹配相机、录屏、音乐等备份范围 |
| Catalog.java | 本机媒体来源路径、拍摄时间、位置权限和元数据整理，向 NAS 补交来源 |
| ArchiveIndex.java | 手机 SQLite 表按设备、URI、文件版本保存已确认归档的内容编号，用于减少重复传输 |
| Offline.java | 保存 NAS 清单页及状态，增量更新与离线浏览。与 ArchiveIndex 的上传记录分开 |
| AlbumTools.java | 相册工具栏、搜索、日期筛选、收藏和标记交互 |
| Extras.java | 智能筛选、人像和相似图片扫描、人物标签、文件与虚拟目录整理、扩展设置 |
| CloudThumbs.java | NAS 图片缩略图、视频封面的读取、磁盘缓存和缓存回收 |
| VideoCovers.java | 视频时长、取帧、已有播放画面复用和封面加载 |
| PhotoView.java | 图片预览界面、原图解码、翻页和预览控件 |
| ZoomPhoto.java | 双击、双指缩放、平移、还原及翻页手势协调 |
| Player.java | 视频播放器、上下条切换、进度、倍速、全屏、画质、亮度和音量手势 |
| RemoteMedia.java | 供播放器按偏移读取远端内容，分段缓存、切换资源、取消读取和关闭连接 |
| Transfers.java | 前台上传服务、通知、任务排序、暂停、继续、取消和重试，在传输检查点响应控制 |
| SyncJob.java | Android JobService 定期上传入口，由系统调度，执行时间会受省电策略影响 |
| Storage.java | 手机端 NAS 磁盘容量、备份盘选择、计划、进度、历史记录及恢复页面 |
| Safety.java | 文件安全徽标、检查副本、候选筛选、释放前复核及手机回收站确认 |
| Privacy.java | Application 生命周期和应用锁，控制进入、回到前台时的身份确认 |
| SafeBox.java | 保险箱口令和导入导出流程，使用 PBKDF2 派生密钥与 AES-GCM 保护 .tdsafe 副本 |

## 4. Windows 管理端与服务器逐文件索引

### desktop/ · C# WinForms

| 文件 | 职责 |
| --- | --- |
| TaoDesk.cs | 主窗体、托盘、启动和关闭后台 Go 程序、读取服务状态、配对及存储管理入口 |
| Advanced.cs | 管理与维护页，CPU、内存、磁盘和网络曲线，硬盘健康、设备撤销、独立空间、限速、维护、扩展盘和备份策略。部分硬件不提供完整 SMART 数据 |
| Upgrade.cs | 本地版本发现、更新确认、更换 Windows 程序及保留旧程序 |

### server/ · Go 服务

| 文件 | 职责 |
| --- | --- |
| go.mod | 模块 taodrive、Go 版本与 go-qrcode、x/image 等依赖 |
| go.sum | Go 依赖内容校验记录，随源码保留 |
| main.go | 服务入口、身份和证书、配对、HTTPS 路由、归档读写及校验主流程 |
| control.go | 已配对设备授权、记录、撤销、地址及流量限制相关操作 |
| monitor.go | 连接收发字节统计、归档状态和桌面管理端状态通信 |
| extras.go | 策略和定时维护、备份整理调度、更新发现、重命名与目录操作、视频转码与缓存清理 |
| stream.go | 上传分段追加与续传写入。查视频转码请看 extras.go |
| catalog.go | 保存和读取来源目录、时间等归档元数据，合并已有来源与列表 |
| probe.go | 从文件名、照片 EXIF/TIFF、视频元数据推断拍摄时间，处理旧资料缺失信息 |
| index_windows.go | 调用 Windows SQLite 构建可用索引，减少反复读取归档元数据 |
| pages.go | 清单分页、页内容标识和缓存，配合手机 Offline.java 做增量获取 |
| thumbnail.go | 照片缩略图缓存、解码、缩放和 JPEG 方向处理 |
| previews.go | 调用 FFmpeg 生成视频封面，以及预览缓存预生成和预热 |
| trash.go | 原件与元数据配套移入回收站、列出、还原、异常移动修复和到期清理 |
| audit.go | 归档核验入口与逐库检查，配合 release/核验归档.cmd |
| main_test.go | Go 归档流程测试源码 |
| catalog_test.go | 拍摄日期、目录元数据相关测试源码 |
| internal/pool/pool.go | 扩展盘注册、原件位置解析和新文件落盘分配。既有原件保留原位置 |
| internal/storage/disk.go | Windows 卷、磁盘编号与可用空间识别，备份目标检查、配置读写和文件复制 |
| internal/storage/manager.go | 备份任务生命周期、定时计划、日志、进度、存储 API、备份对象检查和扩容入口 |
| internal/storage/snapshot.go | 构建备份快照、采集库信息、保存索引与内容对象 |
| internal/storage/restore.go | 读取备份版本，按文件或整库恢复到新目录，区别于 NAS 回收站还原 |
| internal/storage/safety.go | 最新备份匹配、逐文件重新核验、备份只读保护、历史版本整理和撤回 |

## 5. 发布目录 release/ 与旧备份工具

| 文件 | 职责 |
| --- | --- |
| release/TaoDrive.apk | 编译签名后的安卓安装包，根目录另提供带版本号的副本 |
| release/TaoDrive.apk.idsig | APK 增量安装签名辅助数据，普通安装只需 APK，不含签名私钥 |
| release/TaoDesk.exe | Windows 图形管理端，正常启动入口 |
| release/TaoDrive.exe | 真正处理网络和存储的 Go 服务。已由管理端启动时不要再运行一份 |
| release/tools/ffmpeg.exe | 64 位视频处理程序，生成视频封面和转码文件。更新时保持 tools 的相对路径 |
| release/tools/LICENSE、release/tools/README.txt | FFmpeg 许可证、版本、来源和构建信息 |
| release/ZXing-LICENSE.txt、release/go-qrcode-LICENSE.txt、release/x-image-LICENSE.txt | 三个第三方组件对应的许可文本，打包时保留 |
| release/使用说明.txt | 手机和 Windows 操作说明、功能限制 |
| release/升级前先读.txt | 现有库升级、数据保护、清理条件与相册操作说明 |
| release/存储与备份.txt | 备份盘设置、历史版本、单文件与整库恢复、扩展盘注意事项 |
| release/核验归档.cmd | 手动调用归档核验的 Windows 脚本 |
| release/备份预留.json | 早期空配置样例。当前已集成备份管理，不要用此文件覆盖运行中的 TaoBackup.json |
| backup-tool/TaoBackup.go | 旧独立备份工具的命令行入口和操作流程 |
| backup-tool/disk.go、backup-tool/snapshot.go | 旧工具的磁盘与路径处理、快照和备份逻辑。0.9 集成实现位于 server/internal/storage/ |
| backup-tool/TaoBackup.exe | 已编译的旧独立工具。需要救援时先读说明，避免与集成任务同时写同一备份库 |
| backup-tool/备份设置说明.txt、backup-tool/启动云盘和自动备份.cmd | 旧工具使用说明及原双程序启动脚本。正常 0.9 部署只启动 TaoDesk.exe |

## 6. 根目录的其余文件与 QA

| 文件 | 职责 |
| --- | --- |
| build.ps1 | 主构建脚本，依次打包签名 APK、编译 C# 管理端、编译 Go 服务端 |
| build-apk.ps1 | 仅构建安卓端的快捷脚本 |
| CheckQR.java | 测试用二维码读取辅助程序，依赖 ZXing |
| selftest.py | 旧版隔离环境中的服务和通信自测脚本，依赖 build/isolated 等本地目录 |
| 首页预览.png、授权页预览.png、云端列表预览.png、云端网格预览.png | 首页、授权、列表、网格的界面参考图，可能比当前代码早 |
| qa/build.gradle、qa/settings.gradle | 测试工程的 Gradle 配置与工程设置，不负责正式 APK 的构建 |
| qa/run.ps1 | QA 脚本入口 |
| qa/MediaFlowTest.java | 权限、配对、媒体分类、选择上传、NAS 独有照片、目录排序、缩放和续传相关测试 |
| qa/speed.py | 本机回环 HTTPS 传输比较脚本，不能反映实际手机到路由器的吞吐 |
| qa/upgrade_test.py | 最初为 0.3 到 0.4 编写的隔离升级脚本。两个 Python 脚本默认引用旧版 build/v03，需另备基线 |
| qa/build/reports/problems/problems-report.html | 已存在的 Gradle 问题报告，不能作为本版本测试结论 |

### 7. QA 自动生成文件

下面这些路径相对于 `qa/.gradle/`，是工程副本中附带的本机缓存，无需手工修改或用于发布。

| 路径 | 用途 |
| --- | --- |
| 8.13/gc.properties、vcs-1/gc.properties | Gradle 与版本控制缓存的清理状态 |
| 8.13/checksums/checksums.lock、md5-checksums.bin、sha1-checksums.bin | 同一 checksums 目录中的锁和两种校验值缓存 |
| 8.13/executionHistory/executionHistory.bin、executionHistory.lock | 同一目录中的任务执行历史数据库及锁 |
| 8.13/fileChanges/last-build.bin | 最近一次构建的文件变更状态 |
| 8.13/fileHashes/fileHashes.bin、fileHashes.lock | 文件摘要缓存及其锁 |
| buildOutputCleanup/buildOutputCleanup.lock、cache.properties、outputFiles.bin | 构建输出清理锁、属性及输出文件清单 |

## 8. 如何重新编译与发版

1. 使用 Windows x64 和 PowerShell，工作目录设为包含本文的文件夹。准备 JDK 17 并配置 `JAVA_HOME`，否则脚本会使用开发机上的固定路径。
2. 脚本从 `%LOCALAPPDATA%\Android\Sdk` 读取 Android SDK，依赖 platform android-36 和 Build Tools 35.0.0。C# 使用 .NET Framework 64 位的 csc.exe。Go 模块声明 1.26.4，需要本机有对应工具链与依赖缓存或可访问依赖源。
3. 按目标任选下方命令。构建会写入 build/ 与 release/，不自动重新生成根目录带版本号的 ZIP 和 APK。

```powershell
# 构建手机端和 Windows 两个程序
.\build.ps1

# 只构建手机端
.\build-apk.ps1

# 只构建 Windows 后台服务，在工程根目录执行
Push-Location .\server
go build -trimpath -o ..\release\TaoDrive.exe .
Pop-Location
```

**签名交接。** 原机签名文件放在 `%LOCALAPPDATA%\TaoDrive-sign\`，没有放进交接目录。脚本在缺少原密钥时会生成新密钥。异机新签名无法直接覆盖现有同包名 APK。让原持有人在可信环境完成正式签名，勿把密钥、口令或 NAS 私钥发给 AI。无需为开发而卸载用户已配对的正式版。

**发版同步。** 修改 AndroidManifest.xml 的 versionCode 与 versionName，同时搜索 Spaces.java、Upgrade.cs 和服务端更新逻辑中的版本判断。手动更新根目录版本包，Windows ZIP 保留两个 EXE、tools/、说明、许可证和核验脚本。已配对用户的本地更新目录命名示例为 `Updates/TaoDrive-10.apk`、`Updates/10/TaoDrive.exe` 和 `Updates/10/TaoDesk.exe`。该目录由管理员维护，不能放入来源不明的程序。

## 9. 维护时必须理解的数据边界

- **先保全现有库。** 生产 NAS 上的 `TaoVault/`、`TaoBackup.json`、`TaoBackup-state.json`、第二盘 `TaoDriveBackup/` 以及扩展盘 `TaoDrivePool/` 是运行数据。交给 AI 的工程不需要携带任何真实照片、配对令牌、二维码或 identity.pem。操作前保留独立可恢复的副本。升级退出旧程序后只更换程序及工具，保留原目录与配置。
- **原件、目录、缓存分开。** TaoVault/Archive 下以内容 SHA-256 标识归档，.data 是原件，.json 是关联信息，.part 是未完成的上传。Catalog 保存来源与组织信息，Trash 是 NAS 回收站。启用扩展盘后必须通过 internal/pool 解析原件位置，保留主库 Volumes.json 和所有扩展卷。旧版可能找不到分散的文件，不可直接降级。
- **备份不是目录复制。** TaoDriveBackup 中 Objects 存内容，Snapshots 存各版本索引。保留数 0 表示全部保留。整理后 Retired 仍占空间，支持撤回整理。只读属性不能抵御有权限的恶意修改。历史恢复会生成 Recovered-日期时间 目录，避免直接覆盖在用库。
- **绿色仅代表近期检查结果。** 灰色为未确认，蓝色为传输中，黄色为待核验，绿色为近期核验通过，红色为异常，云端标记说明当前授权范围内未匹配到手机原件。释放空间必须重新读取手机原件、NAS 原件和独立备份盘副本核对 SHA-256。任一不可读、版本不匹配或离线都应停止该文件的清理。只有 Android 11 及以上支持的媒体库项目，才请求用户通过系统确认移入手机回收站。不得把缓存状态、重复文件记录、同盘分类或已上传当作双盘备份证明。
- **要区分手机清理、NAS 删除与备份整理。** 三条路径各有独立作用范围。仍参加 Syncthing 双向同步的手机文件，删除可能经其他软件传播。保留主动确认，禁止自动删除唯一副本。
- **交付状态。** 0.9 已编译打包，按用户要求未进行实机、吞吐、备份恢复或升级验收。历史测试代码和缓存不代表测试通过。后续开发默认维持纯 P2P、兼容现有库，未经用户授权不连接生产 NAS、执行测试或清理资料。

