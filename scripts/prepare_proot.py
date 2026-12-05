"""Prepare version-pinned Android PRoot binaries and notices for the APK."""
import hashlib
import io
from pathlib import Path
import shutil
import sys
import tarfile
import urllib.request

BASE = "https://packages.termux.dev/apt/termux-main/"
PACKAGES = {
    "proot": ("pool/main/p/proot/proot_5.1.107.102", {
        "aarch64": "10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030",
        "x86_64": "2497064226c15971be8131c7facead94a06c225347796326a383c832dca57758",
    }, {"bin/proot": "libandmore_proot.so", "libexec/proot/loader": "libandmore_loader.so"}),
    "libtalloc": ("pool/main/libt/libtalloc/libtalloc_2.5.0", {
        "aarch64": "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7",
        "x86_64": "b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530",
    }, {"lib/libtalloc.so.2.5.0": "libtalloc.so"}),
    "libandroid-shmem": ("pool/main/liba/libandroid-shmem/libandroid-shmem_0.7", {
        "aarch64": "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6",
        "x86_64": "ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797",
    }, {"lib/libandroid-shmem.so": "libandroid-shmem.so"}),
}


def deb_tar(deb):
    if not deb.startswith(b"!<arch>\n"):
        raise ValueError("Invalid Debian package")
    offset = 8
    while offset + 60 <= len(deb):
        header = deb[offset:offset + 60]
        size = int(header[48:58])
        start = offset + 60
        if header[:16].rstrip(b" /").startswith(b"data.tar"):
            return tarfile.open(fileobj=io.BytesIO(deb[start:start + size]), mode="r:*")
        offset = start + size + size % 2
    raise ValueError("Data archive missing")


def checked_package(cache, base, arch, digest):
    name = f"{base.split('/')[-1]}_{arch}.deb"
    cached = cache / name
    if cached.is_file():
        data = cached.read_bytes()
    else:
        with urllib.request.urlopen(f"{BASE}{base}_{arch}.deb", timeout=25) as response:
            data = response.read(2_000_000)
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"SHA-256 mismatch in {name}")
    cached.write_bytes(data)
    return data


def prepare(out, cache):
    cache.mkdir(parents=True, exist_ok=True)
    staging = out.with_name(out.name + "-staging")
    shutil.rmtree(staging, ignore_errors=True)
    notices = staging / "assets" / "linux-licenses"
    notices.mkdir(parents=True)
    for license_file in Path(__file__).with_name("linux-licenses").glob("*.txt"):
        shutil.copyfile(license_file, notices / license_file.name)
    for arch, abi in (("aarch64", "arm64-v8a"), ("x86_64", "x86_64")):
        target = staging / "jni" / abi
        target.mkdir(parents=True)
        for name, (base, digests, paths) in PACKAGES.items():
            deb = checked_package(cache, base, arch, digests[arch])
            with deb_tar(deb) as archive:
                prefix = "./data/data/com.termux/files/usr/"
                for source, destination in paths.items():
                    data = archive.extractfile(prefix + source).read()
                    # Android extracts only lib*.so. Keep the ELF string-table offsets intact.
                    data = data.replace(b"libtalloc.so.2\0", b"libtalloc.so\0\0\0")
                    (target / destination).write_bytes(data)
                if arch == "aarch64":
                    license_member = archive.getmember(prefix + f"share/doc/{name}/copyright")
                    if license_member.issym():
                        license_text = notices / Path(license_member.linkname).name
                        if not license_text.is_file():
                            raise ValueError(f"Missing license for {name}")
                        shutil.copyfile(license_text, notices / f"{name}.txt")
                    else:
                        (notices / f"{name}.txt").write_bytes(archive.extractfile(license_member).read())
    shutil.rmtree(out, ignore_errors=True)
    staging.rename(out)


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
