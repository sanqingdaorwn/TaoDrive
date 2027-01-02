# 桃夭云盘 0.9.18 · 技术交接与文件索引

## 0.9.18 Windows 视频与文件浏览

- client/VideoSource.cs 使用 DriveApi 的配对证书与鉴权请求 /file 的字节区间，每段 512 KiB，按当前影片缓存四段并预取一段。解码器通过自定义打开、读取、定位和关闭回调获取数据。NAS 兼容播放先轮询 /stream 的 prepare 模式，再对已生成的 MP4 按区间读取。每段都核对长度及范围，关闭窗口、切换项目或更换清晰度时取消旧请求。
- client/NativeMovie.cs 动态加载应用目录下的 LibVLC 3.x x64。播放器独立工作线程控制播放、定位和解码器释放。client/Cinema.cs 管理播放状态、时间轴、音量、清晰度选择和错误恢复。client/PhotoViewer.cs 负责图像与视频切换，等待解码器停止后关闭窗口。
- client/LibrarySurface.cs 绘制文件列、侧栏与搜索，缩略图最多两个并发请求，按当前账号保留至多 96 个缩略图结果。client/FluentKit.cs 负责圆角、图标按钮与内容区过渡。Client.cs 与 FolderView.cs 保留原有账户、文件和归档操作。
- build-video.ps1 从锁定摘要的 VideoLAN.LibVLC.Windows 3.0.24 NuGet 包中提取 Windows x64 解码组件。可设置 TAO_LIBVLC_PACKAGE 指向本地 nupkg。build-windows.ps1 调用此脚本。build-installer.ps1 和 installer/client.iss 将 video 组件与许可打入安装包，package.ps1 另生成包含程序及 video 的便携包。分发时保留 installer/LibVLC-LICENSE.txt 与 LibVLC-NOTICE.txt。源码包提供构建步骤，原生 DLL 随二进制包分发。
- 本版复用 0.9.17 的 Windows 在线更新协议与服务程序。发布端保持原签名身份。已编译和打包，按用户要求未执行实际视频播放、安装或传输测试。

## 0.9.17 电脑端安装与更新

- client/WindowsUpdate.cs 在首次成功读取归档后及每六小时轮询 /updates?channel=windows，主动检查与上传互斥。只允许对当前配对服务器作带认证的 HTTPS 请求，固定渠道、构建号与摘要。确认后续传到账号本机的按摘要分隔的临时目录，校验后打开安装向导。
- client/WindowsRelease.cs 与管理中心共用发行公钥，核对签名和文件摘要。签名覆盖包身份、版本名、构建、字节数和 SHA-256。说明由本地管理员编辑。桌面程序通过 desktop/WindowsUpdates.cs 接受签名 ZIP。server/mobileupdates.go 在已认证的现有 API 上增加 windows，使用独立 windows.json 和 windows/<sha>.exe。旧入口不会发放 EXE。手机和服务端补丁协议不变。
- installer/client.iss 是 Inno Setup 的安装脚本，生成按用户安装的向导和卸载入口。先运行 build-windows.ps1，再用 PowerShell 7 运行 build-installer.ps1 -Compiler 指定的ISCC路径。使用 Inno Setup 6.7.3，Languages 需有相同版本项目提供的 ChineseSimplified.isl。普通编译生成安装包，-Publish 额外生成发行 ZIP，要求原发行账号的 Windows CNG 签名密钥。密钥不随工程分发。正式机换机前须为现有客户端发布可信公钥迁移版本。package.ps1 用于汇总已发布程序及原渠道安卓包。

## 1. 版本与新增入口

以 0.9.15 交付工程为基础，沿用多用户、直连、管理端与回收站修复。源码路径相对工程目录，安装包及恢复边界见《使用与交接》。手机客户端版本号 24，包名 cn.taodrive，独立预览包为 cn.taodrive.preview091。

