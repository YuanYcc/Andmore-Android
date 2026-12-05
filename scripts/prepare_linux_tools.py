"""Fetch the pinned Alpine packages into the generated Android assets."""
import hashlib
import io
import posixpath
import tarfile
from pathlib import Path
import re
import shutil
import sys
import urllib.request

REPOSITORIES = (
    "https://dl-cdn.alpinelinux.org/alpine/v3.23/main",
    "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.23/main",
)

output, cache, lockfile = map(Path, sys.argv[1:4])
staging = output.with_name(output.name + "-staging")
shutil.rmtree(staging, ignore_errors=True)
packages = {}
for line in lockfile.read_text().splitlines():
    if not line or line.startswith("#"):
        continue
    arch, digest, file = line.split()
    if arch not in {"aarch64", "x86_64"} or not re.fullmatch(r"[A-Za-z0-9._+-]+\.apk", file):
        raise ValueError("Invalid package lock")
    local = cache / arch / file
    local.parent.mkdir(parents=True, exist_ok=True)
    content = local.read_bytes() if local.exists() else b""
    if hashlib.sha256(content).hexdigest() != digest:
        for repo in REPOSITORIES:
            try:
                with urllib.request.urlopen(f"{repo}/{arch}/{file}", timeout=25) as response:
                    content = response.read(6 * 1024 * 1024)
                if hashlib.sha256(content).hexdigest() == digest:
                    break
            except OSError:
                continue
        else:
            raise ValueError(f"Cannot verify {arch}/{file}")
        local.write_bytes(content)
    packages.setdefault(arch, []).append(content)

# 预先组装经过哈希校验的工具，避免在 Android PRoot 内运行 apk 的安装事务。
for arch, contents in packages.items():
    # aapt 会解压并去掉 .gz 扩展名。保留 gzip 内容，使用普通资源后缀。
    destination = staging / "linux-tools" / f"{arch}.bundle"
    destination.parent.mkdir(parents=True, exist_ok=True)
    seen = set()
    with tarfile.open(destination, "w:gz", format=tarfile.PAX_FORMAT) as output_tar:
        for content in contents:
            with tarfile.open(fileobj=io.BytesIO(content), mode="r:gz", ignore_zeros=True) as package:
                for member in package:
                    name = member.name
                    if member.isdir() or name.startswith("."):
                        continue
                    if name in seen or name.split("/")[0] not in {"bin", "etc", "usr"} or posixpath.normpath(name) != name:
                        raise ValueError(f"Unexpected package path: {arch}/{name}")
                    seen.add(name)
                    entry = tarfile.TarInfo(name)
                    entry.mode = 0o755 if member.mode & 0o111 else 0o644
                    if member.issym() or member.islnk():
                        relative = posixpath.relpath(member.linkname, posixpath.dirname(name)) if member.islnk() else member.linkname
                        target = posixpath.normpath(posixpath.join(posixpath.dirname(name), relative))
                        if relative.startswith("/") or target.startswith("../") or target == "..":
                            raise ValueError(f"Unsafe package link: {arch}/{name}")
                        entry.type = tarfile.SYMTYPE
                        entry.linkname = relative
                        output_tar.addfile(entry)
                    elif member.isfile():
                        entry.size = member.size
                        output_tar.addfile(entry, package.extractfile(member))
                    else:
                        raise ValueError(f"Unsupported package entry: {arch}/{name}")
shutil.rmtree(output, ignore_errors=True)
staging.rename(output)
