"""把 classes.dex（以及可选的原生库 .so）打进 aapt2 link 产出的 base APK，并做 zipalign 等价处理。

- resources.arsc 保持 STORED 且数据偏移 4 字节对齐（targetSdk 30+ 的硬要求）
- lib/<abi>/*.so 保持 STORED 且数据偏移按页对齐（Android 安装时直接 mmap）
- 其余条目（含 assets/ 下的 OCR 模型与词典）DEFLATE，classes.dex 追加在末尾
用法: python pack_apk.py base.apk classes.dex out-unsigned.apk [jni_dir]
  jni_dir 形如 <build>/ort/jni，内含 arm64-v8a/*.so，打包为 lib/arm64-v8a/*.so
"""
import os
import struct
import sys
import zipfile


def pad_extra(header_offset, name_len, align):
    base = header_offset + 30 + name_len + 6  # 30 定长头 + 文件名 + 6 字节对齐字段头
    pad = (-base) % align
    return struct.pack("<HHH", 0xD935, 2 + pad, align) + b"\x00" * pad


def main():
    base, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
    jni_dir = sys.argv[4] if len(sys.argv) > 4 else None
    with zipfile.ZipFile(base) as zin, open(out, "wb") as f:
        zout = zipfile.ZipFile(f, "w")
        for info in zin.infolist():
            name = info.filename
            data = zin.read(name)
            zi = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            zi.external_attr = 0
            if name == "resources.arsc":
                zi.compress_type = zipfile.ZIP_STORED
                nb = len(name.encode("utf-8"))
                zi.extra = pad_extra(f.tell(), nb, 4)
            else:
                zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data)

        # 原生库：lib/<abi>/<name>.so
        if jni_dir and os.path.isdir(jni_dir):
            for abi in sorted(os.listdir(jni_dir)):
                abi_path = os.path.join(jni_dir, abi)
                if not os.path.isdir(abi_path):
                    continue
                for fn in sorted(os.listdir(abi_path)):
                    if not fn.endswith(".so"):
                        continue
                    arc = "lib/%s/%s" % (abi, fn)
                    with open(os.path.join(abi_path, fn), "rb") as sf:
                        so_data = sf.read()
                    zi = zipfile.ZipInfo(arc, date_time=(1980, 1, 1, 0, 0, 0))
                    zi.external_attr = 0
                    zi.compress_type = zipfile.ZIP_STORED
                    nb = len(arc.encode("utf-8"))
                    zi.extra = pad_extra(f.tell(), nb, 4096)
                    zout.writestr(zi, so_data)

        zi = zipfile.ZipInfo("classes.dex", date_time=(1980, 1, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_DEFLATED
        zi.external_attr = 0
        with open(dex, "rb") as df:
            zout.writestr(zi, df.read())
        zout.close()

    # 自检：核对每个条目数据起始偏移
    with open(out, "rb") as f, zipfile.ZipFile(out) as z:
        for info in z.infolist():
            f.seek(info.header_offset)
            hdr = f.read(30)
            nlen, elen = struct.unpack("<HH", hdr[26:30])
            data_off = info.header_offset + 30 + nlen + elen
            is_so = info.filename.startswith("lib/") and info.filename.endswith(".so")
            align = 4096 if is_so else 4
            ok = (info.compress_type != zipfile.ZIP_STORED) or (data_off % align == 0)
            print("%-46s method=%d offset=%d%s" % (
                info.filename, info.compress_type, data_off,
                "" if ok else "  <-- MISALIGNED"))
            if not ok:
                sys.exit(1)


if __name__ == "__main__":
    main()