- client/Client.cs 管理账号、筛选、文件夹拖入、预览与传输重试。client/DriveApi.cs 负责凭据保存、配对、接口请求和传输校验。client/TaoClient.ico 为图标。release/TaoClient.exe 可独立运行。
- desktop/Users.cs 管理用户与备份，server/users.go 在同一端口按用户标识路由并检查完整凭据。管理指令由本机控制通道发起。主库位于 TaoVault，普通用户位于 TaoUsers/<用户编号>，账号表在 Catalog/Library.sqlite，不可当缓存删除。member.go 负责普通用户独立备份和恢复，主库任务不包含普通用户。
- 手机首页通过 android/Safety.java 和 ReplicaClient.java 发出任务指令并缓存报告。server/checks.go 与 internal/storage/review.go 在服务端执行。每个账号各自保存结果，TLS 证书相同也不代表相同账号。旧手机检查服务已移出 APK，历史源码和相应的旧用例在 qa/Legacy-*.java.txt。
- QA 源码包括 server/users_test.go、server/internal/pool/users_test.go、server/windows_client_test.go、qa/ClientFlow.cs、qa/control_flow.py、qa/SafetyFlowTest.java。qa/windows-tests.ps1 和 qa/android-tests.ps1 为历史测试入口。

### 0.9.16 Windows 选择性归档

- Windows 普通客户端更新到 0.9.16。NAS 的管理程序、后台和补丁保留 0.9.14 构建 23。安卓沿用 0.9.15 构建 24。单独编译客户端可使用 build-windows.ps1 中针对 client 目录的 csc 命令，目标是 .NET Framework x64。package.ps1 单独核对客户端 FileVersion，源码包采用 0.9.16 版本号。
- client/Client.cs 管理用户切换、虚拟文件列表、筛选、上传拖放、传输状态和工具栏。FolderView.cs 管理文件夹图标、浏览路径、回到父级、键盘操作、上传清单及两种模式。文件夹行不会传给原件改名、下载或回收接口。
- client/FolderPlan.cs 按选区建立一次性任务。移除选区中重复的子目录，拒绝整盘和受保护目录。记录相对路径、标识、长度、属性、修改时间和保留原因。仅发送以「电脑上传」为根的来源标签，不上送用户目录绝对路径。手动整理过的原件若未能保存新标签则停止清理。
- client/FolderUpload.cs 在工作线程分阶段调用 DriveApi.SendContent、/verify、/sources、/manifest。整批完成后检查本地摘要和活动归档，再交给回收站。上传支持服务器原来的偏移续传，重试重新列出范围并等待确认。分批上传已成功的原件不因取消回滚。
- client/ArchiveTree.cs 从每个活动原件的 Folders 生成目录，按完整路径和摘要建立索引。内容寻址的旧服务不能表示空文件和多名称，遇到这些情况另存普通小型 JSON 文档，格式 TaoDrive.Tree.1，归入「电脑目录记录」。Content 为 null 代表空目录，空字符串代表零字节文件，其他值必须是仍在相应目录的活动原件 ID。每页最多 64 条上传。客户端校验文档名称、摘要、结构与相对路径，仅用作显示，不按服务端路径写入本机。原件移入回收站后别名不会让它重新出现。
- client/Resume.cs 延用已校验的断点下载与同名另存。零字节文件按目录记录另建空文件。client/RecycleGuard.cs 仅向 Windows Shell 提交已核对的文件，逐项检查允许列表、回收标志、文件标识和数据流。目录保留。用户中途停止时报告已处理数量。无递归删除或直接擦除的回退路径。
- 核对限于主库原件和目录，未将备份盘成功设为前提。保留独立备份。按用户要求仅编译打包，功能实测由用户进行。

### 0.9.15 Android 动效与固定布局

- android/PageMotion.java 管理单一窗口中的页面交接。Screen 记录正在显示的页面、来源、分类、网格和交互模式。Track 自行绘制选中背景，不参与子控件宽度分配。动画期间保留最多两棵页面视图树，退出页不响应触摸或读屏。新点击可以中断过渡，刷新可以接续当前进度。
- android/Main.java 使用一次 setContentView 安装容器。滚动位置在首帧前恢复。相册为三种来源保留固定的排布入口、摘要栏及选择区。trashColumns、cloudColumns、localColumns 分别保存排布。AlbumTools.java 用筛选菜单及搜索框显示条件。
- android/WindowMotion.java、android/res/anim/ 和 android/res/values*/ 区分页面、照片、底部面板和系统启动画面。DriveUi.java、Storage.java 与 Scan.java 负责接入。PhotoView.java 和 Player.java 把控制层移到媒体上方。ZoomPhoto.java 支持可打断的缩放。
- Android 构建 24。服务端和 Windows 客户端沿用 0.9.14，补丁版本仍为 23。package.ps1 分开管理两个平台的版本。纯手机更新只需要编译、签名 APK 并发布双渠道清单。

### 0.9.14 内页与风险策略

