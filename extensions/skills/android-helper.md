---
name: android-helper
description: Android 调试与界面排查技能。使用 screenshot_take、ui_snapshot、device_info、app_list 与免提权沙箱命令诊断应用与系统状态。
---

# Android 调试与排查技能

## 界面感知与截屏（免提权 / 无障碍服务）
- 截屏: 使用内置工具 `screenshot_take`（通过 Android 11+ 无障碍原生截屏并保存到工作区）
- 读取界面树: 使用内置工具 `ui_snapshot` 获取当前界面节点文本与坐标

## 设备与应用信息排查
- 设备与沙箱通道: 调用 `device_info`
- 已安装应用列表: 调用 `app_list`（支持 `keyword` 过滤）
- 沙箱诊断命令: `pm list packages`、`dumpsys activity top`、`getprop ro.build.version.release`
