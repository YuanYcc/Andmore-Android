# Android 1.2.6 · Linux 常用工具

1.2.5 把 ARM64 工具包生成成 `aarch64.tar.gz`。Android 的资源打包器在制作 APK 时解压了文件并去掉了 `.gz`，实际路径变成 `assets/linux-tools/aarch64.tar`。安装器仍读取原路径，所以界面只显示 `linux-tools/aarch64.tar.gz`。

1.2.6 对两个架构都用 `.bundle` 后缀保存 gzip 内容，安装器读取相同后缀并解压。已有 Alpine 和 `/workspace` 保留。

覆盖安装后，打开「设置 → Linux → 重试补齐」，然后运行 `git --version && jq --version && curl --version`。