- android/DriveUi.java 实现容量环、双色图标、面板和选中态。Main.java 和 AlbumTools.java 管理专注浏览、位置、日期、排序和排布。文件详情与播放分别在 PhotoView.java 和 Player.java。Extras.java 提供分组设置。TransferRun.java 计算已处理比例。
- desktop/Advanced.cs 的管理功能使用纵向选项卡。BackupWindow.cs 与 android/Storage.java 分别提供本机和主用户策略入口，client/Client.cs 更新列表与键盘焦点。
- server/internal/storage/disk.go 的 RiskVolume 只记录被授权的备份卷组合。manager.go 接收 risk-on 与 risk-off，切换策略不重算已有计划，换卷重选时清除。monitor.go 将桌面命令传给同一入口。
- health.go 保持原有 Hold 和 Allowed，BackupException 仅影响备份。manager.go 和 member.go 将受控的备份交给 riskRun，在 snapshot.go 中复用逐项回读与校验。overview.go 单独计算备份是否暂停。实际读写错误仍会使任务未完成，不自动清除文件。
- 公开发行包默认不启用忽略风险。运行时的盘符、卷标识和配置不属于源码包。

### 0.9.13 备份实况和相册整理

- android/DriveUi.java 提供浅深色、按钮反馈、文字层级和触控间距。Main.java 调整首页容量、归档和空状态。AlbumTools.java 管理搜索与筛选。Safety.java 管理安全标记。样式和页面编排见 [界面设计](界面设计.md)。
- android/Storage.java 读取主用户存储概览、计划、任务、磁盘保护和历史记录。兼容未提供 Overview 的旧服务端。
- server/internal/storage/overview.go 只读取目录和版本索引元信息，通常缓存 45 秒。Overview.State 表示 unset、offline、empty、missing、incomplete、changed、found 或 unknown。found 不能单独证明文件完整。PlanHint 显示手动、计划中、运行、到期、等待和暂停原因。
- manager.go、snapshot.go、health.go 负责盘点、对象写入、回读、版本提交、风险状态和历史摘要。server/checks.go 对主库核验结果增加索引状态约束。server/monitor.go 将盘符查询与每秒的桌面进度输出分开。
- desktop/TaoDesk.cs 提供 Windows 管理中心入口。desktop/BackupWindow.cs 展示备份状态、进度、计划和历史原因。原有设备身份、传输接口及备份内容格式保持兼容。

### 0.9.12 可控的备份重试

- desktop/TaoDesk.cs BackupClick 以当前目标盘符和卷号确认单次操作，server/monitor.go 仅本地控制台命令可达。internal/storage/manager.go 中 ManualRisk 在任务锁内校对状态。riskRun 只传给当次快照写入，普通任务与网络接口不接受该动作。
- disk.go 与 snapshot.go 在复制期调用任务自身的保护检查。风险模式对现存和新增对象都读回核对，新增对象设置只读，错误中止。health.go 输出盘符离线与换卷的区别。

### 0.9.11 两端传输与桌面图库

- android/BatchFolders.java 只通过系统文件选择器创建独立批次目录，清理无效路径字符，限制深度及单段长度。AlbumTools.java 和 Main.java 记录当次未完成的选择，仅在原用户空间内允许重试，重试不依赖跨会话的目录写权限。
- client/DriveApi.cs 加入格式 2 的分页、ETag、304 和旧格式回退，兼容过期页 409，按内容摘要复用内存页。流式 PUT 上限取服务端上限与 32 MiB 中的较小者，512 KiB 缓冲。写入应答丢失时先重查 offset，结束仍要求原件摘要和来源登记回执。
- client/Resume.cs 以 Windows 当前用户保护续传凭据，绑定账户、内容 ID、目标目录及磁盘文件身份。只允许普通单链接临时文件，严格检查 Range、字节数、整份文件摘要。client/Client.cs 处理检索、排序、批量选择、进度和位置。PhotoViewer.cs 处理可取消的预览、照片高分辨率请求、封面、缩放与切图。

### 0.9.10 原件检查和副本报告分离

