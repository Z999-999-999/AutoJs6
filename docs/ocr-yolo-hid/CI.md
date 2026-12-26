# CI 编译验证

- 2026-12-20：fork 仓库 GitHub Actions 已启用。
- 本提交用于通过 pull_request 触发 Android CI，验证 feature/ocr-yolo-hid 分支的 Kotlin/C++ 编译。
- 构建结果回填到 STATUS.md；失败则定位修复后再次推送。
