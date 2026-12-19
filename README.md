# 随手传（PocketDrop）

安卓跨应用文件中转站：

- 在任意应用点 **「分享 → 放入随手传」**（支持单文件、多文件、图片、文档和文本）
- 自动复制暂存到应用私有目录，**无需存储权限**
- 自动弹出可拖动的**悬浮小窗 / 悬浮气泡**
- 小窗内支持**长按单个文件跨应用拖出**，或**勾选多选后批量拖出**（基于 `View.DRAG_FLAG_GLOBAL | View.DRAG_FLAG_GLOBAL_URI_READ` + `FileProvider`）
- 若目标应用不支持拖入，也提供一键**「分享」**兜底发送（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）
- 支持系统分屏 / 自由小窗打开主界面进行拖放

## 下载安装

打开本仓库 **Releases** 或 **Actions** 页面，下载最新自动编译的 `app-debug.apk` 安装即可。