- server/checks.go 在主库提供 /safety/originals，独立保存 Catalog/OriginalCheck-v1.json。/safety/job 继续使用 CopyCheck-v1.json。原件任务完全由用户发起，不附加备份对象、快照或修复函数。服务重启后仅恢复记录，继续需要再次确认。两类任务互斥，并共享低优先级读盘控制。server/monitor.go、report.go、desktop/Advanced.cs 接入进度、关机与升级检查。
- internal/storage/health.go 分离 OriginalAllowed 和 Allowed。前者要求主存储及全部扩展盘健康证据齐全且未过期。ReviewScope 根据备份卷、库、账号及最近一次备份时间生成版本标记。任务途中发生变化时停止，旧记录没有标记或标记不符时响应 ScopeChanged。
- android/OriginalCheck.java 控制独立任务和结果筛选。ReplicaClient.java 使用独立的 original_results 与 original_cursor_v1 表。Safety.java、Extras.java 和 Main.java 区分原件与副本。仅查原件的 single 状态绝不写入双副本表，也不授予清理权限。

### 0.9.9 服务端补丁和安装交接

- desktop/PatchFiles.cs 检查补丁清单和两个固定程序名，只写入新目录。desktop/PatchUi.cs 提供导入、安装、回退入口。desktop/Upgrade.cs 负责同卷暂存、逐文件替换、恢复日志、程序启动及端口确认。TaoPatch.json 中 Version 与 Android 内部构建号同步，Name 为版本，Desktop、Server 为各 EXE 的 SHA-256。清单不具备发布者签名。
- Updates/数字版本号 目录只放待安装的程序和校验清单。Rollback-时间-随机标识 中包含旧程序、旧清单和 incoming。TaoUpdate.pending 仅记录未完成的文件切换，Applied.txt 记录已应用的最高构建号。没有修改 TaoVault、TaoUsers、备份盘或手机渠道的逻辑。手动回退只列出支持持久告警的构建 15 及以上。
- server/users.go 对 HTTP 请求计数并在本机命令 update-stop 到达时尝试独占。monitor.go 在没有传输且最近 2.5 秒无活跃媒体请求、没有用户任务或核验的条件下预留停机。internal/storage/manager.go 阻止停机期间的自动备份启动。失败返回 TAO_PATCH_BUSY。正常退出仍独立处理。
- android/MobileUpdate.java 在本地先核对内容、包名、版本与已安装应用的签名再申请系统安装。VerifiedApk.java 只为本应用的安装包提供临时只读 URI。build-android-test.ps1 为预览包设置独立 Provider 地址。package.ps1 生成 TaoPatch.json 并放入补丁。

### 0.9.8 传输层与文件状态

- android/ArchiveIndex.java 批读本轮可用的 MediaStore 版本索引。Link.java 每通道复用 512 KiB 流缓冲与有上限的小文件缓存，局域网双通道，公网单通道。仅收到 /manifest?format=2 的 X-Tao-Small-Put: 1 且局域网地址吻合时可省略小文件探测。重试前重新读取已确认偏移，单项最多再试两次。下载在同一输出流校验 206、Content-Range、文件长度、SHA-256，手机写入错误直接停止。
- android/TransferRun.java 合并计数、速率与本空间失败清单。Transfers.java 处理手动服务、队列、通知和单项重试。SyncJob.java 让出手动任务，记录独立结果。网络限制下按实际非计费网络绑定直连。Main.java 保存下载目标 ID、长度和空间，避免重复拉取 /list。Catalog.java 缩短目录批次并过滤非法控制字符。
- server/pages.go 协商小文件直传。server/main.go、upload_windows.go 对部分文件的读取异常和真实内容错误分开处理。使用同卷且拒绝覆盖的 MoveFile 发布，冲突返回 HTTP 409，校验不符返回 422，存储异常返回 503。隔离目录首份异常数据不自动清除，不能用作有效副本。

### 0.9.7 相册与播放管线

- server/pages.go 与 catalog.go 按账号提供 /manifest?format=2，归档、回收站、排除项分别通过 Pages、TrashPages、ExcludedPages 标识内容页。普通 /manifest 仍输出旧格式。If-None-Match 命中当前摘要时返回 304。android/Offline.java 校验页摘要，409 重新请求一次，Main.java 只在清单变化时重建对象，选中项与锚点按筛选范围保留。
- server/thumbnail.go 增加 GET /preview?id=…，鉴权后在内存生成最长边 2048 像素的 JPEG，不覆盖普通缩略图；原图仍经 /file 且按 SHA-256 校验。android/PhotoView.java、ZoomPhoto.java 负责翻页、缩放与收藏。CloudThumbs.java 限制尺寸，后台回收较旧缓存并按空间清理。MediaRead.java 在离开视图时取消请求。
- server/previews.go 优先在第 0.75 秒尝试生成封面，短片回退第一帧。extras.go 提供 Size、Queued、Through、Duration 转码反馈，等待者超过 32 秒不轮询时按周期停止临时转码。Player.java 与 PlayerPages.java 管理播放队列和当前解码器，RemoteMedia.java 逐段校验返回范围，并有条件地在局域网预读一段。PlaybackHistory.java 按空间隔离续播位置，不存媒体内容。
- 地址配置与传输锁分离。旧手机、预览版及独立 Windows 客户端仍使用原有配对和数据文件。

