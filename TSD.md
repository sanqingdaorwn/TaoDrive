# 桃夭云盘 0.9.2 · Windows 服务端补丁

本目录由 0.9.1 多用户工程的 server、desktop 和未改动的 client 源码组成，手机端仍用原工程。文档《使用与交接》列出用户操作和风险提示。

| 入口 | 变化 |
| --- | --- |
| desktop/Advanced.cs、Users.cs | 通过 Rows 统一兼容 ArrayList、数组和空列表，扩展盘可手动刷新，隔离各标签初始化失败 |
| desktop/TaoDesk.cs、Upgrade.cs | 区分严重异常、次级提醒和检查中状态。Windows 本地更新编号 11，Android 版本保持不变 |
| server/report.go、monitor.go | 管理中心手动与每周任务共用核验实现，以当前主库状态区分在库、回收站、已清理及仅有历史记录的对象 |
| server/internal/storage/scrub.go、manager.go | 最新主库快照与 Objects 对象去重检查，区分读取、长度与哈希问题，排除检查中切盘及移动旧版本 |
| server/internal/storage/safety.go | 核对主库清理条件时要求最新快照标为有效归档。核验期间阻止整理或撤回整理 |

在 Windows x64 使用 .NET Framework 4.8 和 Go 1.26.4。运行 build-server.ps1 编译管理中心及后台。build-windows.ps1 额外编译原电脑客户端。使用 package-server.ps1 生成轻量补丁、完整包和源代码。源代码 ZIP 不重复包含 FFmpeg，请从完整包复制 tools 到 release 下后打完整包。打包脚本不采集本地用户库。
