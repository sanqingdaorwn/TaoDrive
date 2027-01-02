# 桃夭云盘 · TaoDrive

通过局域网或可达的公网 IPv6，在 Windows NAS 与 Android 手机之间直接传输文件。无需中继服务。

**当前源码版本 0.9.18**　[下载服务端和客户端](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.18)　[全部发行版](https://github.com/sanqingdaorwn/TaoDrive/releases)

## 开始使用

1. 全新安装请解压 Windows 服务端，双击「00-一键启动服务端.cmd」，保留 tools。TaoClient 是普通电脑客户端。
2. 安装与原应用签名和渠道相同的 APK。首次使用时在同一局域网配对，再选择要归档的文件。
3. 保留手机原件和独立可用的备份。程序升级包不包含用户资料。

## 版本记录

| 版本 | 变更 |
| --- | --- |
| [0.9.18](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.18) | Windows 在线视频与文件浏览 |
| [0.9.17](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.17) | Windows 中文安装向导与 NAS 在线更新 |
| [0.9.16](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.16) | Windows 文件夹归档与本机清理 |
| [0.9.15](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.15) | 手机切换动效与相册布局修复 |
| [0.9.14](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.14) | 相册专注浏览、内页改版与备份盘设置 |
| [0.9.13](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.13) | 备份实况与相册整理 |
| [0.9.12](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.12) | 异常备份盘的单次手动备份 |
| [0.9.11](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.11) | 按目录下载与 Windows 客户端续传 |
| [0.9.10](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.10) | 独立检查 NAS 原件 |
| [0.9.9](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.9) | 服务端升级与程序回退 |
| [0.9.8](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.8) | 传输队列与断点续传 |
| [0.9.7](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.7) | 大相册与播放器 |
| [0.9.6](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.6) | 文件安全明细 |
| [0.9.5](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.5) | 自动检查与硬盘保护 |
| [0.9.4](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.4) | 手机分渠道更新 |
| [0.9.3](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.3) | NAS 后台副本检查 |
| [0.9.2](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.2) | Windows 服务端修复 |
| [0.9.1](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9.1) | 双渠道与一键启动 |
| [0.9](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.9) | 多用户交付预览 |
| [0.8](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.8) | 归档管理 |
| [0.7](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.7) | 视频浏览 |
| [0.6](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.6) | 存储与备份 |
| [0.5](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.5) | 回收站与批量管理 |
| [0.4](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.4) | 原目录与连续传输 |
| [0.3](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.3) | NAS 缩略图 |
| [0.2](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.2) | 手机媒体库 |
| [0.1](https://github.com/sanqingdaorwn/TaoDrive/releases/tag/v0.1) | 单设备直连预览 |

## 工程说明

android/ 是手机端，server/ 是 Windows 后台服务。
desktop/ 是 Windows 管理中心。
client/ 是普通电脑客户端。构建和文件索引见 [TSD.md](TSD.md)，使用方法见 [使用与交接](使用与交接.md)。
本版设计取舍与配色见 [界面设计](界面设计.md)。

每版安装包与说明在 Releases。源码不含构建缓存、签名材料、配对资料和运行数据。视频工具随包含它的 Windows 发行包提供，许可文件随包保留。详见 [本版说明](RELEASE.md)。