### 0.9.6 保护状态与核验明细

- server/evidence.go 把主用户的旧核验报告中明确列出的在库备份异常纳入历史。仅接收编号条目和合法内容编号。回收站、已清理和历史快照提醒均不计入。主用户报告不会传给成员。server/checks.go 按账号保留上一轮最新记录，与本次进度分别计算。任务因磁盘保护中断时标记 Protected，恢复可用后重新验证进度。
- /safety/job 原接口保持兼容。新客户端传 view=timeline、epoch、run、offset，按 Count、Next 翻页，每页最多 384 条。Epoch 在服务重启时改变，Run 在工作列表改变时更新。优先发送 History 条历史记录，状态加 past_，再发送本轮记录覆盖同一 ID。Count 是需要传送的记录数，不等于在库文件数。Done、Failed 等只计算本轮。
- android/ReplicaClient.java 使用 replica_cursor_v3，SQLite 同一事务更新游标和明细。Safety.java 按当前归档清单展示明细并把筛选交给 Extras.java。历史记录没有释放文件的权限。desktop/Advanced.cs 显示剩余数量，TaoDesk.cs 区分待命和保护暂停。
- storage/health.go 的 Hold 是阻止新核验、备份或维护的状态，覆盖掉盘、告警证据不可读及健康报告失效。原备份卷的历史故障不随临时离线消失。检查与备份按文件和复制块复查，手动恢复路径保持独立。不会自动清除风险标记或改盘。Desktop 升级阈值和移动版本号均为 15。

### 0.9.5 自动检查、告警与副本重建

server/internal/storage/health.go 汇总硬盘信号并在 Catalog/BackupAlert-v1.txt 记录出现过可靠故障证据的备份卷标识。health 的 Allowed 是清理和修复前置条件。检查过程中用户播放或上传时，前台请求优先。server/checks.go 每分钟判断 24 小时周期和最近成功备份时间。server/report.go 复用周检的摘要结果，成员库独立。storage/review.go 仅重建已核实原件对应的异常副本，修复时复查快照、卷标识、文件身份、空间和内容，先隔离旧对象后提交，不修改原件。旧版手机请升级至内部版本号 14。

/safety/job 和管理端状态包含 DiskHealth。副本任务提供 OriginalErrors、BackupErrors、Repaired、Current 和 Repairing。ReplicaClient 使用新版分页游标拉回过期明细，Safety 保留历史状态且清理仍要求最新三份内容核验。硬盘风险模式不发起额外全盘读取。

### 0.9.4 手机更新协议

- desktop/MobileUpdates.cs 负责发布窗口、ZIP 读取及 Android 二进制 XML 清单解析。仅接受 cn.taodrive 和 cn.taodrive.preview091，要求字面量版本名、正整数版本号和不超过 512 MiB 的 APK。管理端读取元数据与内容摘要，不代替手机核实签名。
- 发布后文件按 Updates/{stable,preview}/<SHA256>.apk 存放，分别原子更新 stable.json 和 preview.json。未删除历史包。签名私钥仅在构建机。发布说明最多 3000 字。Windows 程序旧的数字升级目录与手机渠道独立。
- server/mobileupdates.go 在既有已认证的 /updates 接口读取 channel=stable 或 preview，返回 Package、Name、Version、Notes、Size、SHA256。get=版本号和 sha=摘要同时匹配才下载，包变动返回 412。Go ServeContent 实现 ETag、Range 和 If-Range。无 channel 的旧客户端使用 Updates/legacy-channel.txt 指定的 stable、preview 或 off。没有此文件时由 extras.go 处理旧数字命名包。
- android/Spaces.java、Extras.java 负责入口与版本提示，MobileUpdate.java 经 Link.java 使用原有局域网和 IPv6 直连路径。应用私有缓存按空间、渠道、版本号和摘要隔离。续传前检查响应范围、长度及 ETag，完整响应从头写入。下载完成核对 SHA-256、包名、签名与版本，写入系统下载目录并交系统安装。Android 10 以下仍需手动安装。首次从 0.9.3 升至 0.9.4 时使用旧界面。
- 下次发布需同步提升 AndroidManifest.xml、MobileUpdate.RELEASE、Extras 更新提示、Go 版本信息、Upgrade.cs 阈值和各个构建脚本中的版本。预览版保留原有 preview091 包名。

### 0.9.3 副本检查与续跑

1. 按账号授权访问 GET /safety/job?run=任务编号&offset=游标。POST 同一路径发送 JSON 对象，Op 可为 start、full、pause、resume、cancel，Run 必须等于刚读到的值。首次空串。控制失败返回 Error，客户端重新取状态。检查状态有 idle、running、paused、done、cancelled、failed。
2. 每页返回 Done、Total、Safe、Single、Unavailable、Failed、Skipped、Reused、Now、Offset、Next 等字段及最多 384 条 Rows。每条包括 ID、State、At。At 与 Now 为服务端毫秒时钟，复用记录保留原检查时间。游标失效将从第 0 条返回。没有 600 条的任务终止条件。手机关闭后停止轮询，服务端继续运行。收回结果仅影响本机显示。
3. 每个账号目录中的 Catalog/CopyCheck-v1.json 通过临时文件持久化，按数量或约 4 秒在文件边界保存。启动加载、手动续跑会先重读最新清单，用路径、文件长度、修改时间和备份盘身份检查可复用记录，过期和变更项目重新读。中断的单个大文件从头读。双盘命中必须是当前用户的最新版本中 Archive 引用的对象。进度文件不属于备份快照。
4. 后台摘要计算一次仅允许一个账号读盘，按 512 KiB 分段，在每段处理暂停、关闭或主动让出资源。传输、播放和备份不使用该任务槽。新的副本检查不请求全库冻结。原来的 Windows 完整性核验和备份锁定规则保持不变。
5. android/ReplicaClient.java 每次只拉一页，SQLite 同一事务更新 safety 与 replica_cursor。界面按用户隔离并仅更新可见徽标，超过 24 小时的记录不授权清理。清理仍走 /safety?fresh=1，强制重新核对三份内容。离线、仅名称匹配和缓存命中均不能单独授权清理。
6. android/PlayerPages.java 在 TextureView 所在页面两侧显示相邻封面，松手时 ValueAnimator 切页或回弹。Player 处理系统转向、手动方向与解码器生命周期。GalleryGestures.java 处理双指改变列数与长按滑选。上传所选使用绑定账号、URI 及文件版本的 workItems，独立于定期备份范围。QA 入口保留，历史手机前台任务用例不再适用于本版。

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
| 检查副本、释放手机空间 | Safety → ReplicaClient → NAS，清理经 Link → Android 系统回收站 | /safety/job 由 checks.go 执行。`/safety` 对应 internal/storage/safety.go。必须区分近期核验记录与本次实际核验，详见第 9 节 |
| 备份硬盘、定时备份、历史恢复 | Storage | `/storage` 进入 internal/storage/。NAS 本机执行复制和恢复。独立备份盘与存放原件的扩展盘用途不同 |
| 应用锁、保险箱、外观 | Privacy、SafeBox、DriveUi | 应用锁依赖系统凭据或支持的生物识别。保险箱在手机加密后上传独立副本，单个文件上限 32 MiB，原明文保留，文件名可能可见，密码丢失无法找回 |
| 设备管理、性能和扩容 | Spaces、Storage | TaoDesk.cs、Advanced.cs 与 Go 控制逻辑协作。只有主用户具有存储管理权限。普通用户共用端口、各自独立存储。独立空间各用一套目录、身份、端口和进程，无 Windows 账户级隔离 |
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
| PlayerPages.java | 邻页封面预取、拖动转场、边缘回弹和动画取消 |
| GalleryGestures.java | 手机及归档双指排布、连续滑选与滚动 |
| Player.java | 视频播放器、上下条切换、进度、倍速、全屏、画质、亮度和音量手势 |
| RemoteMedia.java | 供播放器按偏移读取远端内容，分段缓存、切换资源、取消读取和关闭连接 |
| Transfers.java | 前台上传服务、通知、任务排序、暂停、继续、取消和重试，在传输检查点响应控制 |
| SyncJob.java | Android JobService 定期上传入口，由系统调度，执行时间会受省电策略影响 |
| Storage.java | 手机端 NAS 磁盘容量、备份盘选择、计划、进度、历史记录及恢复页面 |
| ReplicaClient.java | NAS 检查控制、分页游标和手机 SQLite 结果缓存 |
| Safety.java | 文件安全徽标、检查副本、候选筛选、释放前复核及手机回收站确认 |
| Privacy.java | Application 生命周期和应用锁，控制进入、回到前台时的身份确认 |
| SafeBox.java | 保险箱口令和导入导出流程，使用 PBKDF2 派生密钥与 AES-GCM 保护 .tdsafe 副本 |

## 4. Windows 管理端与服务器逐文件索引

### desktop/ · C# WinForms

| 文件 | 职责 |
| --- | --- |
| TaoDesk.cs | 主窗体、托盘、启动和关闭后台 Go 程序、读取服务状态、配对及存储管理入口 |
| Advanced.cs | 管理与维护页，CPU、内存、磁盘和网络曲线，硬盘健康、设备撤销、独立空间、限速、维护、副本检查进度、扩展盘和备份策略。部分硬件不提供完整 SMART 数据 |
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
| checks.go | 副本后台任务、暂停、取消、重启恢复和分页响应 |
| internal/storage/review.go | 枚举用户备份快照，计算原件和独立对象的 SHA-256 |
| audit.go | 归档核验入口与逐库检查，配合 release/核验归档.cmd |
| main_test.go | Go 归档流程测试源码 |
| catalog_test.go | 拍摄日期、目录元数据相关测试源码 |
| internal/pool/pool.go | 扩展盘注册、原件位置解析和新文件落盘分配。既有原件保留原位置 |
| internal/storage/disk.go | Windows 卷、磁盘编号与可用空间识别，备份目标检查、配置读写和文件复制 |
| internal/storage/manager.go | 备份任务生命周期、定时计划、日志、进度、存储 API、备份对象检查和扩容入口 |
| internal/storage/snapshot.go | 构建备份快照、采集库信息、保存索引与内容对象 |
| internal/storage/restore.go | 读取备份版本，按文件或整库恢复到新目录，区别于 NAS 回收站还原 |
| internal/storage/safety.go | 最新备份匹配、逐文件重新核验、备份只读保护、历史版本整理和撤回 |

## 5. 发布目录 release/

| 文件 | 职责 |
| --- | --- |
| release/TaoDrive.apk | 编译签名后的安卓安装包，根目录另提供带版本号的副本 |
| release/TaoDrive.apk.idsig | APK 增量安装签名辅助数据，普通安装只需 APK，不含签名私钥 |
| release/00-一键启动服务端.cmd | NAS 用户启动入口。确认两个程序齐全后从脚本所在目录启动管理中心，由管理中心拉起后台服务。 |
| release/00-一键启动服务端.cmd | 唯一推荐的 NAS 日常启动入口 |
| release/TaoDesk.exe | Windows 图形管理端，正常启动入口 |
| release/TaoDrive.exe | 真正处理网络和存储的 Go 服务。已由管理端启动时不要再运行一份 |
| release/tools/ffmpeg.exe | 64 位视频处理程序，生成视频封面和转码文件。更新时保持 tools 的相对路径 |
| release/tools/LICENSE、release/tools/README.txt | FFmpeg 许可证、版本、来源和构建信息 |
| release/ZXing-LICENSE.txt、release/go-qrcode-LICENSE.txt、release/x-image-LICENSE.txt | 三个第三方组件对应的许可文本，打包时保留 |
| release/使用说明.txt | 手机和 Windows 操作说明、功能限制 |
| release/升级前先读.txt | 现有库升级、数据保护、清理条件与相册操作说明 |
| release/存储与备份.txt | 备份盘设置、历史版本、单文件与整库恢复、扩展盘注意事项 |
| release/核验归档.cmd | 手动调用归档核验的 Windows 脚本 |

## 6. 根目录的其余文件与 QA

| 文件 | 职责 |
| --- | --- |
| build.ps1 | 主构建脚本，依次打包签名 APK、编译 C# 管理端、编译 Go 服务端 |
| build-server.ps1 | 仅编译 Windows 管理端和 Go 服务 |
| build-apk.ps1 | 仅构建安卓端的快捷脚本 |
| CheckQR.java | 测试用二维码读取辅助程序，依赖 ZXing |
| selftest.py | 旧版隔离环境中的服务和通信自测脚本，依赖 build/isolated 等本地目录 |
| qa/build.gradle、qa/settings.gradle | 测试工程的 Gradle 配置与工程设置，不负责正式 APK 的构建 |
| qa/run.ps1 | QA 脚本入口 |
| qa/MediaFlowTest.java | 权限、配对、媒体分类、选择上传、NAS 独有照片、目录排序、缩放和续传相关测试 |
| qa/speed.py | 本机回环 HTTPS 传输比较脚本，不能反映实际手机到路由器的吞吐 |
| qa/upgrade_test.py | 最初为 0.3 到 0.4 编写的隔离升级脚本。两个 Python 脚本默认引用旧版 build/v03，需另备基线 |
| qa/build/reports/problems/problems-report.html | 已存在的 Gradle 问题报告，不能作为本版本测试结论 |

## 7. 构建与交付

Windows x64 环境需 .NET Framework 4.8、Go 1.26.4、JDK 17、Android SDK platform 36、Build Tools 35.0.0。设置 JAVA_HOME，SDK 默认在 %LOCALAPPDATA%\Android\Sdk。

- build.ps1 编译两个安卓变体并用本机既有密钥签名，随后调用 build-windows.ps1。缺少密钥时用 build.ps1 -Unsigned。不要发布遗留旧包。
- build-android-test.ps1 负责资源和 DEX 编译、不同包名及对齐。signing/original-aligned.apk 为原包名未签名产物，说明见 signing/说明.txt。密钥和口令在发布机 %LOCALAPPDATA%\TaoDrive-sign 内，不得打包。
- build-windows.ps1 编译管理端、电脑端和服务端。源码包不含视频工具，请从 Windows ZIP 复制 tools 至 release/。
- package.ps1 在签名和 Windows 构建后使用。向工程上一级写入两个 APK、TaoClient.exe、升级补丁、完整 Windows 包、源码 ZIP 和文档。

## 8. 维护时必须理解的数据边界

- **先保全现有库。** 生产 NAS 上的 TaoUsers、 `TaoVault/`、`TaoBackup.json`、`TaoBackup-state.json`、第二盘 `TaoDriveBackup/` 以及扩展盘 `TaoDrivePool/` 是运行数据。交给 AI 的工程不需要携带任何真实照片、配对令牌、二维码或 identity.pem。操作前保留独立可恢复的副本。升级退出旧程序后只更换程序及工具，保留原目录与配置。
- **原件、目录、缓存分开。** TaoVault/Archive 下以内容 SHA-256 标识归档，.data 是原件，.json 是关联信息，.part 是未完成的上传。Catalog 保存来源与组织信息，Trash 是 NAS 回收站。启用扩展盘后必须通过 internal/pool 解析原件位置，保留主库 Volumes.json 和所有扩展卷。旧版可能找不到分散的文件，不可直接降级。
- **备份不是目录复制。** TaoDriveBackup 中 Objects 存内容，Snapshots 存各版本索引。保留数 0 表示全部保留。整理后 Retired 仍占空间，支持撤回整理。只读属性不能抵御有权限的恶意修改。历史恢复会生成 Recovered-日期时间 目录，避免直接覆盖在用库。
- **绿色仅代表近期检查结果。** 灰色为未确认，蓝色为传输中，黄色为待核验，绿色为近期核验通过，红色为异常，云端标记说明当前授权范围内未匹配到手机原件。释放空间必须重新读取手机原件、NAS 原件和独立备份盘副本核对 SHA-256。任一不可读、版本不匹配或离线都应停止该文件的清理。只有 Android 11 及以上支持的媒体库项目，才请求用户通过系统确认移入手机回收站。不得把缓存状态、重复文件记录、同盘分类或已上传当作双盘备份证明。
- **要区分手机清理、NAS 删除与备份整理。** 三条路径各有独立作用范围。仍参加 Syncthing 双向同步的手机文件，删除可能经其他软件传播。保留主动确认，禁止自动删除唯一副本。
- **交付状态。** 0.9.15 手机端已编译打包，按用户要求未进行实机、吞吐、备份恢复或升级验收。历史测试代码和缓存不代表测试通过。后续开发默认维持纯 P2P、兼容现有库，未经用户授权不连接生产 NAS、执行测试或清理资料。
